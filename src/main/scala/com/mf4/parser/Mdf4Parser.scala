package com.mf4.parser

import com.mf4.blocks._
import com.mf4.io.BinarySource
import com.mf4.model._

/**
 * Parses the structural hierarchy of an MDF4 file into an [[Mdf4File]] model by
 * walking HD -> DG -> CG -> CN and resolving channel names, units and
 * conversions. Raw sample bytes are not read here — see [[DataBlockReader]] and
 * [[RecordDecoder]].
 *
 * The parser is deliberately lenient about features outside the MVP: it records
 * enough metadata (sorted flag, VLSD flag, data types) for the validator and
 * decoder to decide what they can handle, rather than failing early.
 */
object Mdf4Parser {

  /** Parse a file already opened as a [[BinarySource]]. Does not close it. */
  def parse(src: BinarySource): Mdf4File = {
    val id = IdBlock.read(src)
    // The HD block always begins immediately after the 64-byte ID block.
    val hd = HdBlock.read(src, Mdf4Constants.IdBlockSize.toLong)
    val groups = readGroups(src, hd)
    Mdf4File(id, hd.startTimeNs, groups)
  }

  /** Walk the DG list; each DG contributes one group per CG it references. */
  private def readGroups(src: BinarySource, hd: HdBlock): Seq[Mdf4Group] = {
    val builder = Seq.newBuilder[Mdf4Group]
    var index = 0
    var dgId = 0
    var dgAddr = hd.dgFirst
    while (dgAddr.isDefined) {
      val dg = DgBlock.read(src, dgAddr.get)

      // Read all CGs of this DG up front so unsorted demux knows every sibling's
      // record id and record length.
      val cgs = {
        val b = Seq.newBuilder[CgBlock]
        var a = dg.cgFirst
        while (a.isDefined) { val cg = CgBlock.read(src, a.get); b += cg; a = cg.cgNext }
        b.result()
      }
      val siblingLayout: Seq[(Long, Int)] = cgs.map(cg => cg.recordId -> cg.recordLength)

      cgs.foreach { cg =>
        val channels = readChannels(src, cg.cnFirst)
        builder += Mdf4Group(
          index = index,
          recordId = cg.recordId,
          cycleCount = cg.cycleCount,
          dataBytes = cg.dataBytes.toInt,
          invalBytes = cg.invalBytes.toInt,
          channels = channels,
          dataAddress = dg.data,
          recordIdSize = dg.recordIdSize,
          sorted = dg.isSorted,
          isVlsd = cg.isVlsd,
          dataGroupId = dgId,
          siblingLayout = siblingLayout
        )
        index += 1
      }
      dgId += 1
      dgAddr = dg.dgNext
    }
    builder.result()
  }

  /** Walk the CN list of a channel group. */
  private def readChannels(src: BinarySource, first: Option[Long]): Seq[Mdf4Channel] = {
    val builder = Seq.newBuilder[Mdf4Channel]
    var cnAddr = first
    while (cnAddr.isDefined) {
      val cn = CnBlock.read(src, cnAddr.get)
      builder += toChannel(src, cn)
      cnAddr = cn.cnNext
    }
    builder.result()
  }

  private def toChannel(src: BinarySource, cn: CnBlock): Mdf4Channel = {
    val name = TextBlock.readOpt(src, cn.txName).getOrElse("")
    val unit = TextBlock.readOpt(src, cn.unitLink).filter(_.nonEmpty)
    val conversion = cn.ccConversion match {
      case Some(addr) => Conversion.fromCc(CcBlock.read(src, addr), readText(src, _))
      case None       => Conversion.Identity
    }
    val CtT = Mdf4Constants.ChannelType
    val isVirtual = cn.channelType == CtT.VirtualMaster || cn.channelType == CtT.VirtualData
    val isVlsd = cn.channelType == CtT.VariableLength
    Mdf4Channel(
      name = name,
      unit = unit,
      channelType = cn.channelType,
      dataType = cn.dataType,
      bitOffset = cn.bitOffset,
      byteOffset = cn.byteOffset.toInt,
      bitCount = cn.bitCount.toInt,
      isMaster = cn.isMaster,
      hasInvalidationBit = cn.hasInvalidationBit,
      invalBitPos = cn.invalBitPos.toInt,
      allValuesInvalid = cn.allValuesInvalid,
      isVirtual = isVirtual,
      isVlsd = isVlsd,
      signalDataAddress = cn.dataLink,
      valueKind = ValueKind.of(cn.dataType, conversion),
      conversion = conversion
    )
  }

  /** Read TX/MD text at an address; returns "" for non-text blocks. */
  private def readText(src: BinarySource, addr: Long): String = {
    val id = BlockHeader.read(src, addr).id
    if (id == Mdf4Constants.ID_TX || id == Mdf4Constants.ID_MD) TextBlock.read(src, addr) else ""
  }
}
