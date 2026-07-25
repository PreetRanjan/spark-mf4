package com.mf4.blocks

import com.mf4.io.{BinarySource, Cursor}

/**
 * The blocks that carry (or organise) the raw record bytes:
 *
 *  - DTBLOCK (`##DT`): raw, uncompressed records.
 *  - DZBLOCK (`##DZ`): a single zipped block wrapping DT (or another type).
 *  - DLBLOCK (`##DL`): a data list — an ordered set of links to DT/DZ blocks.
 *  - HLBLOCK (`##HL`): a header list pointing to a DL whose entries are DZ.
 *
 * The actual decompression / concatenation into a contiguous record stream is
 * done by [[com.mf4.parser.DataBlockReader]]; these classes only model layout.
 */

/** DZBLOCK header: zipped payload wrapping an original block's data. */
final case class DzBlock(
    header: BlockHeader,
    originalType: String, // e.g. "DT"
    zipType: Int,         // 0 = deflate, 1 = transpose + deflate
    zipParameter: Long,   // column count for the transpose matrix
    originalDataLength: Long,
    dataLength: Long,     // compressed length
    compressed: Array[Byte]
)

/** DZBLOCK header fields without the (potentially large) compressed payload. */
final case class DzMeta(
    originalType: String,
    zipType: Int,
    zipParameter: Long,
    originalDataLength: Long,
    dataLength: Long,
    compressedOffset: Long // absolute file offset of the compressed bytes
)

object DzBlock {

  /** Read only the DZ fixed header fields (24 bytes), not the compressed data. */
  def readMeta(src: BinarySource, address: Long): DzMeta = {
    val header = BlockHeader.read(src, address)
    val d = src.read(header.dataSectionOffset, 24)
    val c = new Cursor(d)
    val originalType = c.string(2)
    val zipType = c.u8()
    c.u8() // reserved
    val zipParameter = c.u32()
    val originalDataLength = c.u64()
    val dataLength = c.u64()
    DzMeta(originalType, zipType, zipParameter, originalDataLength, dataLength,
      header.dataSectionOffset + 24)
  }

  def read(src: BinarySource, address: Long): DzBlock = {
    val (header, _, data) = BlockHeader.readWithLinks(src, address)
    val c = new Cursor(data)
    val originalType = c.string(2)
    val zipType = c.u8()
    c.u8() // reserved
    val zipParameter = c.u32()
    val originalDataLength = c.u64()
    val dataLength = c.u64()
    val compressed = c.bytes(dataLength.toInt)
    DzBlock(header, originalType, zipType, zipParameter, originalDataLength, dataLength, compressed)
  }
}

/** DLBLOCK: an ordered list of links to DT/DZ data blocks, possibly chained. */
final case class DlBlock(
    header: BlockHeader,
    dlNext: Option[Long],
    dataLinks: Array[Long],
    count: Long
)

object DlBlock {
  def read(src: BinarySource, address: Long): DlBlock = {
    val (header, links, data) = BlockHeader.readWithLinks(src, address)
    val dlNext = if (links.nonEmpty && links(0) != 0L) Some(links(0)) else None
    // Data section: dl_flags(uint8) + reserved(3) + dl_count(uint32) + ...
    val c = new Cursor(data)
    c.u8()          // dl_flags
    c.skip(3)       // reserved
    val count = c.u32()
    // Link 0 is dl_dl_next; links 1.. are the data-block references in order.
    val dataLinks = (1 until links.length).map(links(_)).filter(_ != 0L).toArray
    DlBlock(header, dlNext, dataLinks, count)
  }
}

/** HLBLOCK: header list; its single link points to the first DLBLOCK. */
final case class HlBlock(
    header: BlockHeader,
    dlFirst: Option[Long],
    zipType: Int
)

object HlBlock {
  def read(src: BinarySource, address: Long): HlBlock = {
    val (header, links, data) = BlockHeader.readWithLinks(src, address)
    val c = new Cursor(data)
    c.u16() // hl_flags
    val zipType = c.u8()
    val dlFirst = if (links.nonEmpty && links(0) != 0L) Some(links(0)) else None
    HlBlock(header, dlFirst, zipType)
  }
}
