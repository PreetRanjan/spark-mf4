package com.mf4.blocks

import com.mf4.io.{BinarySource, Cursor}

/**
 * The structural blocks that form the MDF4 hierarchy:
 * HD -> DG -> CG -> CN, with CC hanging off each CN.
 *
 * Each companion `read` loads the block at an absolute address. Link fields are
 * exposed as `Option[Long]` (None when the file stores a nil link, i.e. 0).
 * Field offsets follow the ASAM MDF 4.x specification link/data ordering.
 */
private object LinkOps {
  /** Nil links are stored as 0; expose them as None. */
  def opt(links: Array[Long], i: Int): Option[Long] =
    if (i < links.length && links(i) != 0L) Some(links(i)) else None
}

/** HDBLOCK — root of the file hierarchy. */
final case class HdBlock(
    header: BlockHeader,
    dgFirst: Option[Long],
    fhFirst: Option[Long],
    mdComment: Option[Long],
    startTimeNs: Long,
    tzOffsetMin: Int
)

object HdBlock {
  def read(src: BinarySource, address: Long): HdBlock = {
    val (header, links, data) = BlockHeader.readWithLinks(src, address)
    val c = new Cursor(data)
    val startTimeNs = c.u64()
    val tzOffsetMin = c.u16() // stored as int16; treated leniently
    HdBlock(
      header,
      dgFirst = LinkOps.opt(links, 0),
      fhFirst = LinkOps.opt(links, 1),
      mdComment = LinkOps.opt(links, 5),
      startTimeNs = startTimeNs,
      tzOffsetMin = tzOffsetMin
    )
  }
}

/** DGBLOCK — a data group: a data block plus one or more channel groups. */
final case class DgBlock(
    header: BlockHeader,
    dgNext: Option[Long],
    cgFirst: Option[Long],
    data: Option[Long],
    recordIdSize: Int
) {
  /** A sorted data group has no per-record id prefix. */
  def isSorted: Boolean = recordIdSize == 0
}

object DgBlock {
  def read(src: BinarySource, address: Long): DgBlock = {
    val (header, links, data) = BlockHeader.readWithLinks(src, address)
    val recordIdSize = new Cursor(data).u8()
    DgBlock(
      header,
      dgNext = LinkOps.opt(links, 0),
      cgFirst = LinkOps.opt(links, 1),
      data = LinkOps.opt(links, 2),
      recordIdSize = recordIdSize
    )
  }
}

/** CGBLOCK — a channel group: the record layout for jointly sampled channels. */
final case class CgBlock(
    header: BlockHeader,
    cgNext: Option[Long],
    cnFirst: Option[Long],
    acqName: Option[Long],
    recordId: Long,
    cycleCount: Long,
    flags: Int,
    dataBytes: Long,
    invalBytes: Long
) {
  def isVlsd: Boolean = (flags & Mdf4Constants.CgFlags.Vlsd) != 0

  /** Total bytes per record (payload + invalidation bytes). */
  def recordLength: Int = (dataBytes + invalBytes).toInt
}

object CgBlock {
  def read(src: BinarySource, address: Long): CgBlock = {
    val (header, links, data) = BlockHeader.readWithLinks(src, address)
    val c = new Cursor(data)
    val recordId = c.u64()
    val cycleCount = c.u64()
    val flags = c.u16()
    c.u16() // cg_path_separator
    c.skip(4) // reserved
    val dataBytes = c.u32()
    val invalBytes = c.u32()
    CgBlock(
      header,
      cgNext = LinkOps.opt(links, 0),
      cnFirst = LinkOps.opt(links, 1),
      acqName = LinkOps.opt(links, 2),
      recordId = recordId,
      cycleCount = cycleCount,
      flags = flags,
      dataBytes = dataBytes,
      invalBytes = invalBytes
    )
  }
}

/** CNBLOCK — a single channel within a channel group. */
final case class CnBlock(
    header: BlockHeader,
    cnNext: Option[Long],
    txName: Option[Long],
    ccConversion: Option[Long],
    dataLink: Option[Long],
    unitLink: Option[Long],
    channelType: Int,
    dataType: Int,
    bitOffset: Int,
    byteOffset: Long,
    bitCount: Long,
    flags: Long,
    invalBitPos: Long
) {
  def isMaster: Boolean = Mdf4Constants.ChannelType.isMaster(channelType)

  /** True when an invalidation bit governs this channel (cn_flags bit 1). */
  def hasInvalidationBit: Boolean = (flags & 0x02L) != 0L

  /** cn_flags bit 0: all values in this channel are invalid. */
  def allValuesInvalid: Boolean = (flags & 0x01L) != 0L
}

object CnBlock {
  // Fixed link indices per the spec (first 8 links are always present).
  private val LinkName = 2
  private val LinkConversion = 4
  private val LinkData = 5
  private val LinkUnit = 6

  def read(src: BinarySource, address: Long): CnBlock = {
    val (header, links, data) = BlockHeader.readWithLinks(src, address)
    val c = new Cursor(data)
    val channelType = c.u8()
    c.u8() // cn_sync_type
    val dataType = c.u8()
    val bitOffset = c.u8()
    val byteOffset = c.u32()
    val bitCount = c.u32()
    val flags = c.u32()
    val invalBitPos = c.u32()
    CnBlock(
      header,
      cnNext = LinkOps.opt(links, 0),
      txName = LinkOps.opt(links, LinkName),
      ccConversion = LinkOps.opt(links, LinkConversion),
      dataLink = LinkOps.opt(links, LinkData),
      unitLink = LinkOps.opt(links, LinkUnit),
      channelType = channelType,
      dataType = dataType,
      bitOffset = bitOffset,
      byteOffset = byteOffset,
      bitCount = bitCount,
      flags = flags,
      invalBitPos = invalBitPos
    )
  }
}

/**
 * CCBLOCK — conversion rule mapping raw channel values to physical values.
 *
 * `refs` holds the `cc_ref` link addresses (links after the fixed 4), used by
 * text/enum conversions to reference TXBLOCKs (or nested CCBLOCKs).
 */
final case class CcBlock(
    header: BlockHeader,
    ccType: Int,
    refCount: Int,
    values: Array[Double],
    refs: Array[Long]
)

object CcBlock {
  // Fixed links: cc_tx_name(0), cc_md_unit(1), cc_md_comment(2), cc_cc_inverse(3).
  private val FixedLinks = 4

  def read(src: BinarySource, address: Long): CcBlock = {
    val (header, links, data) = BlockHeader.readWithLinks(src, address)
    val c = new Cursor(data)
    val ccType = c.u8()
    c.u8() // cc_precision
    c.u16() // cc_flags
    val refCount = c.u16()
    val valCount = c.u16()
    c.f64() // cc_phy_range_min
    c.f64() // cc_phy_range_max
    val values = Array.fill(valCount)(c.f64())
    val refs =
      if (refCount > 0 && links.length >= FixedLinks + refCount)
        links.slice(FixedLinks, FixedLinks + refCount)
      else Array.emptyLongArray
    CcBlock(header, ccType, refCount, values, refs)
  }
}
