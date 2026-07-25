package com.mf4.parser

import com.mf4.blocks.{IdBlock, Mdf4Constants}
import com.mf4.io.{BinarySource, ByteReader}
import com.mf4.model._

import java.nio.charset.StandardCharsets

/**
 * Parser for legacy MDF v2/v3 (`.dat`/`.mdf`) files. It emits the same
 * [[Mdf4File]] model as [[Mdf4Parser]] by translating v3 conventions to the
 * MDF4-coded model, so the decoder, validator and Spark layers are reused
 * unchanged:
 *
 *  - v3 signal types (with explicit Intel/Motorola variants) -> MDF4 data-type
 *    codes (so [[RecordDecoder]] handles endianness/width uniformly).
 *  - v3 conversions -> the common [[Conversion]] (unit is inline in the CC).
 *  - the headerless raw data region -> `Mdf4Group.rawDataLength`.
 *
 * Only little-endian files are supported (asammdf's default); big-endian MDF3
 * is rejected with a clear error.
 */
object Mdf3Parser {

  // ---- v3 constants --------------------------------------------------------
  private object V3 {
    // signal data types
    val Unsigned = 0; val Signed = 1; val Float = 2; val Double = 3
    val String = 7; val ByteArray = 8
    val UnsignedBE = 9; val SignedBE = 10; val FloatBE = 11; val DoubleBE = 12
    val UnsignedLE = 13; val SignedLE = 14; val FloatLE = 15; val DoubleLE = 16
    // conversion types
    val CvNone = 65535; val CvLinear = 0; val CvTabInterp = 1; val CvTab = 2
    val CvPoly = 6; val CvExp = 7; val CvLog = 8; val CvRat = 9
    val CvFormula = 10; val CvTabText = 11; val CvRangeText = 12
    // channel type
    val ChMaster = 1
  }

  def parse(src: BinarySource): Mdf4File = {
    val id = IdBlock.read(src)
    if (id.isBigEndian)
      throw new UnsupportedOperationException("Big-endian MDF3 files are not supported")

    val hd = block(src, Mdf4Constants.IdBlockSize.toLong)
    val dgFirst = link(hd, 4)
    Mdf4File(id, startTimeNs = 0L, groups = readGroups(src, dgFirst))
  }

  private def readGroups(src: BinarySource, dgFirst: Option[Long]): Seq[Mdf4Group] = {
    val out = Seq.newBuilder[Mdf4Group]
    var index = 0
    var dgId = 0
    var dgAddr = dgFirst
    while (dgAddr.isDefined) {
      val dg = block(src, dgAddr.get)
      val dgNext = link(dg, 4)
      val cgFirst = link(dg, 8)
      val dataPtr = link(dg, 16)
      val nRecId = u16(dg, 22)

      // Gather all CGs first so siblingLayout is known (for unsorted demux).
      val cgAddrs = {
        val b = Seq.newBuilder[Long]
        var a = cgFirst
        while (a.isDefined) { b += a.get; a = link(block(src, a.get), 4) }
        b.result()
      }
      val cgInfos = cgAddrs.map { a => val cg = block(src, a); (a, cg) }
      val layout = cgInfos.map { case (_, cg) => (u16(cg, 16).toLong, u16(cg, 20)) }

      cgInfos.foreach { case (_, cg) =>
        val recordId = u16(cg, 16).toLong
        val nCh = u16(cg, 18)
        val recSize = u16(cg, 20)
        val cycles = u32(cg, 22)
        val cnFirst = link(cg, 8)
        val channels = readChannels(src, cnFirst, id_bigEndian = false)

        val sorted = nRecId == 0
        val recordIdSize = if (nRecId == 0) 0 else 1
        val rawLen = (recSize.toLong + recordIdSize) * cycles

        out += Mdf4Group(
          index = index,
          recordId = recordId,
          cycleCount = cycles,
          dataBytes = recSize,
          invalBytes = 0,
          channels = channels,
          dataAddress = dataPtr,
          recordIdSize = recordIdSize,
          sorted = sorted,
          isVlsd = false,
          dataGroupId = dgId,
          siblingLayout = layout,
          rawDataLength = Some(rawLen)
        )
        index += 1
      }
      dgId += 1
      dgAddr = dgNext
    }
    out.result()
  }

  private def readChannels(src: BinarySource, first: Option[Long], id_bigEndian: Boolean): Seq[Mdf4Channel] = {
    val out = Seq.newBuilder[Mdf4Channel]
    var addr = first
    while (addr.isDefined) {
      val cn = block(src, addr.get)
      out += toChannel(src, cn, id_bigEndian)
      addr = link(cn, 4)
    }
    out.result()
  }

