package com.mf4.testutil

import java.nio.{ByteBuffer, ByteOrder}

/**
 * Builds a minimal but spec-valid single-data-group MDF4 file in memory, giving
 * tests full control over bytes that asammdf will not readily emit (big-endian
 * channels, invalidation bits, deliberately inconsistent cycle counts).
 *
 * Layout: ID@0, HD@64, then TX/CC/DT/CN/CG/DG appended in dependency order so
 * every link target's address is known before it is referenced.
 */
object MdfBuilder {

  /** One channel's record placement. `byteOffset`/`bitCount` are byte-aligned. */
  final case class ChSpec(
      name: String,
      dataType: Int,
      byteOffset: Int,
      bitCount: Int,
      isMaster: Boolean = false,
      linear: Option[(Double, Double)] = None, // (offset, factor) -> cc_val[0], cc_val[1]
      hasInval: Boolean = false,
      invalBitPos: Int = 0
  )

  private val HdLen = 104 // 24 header + 6 links*8 + 32 data

  /**
   * @param records concatenated record bytes (dataBytes + invalBytes per cycle).
   * @param cycleCountField value written into cg_cycle_count (defaults to cycles;
   *        override to craft a CYCLE_COUNT mismatch).
   */
  def build(
      channels: Seq[ChSpec],
      cycles: Int,
      records: Array[Byte],
      dataBytes: Int,
      invalBytes: Int = 0,
      recIdSize: Int = 0,
      cgFlags: Int = 0,
      cycleCountField: Option[Long] = None
  ): Array[Byte] = {
    val buf = ByteBuffer.allocate(1 << 20).order(ByteOrder.LITTLE_ENDIAN)

    // Append cursor starts after the fixed ID + HD region.
    var pos = 64 + HdLen

    def header(addr: Int, id: String, length: Int, linkCount: Int): Unit = {
      val idb = id.getBytes("US-ASCII")
      buf.put(addr, idb(0)); buf.put(addr + 1, idb(1)); buf.put(addr + 2, idb(2)); buf.put(addr + 3, idb(3))
      buf.putLong(addr + 8, length.toLong)
      buf.putLong(addr + 16, linkCount.toLong)
    }

    // --- TX name blocks + optional CC blocks (leaves) ---
    val nameAddr = scala.collection.mutable.Map.empty[String, Long]
    val ccAddr = scala.collection.mutable.Map.empty[String, Long]

    channels.foreach { ch =>
      // TX name
      val text = ch.name.getBytes("UTF-8") :+ 0.toByte
      val txLen = 24 + text.length
      header(pos, "##TX", txLen, 0)
      var i = 0
      while (i < text.length) { buf.put(pos + 24 + i, text(i)); i += 1 }
      nameAddr(ch.name) = pos.toLong
      pos += align8(txLen)

      // CC (linear) if requested
      ch.linear.foreach { case (off, fac) =>
        // 24 header + 4 links + 8 fixed fields + phy_min + phy_max + 2 cc_val doubles.
        val ccLen = 24 + 4 * 8 + 8 + 8 + 8 + 2 * 8
        header(pos, "##CC", ccLen, 4)
        // 4 nil links already zero
        val d = pos + 24 + 4 * 8
        buf.put(d, 1.toByte)          // cc_type = linear
        buf.put(d + 1, 0.toByte)      // precision
        buf.putShort(d + 2, 0)        // flags
        buf.putShort(d + 4, 0)        // ref_count
        buf.putShort(d + 6, 2)        // val_count
        buf.putDouble(d + 8, 0.0)     // phy_min
        buf.putDouble(d + 16, 0.0)    // phy_max
        buf.putDouble(d + 24, off)    // cc_val[0] = offset
        buf.putDouble(d + 32, fac)    // cc_val[1] = factor
        ccAddr(ch.name) = pos.toLong
        pos += align8(ccLen)
      }
    }

    // --- DT block ---
    val dtLen = 24 + records.length
    header(pos, "##DT", dtLen, 0)
    var k = 0
    while (k < records.length) { buf.put(pos + 24 + k, records(k)); k += 1 }
    val dtAddr = pos.toLong
    pos += align8(dtLen)

    // --- CN blocks, emitted last-to-first so cn_next is known ---
    val cnDataLen = 24 // fields up to inval_bit_pos (offset 20), padded
    val cnLen = 24 + 8 * 8 + cnDataLen // 8 links
    var nextCn = 0L
    var firstCn = 0L
    channels.reverse.foreach { ch =>
      val addr = pos
      header(addr, "##CN", cnLen, 8)
      buf.putLong(addr + 24 + 0 * 8, nextCn)                 // cn_next
      buf.putLong(addr + 24 + 2 * 8, nameAddr(ch.name))      // cn_tx_name
      buf.putLong(addr + 24 + 4 * 8, ccAddr.getOrElse(ch.name, 0L)) // cn_cc_conversion
      val d = addr + 24 + 8 * 8
      buf.put(d + 0, (if (ch.isMaster) 2 else 0).toByte)     // cn_type
      buf.put(d + 1, 0.toByte)                               // sync_type
      buf.put(d + 2, ch.dataType.toByte)                     // cn_data_type
      buf.put(d + 3, 0.toByte)                               // cn_bit_offset
      buf.putInt(d + 4, ch.byteOffset)                       // cn_byte_offset
      buf.putInt(d + 8, ch.bitCount)                         // cn_bit_count
      buf.putInt(d + 12, if (ch.hasInval) 0x02 else 0x00)    // cn_flags
      buf.putInt(d + 16, ch.invalBitPos)                     // cn_inval_bit_pos
      nextCn = addr.toLong
      firstCn = addr.toLong
      pos += align8(cnLen)
    }

    // --- CG block ---
    val cgLen = 24 + 6 * 8 + 32
    val cgAddr = pos
    header(cgAddr, "##CG", cgLen, 6)
    buf.putLong(cgAddr + 24 + 1 * 8, firstCn) // cg_cn_first
    val cgD = cgAddr + 24 + 6 * 8
    buf.putLong(cgD + 0, 0L)                                 // record_id
    buf.putLong(cgD + 8, cycleCountField.getOrElse(cycles.toLong)) // cycle_count
    buf.putShort(cgD + 16, cgFlags.toShort)                 // flags
    buf.putShort(cgD + 18, 0)                               // path_separator
    buf.putInt(cgD + 20, 0)                                 // reserved
    buf.putInt(cgD + 24, dataBytes)                         // cg_data_bytes
    buf.putInt(cgD + 28, invalBytes)                        // cg_inval_bytes
    pos += align8(cgLen)

    // --- DG block ---
    val dgLen = 24 + 4 * 8 + 8
    val dgAddr = pos
    header(dgAddr, "##DG", dgLen, 4)
    buf.putLong(dgAddr + 24 + 1 * 8, cgAddr.toLong) // dg_cg_first
    buf.putLong(dgAddr + 24 + 2 * 8, dtAddr)        // dg_data
    buf.put(dgAddr + 24 + 4 * 8, recIdSize.toByte)  // dg_rec_id_size
    pos += align8(dgLen)

    // --- HD block @64 ---
    header(64, "##HD", HdLen, 6)
    buf.putLong(64 + 24 + 0 * 8, dgAddr.toLong)     // hd_dg_first
    // HD data (start time etc.) left zero.

    // --- ID block @0 ---
    putAscii(buf, 0, "MDF     ")
    putAscii(buf, 8, "4.10    ")
    putAscii(buf, 16, "mdftest ")
    buf.putShort(28, 410) // id_ver

    val out = new Array[Byte](pos)
    buf.position(0)
    buf.get(out, 0, pos)
    out
  }

  private def align8(n: Int): Int = (n + 7) & ~7

  private def putAscii(buf: ByteBuffer, off: Int, s: String): Unit = {
    val b = s.getBytes("US-ASCII")
    var i = 0
    while (i < b.length) { buf.put(off + i, b(i)); i += 1 }
  }

  /** Little-endian record byte helpers for constructing DT payloads. */
  object rec {
    def u8(v: Int): Array[Byte] = Array(v.toByte)
    def i16le(v: Int): Array[Byte] = { val b = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN); b.putShort(v.toShort); b.array() }
    def i16be(v: Int): Array[Byte] = { val b = ByteBuffer.allocate(2).order(ByteOrder.BIG_ENDIAN); b.putShort(v.toShort); b.array() }
    def u32le(v: Long): Array[Byte] = { val b = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN); b.putInt(v.toInt); b.array() }
    def f64le(v: Double): Array[Byte] = { val b = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN); b.putDouble(v); b.array() }
    def f32be(v: Float): Array[Byte] = { val b = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN); b.putFloat(v); b.array() }
    def concat(parts: Array[Byte]*): Array[Byte] = parts.reduce(_ ++ _)
  }
}
