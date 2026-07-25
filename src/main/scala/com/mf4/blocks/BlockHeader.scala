package com.mf4.blocks

import com.mf4.io.{BinarySource, ByteReader}

/**
 * The common 24-byte header shared by every MDF4 block except the ID block:
 *
 * {{{
 *   id         : 4 bytes  ASCII, e.g. "##HD"
 *   reserved   : 4 bytes
 *   length     : uint64   total block length (header + links + data)
 *   link_count : uint64   number of links in the link section
 * }}}
 *
 * The link section (`link_count` × int64 absolute file offsets, 0 = nil) and
 * the data section follow immediately after.
 *
 * @param address absolute offset of the block within the file.
 */
final case class BlockHeader(
    id: String,
    length: Long,
    linkCount: Long,
    address: Long
) {

  /** Absolute offset of the i-th link's int64 within the file. */
  def linkOffset(i: Int): Long = address + Mdf4Constants.BlockHeaderSize + i * 8L

  /** Absolute offset where the data section begins. */
  def dataSectionOffset: Long =
    address + Mdf4Constants.BlockHeaderSize + linkCount * 8L

  /** Number of bytes in the data section. */
  def dataSectionSize: Long = length - (dataSectionOffset - address)
}

object BlockHeader {

  /** Read and parse the common header at the given absolute address. */
  def read(src: BinarySource, address: Long): BlockHeader = {
    val b = src.read(address, Mdf4Constants.BlockHeaderSize)
    val id = ByteReader.fixedString(b, 0, 4)
    val length = ByteReader.i64le(b, 8)
    val linkCount = ByteReader.i64le(b, 16)
    BlockHeader(id, length, linkCount, address)
  }

  /**
   * Read the full block (header + link section + data section) into memory and
   * return its links plus a cursor positioned at the start of the data section.
   */
  def readWithLinks(src: BinarySource, address: Long): (BlockHeader, Array[Long], Array[Byte]) = {
    val header = read(src, address)
    val linkBytesLen = (header.linkCount * 8L).toInt
    val linkBytes =
      if (linkBytesLen == 0) Array.emptyByteArray
      else src.read(address + Mdf4Constants.BlockHeaderSize, linkBytesLen)
    val links = new Array[Long](header.linkCount.toInt)
    var i = 0
    while (i < links.length) {
      links(i) = ByteReader.i64le(linkBytes, i * 8)
      i += 1
    }
    val dataLen = header.dataSectionSize.toInt
    val data =
      if (dataLen <= 0) Array.emptyByteArray
      else src.read(header.dataSectionOffset, dataLen)
    (header, links, data)
  }
}