  private def toChannel(src: BinarySource, cn: Array[Byte], globalBE: Boolean): Mdf4Channel = {
    val ccAddr = link(cn, 8)
    val chType = u16(cn, 24)
    val shortName = cstr(cn, 26, 32)
    val startOffsetBits = u16(cn, 186)
    val nBits = u16(cn, 188)
    val sigType = u16(cn, 190)
    val size = u16(cn, 2)
    val addlByteOffset = if (size >= 228) u16(cn, 226) else 0
    val longNameAddr = if (size >= 222) link(cn, 218) else None

    val name = longNameAddr.map(readText(src, _)).filter(_.nonEmpty).getOrElse(shortName)
    val (conversion, unit) = ccAddr.map(readCc(src, _)).getOrElse((Conversion.Identity, ""))
    val dataType = mapDataType(sigType, globalBE)

    val byteOffset = addlByteOffset + startOffsetBits / 8
    val bitOffset = startOffsetBits % 8

    Mdf4Channel(
      name = name,
      unit = Some(unit).filter(_.nonEmpty),
      channelType = if (chType == V3.ChMaster) Mdf4Constants.ChannelType.Master else 0,
      dataType = dataType,
      bitOffset = bitOffset,
      byteOffset = byteOffset,
      bitCount = nBits,
      isMaster = chType == V3.ChMaster,
      hasInvalidationBit = false,
      invalBitPos = 0,
      allValuesInvalid = false,
      isVirtual = false,
      isVlsd = false,
      signalDataAddress = None,
      valueKind = ValueKind.of(dataType, conversion),
      conversion = conversion
    )
  }

  /** Map a v3 signal type to the MDF4 data-type code used by the decoder. */
  private def mapDataType(v3: Int, globalBE: Boolean): Int = {
    import Mdf4Constants.DataType._
    v3 match {
      case V3.Unsigned   => if (globalBE) UintBE else UintLE
      case V3.UnsignedLE => UintLE
      case V3.UnsignedBE => UintBE
      case V3.Signed     => if (globalBE) IntBE else IntLE
      case V3.SignedLE   => IntLE
      case V3.SignedBE   => IntBE
      case V3.Float | V3.Double => if (globalBE) FloatBE else FloatLE
      case V3.FloatLE | V3.DoubleLE => FloatLE
      case V3.FloatBE | V3.DoubleBE => FloatBE
      case V3.String     => StringSbc
      case V3.ByteArray  => Mdf4Constants.DataType.ByteArray
      case _             => UintLE
    }
  }

  /** Read a v3 CCBLOCK: returns the conversion and the inline unit string. */
  private def readCc(src: BinarySource, addr: Long): (Conversion, String) = {
    val cc = block(src, addr)
    val unit = cstr(cc, 22, 20)
    val convType = u16(cc, 42)
    val sizeInfo = u16(cc, 44)
    val P = 46 // parameter area start

    val conv = convType match {
      case V3.CvNone => Conversion.Identity
      case V3.CvLinear => Conversion.Linear(f64(cc, P), f64(cc, P + 8))
      case V3.CvTabInterp | V3.CvTab =>
        val keys = Array.tabulate(sizeInfo)(i => f64(cc, P + i * 16))
        val vals = Array.tabulate(sizeInfo)(i => f64(cc, P + i * 16 + 8))
        Conversion.ValueToValue(keys, vals, interpolate = convType == V3.CvTabInterp)
      case V3.CvRat if blockLen(cc) >= P + 48 =>
        Conversion.Rational(Array.tabulate(6)(i => f64(cc, P + i * 8)))
      case V3.CvFormula =>
        Conversion.Algebraic(cstr(cc, P, blockLen(cc) - P))
      case V3.CvTabText =>
        // entries: value(8) + text[32]
        val keys = Array.tabulate(sizeInfo)(i => f64(cc, P + i * 40))
        val texts = Array.tabulate(sizeInfo)(i => cstr(cc, P + i * 40 + 8, 32))
        Conversion.ValueToText(keys, texts, "")
      case V3.CvRangeText =>
        // entries: lower(8) + upper(8) + text[32]
        val lowers = Array.tabulate(sizeInfo)(i => f64(cc, P + i * 48))
        val uppers = Array.tabulate(sizeInfo)(i => f64(cc, P + i * 48 + 8))
        val texts = Array.tabulate(sizeInfo)(i => cstr(cc, P + i * 48 + 16, 32))
        Conversion.ValueRangeToText(lowers, uppers, texts, "")
      case _ => Conversion.Identity
    }
    (conv, unit)
  }

  private def readText(src: BinarySource, addr: Long): String = {
    val tx = block(src, addr)
    cstr(tx, 4, blockLen(tx) - 4)
  }

  // ---- Low-level block/field helpers (all little-endian) -------------------

  /** Read a whole v3 block (its `block_size` UINT16 lives at offset 2). */
  private def block(src: BinarySource, addr: Long): Array[Byte] = {
    val head = src.read(addr, 4)
    val size = ByteReader.u16le(head, 2)
    src.read(addr, math.max(size, 4))
  }

  private def blockLen(b: Array[Byte]): Int = b.length
  private def u16(b: Array[Byte], o: Int): Int = ByteReader.u16le(b, o)
  private def u32(b: Array[Byte], o: Int): Long = ByteReader.u32le(b, o)
  private def f64(b: Array[Byte], o: Int): Double = java.lang.Double.longBitsToDouble(ByteReader.i64le(b, o))
  private def link(b: Array[Byte], o: Int): Option[Long] = {
    val v = ByteReader.u32le(b, o); if (v != 0L) Some(v) else None
  }

  /** NUL-terminated string within a fixed field. */
  private def cstr(b: Array[Byte], o: Int, len: Int): String = {
    val end = math.min(o + len, b.length)
    var i = o
    while (i < end && b(i) != 0) i += 1
    new String(b, o, i - o, StandardCharsets.ISO_8859_1)
  }
}
