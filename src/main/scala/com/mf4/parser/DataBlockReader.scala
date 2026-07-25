package com.mf4.parser

import com.mf4.blocks._
import com.mf4.io.BinarySource
import com.mf4.model.Mdf4Group

import java.util.zip.Inflater

/**
 * Resolves a data-group's `dg_data` link into one contiguous byte array of raw
 * records, transparently handling the four ways MDF4 stores/organises data:
 *
 *  - `##DT` : raw records, returned as-is.
 *  - `##DZ` : a single zipped block — inflate (and un-transpose) it.
 *  - `##DL` : an ordered (possibly chained) list of DT/DZ blocks — concatenate.
 *  - `##HL` : a header list pointing to a DL of DZ blocks.
 *
 * For the MVP this materialises the full record stream in memory. Splitting by
 * DL entry for partitioned reads is a future optimisation; the block-level
 * structure needed for it is already exposed here.
 */
object DataBlockReader {

  /** Read and concatenate all record bytes referenced by an optional data link. */
  def readAll(src: BinarySource, dataAddress: Option[Long]): Array[Byte] =
    dataAddress match {
      case None       => Array.emptyByteArray
      case Some(addr) => resolve(src, addr)
    }

  /** Synthetic id for an MDF3 headerless raw data region. */
  private val RawId = "RAW"

  // ---- Group-aware reading (handles both MDF4 block trees and MDF3 raw) ----

  /** Read all record bytes for a group (MDF4 block tree or MDF3 raw region). */
  def readGroupAll(src: BinarySource, group: Mdf4Group): Array[Byte] =
    group.rawDataLength match {
      case Some(len) =>
        group.dataAddress match {
          case Some(a) if len > 0 => src.read(a, len.toInt)
          case _                  => Array.emptyByteArray
        }
      case None => readAll(src, group.dataAddress)
    }

  /** Leaf blocks for a group: a single RAW block for MDF3, else the MDF4 tree. */
  def groupBlocks(src: BinarySource, group: Mdf4Group): Vector[DataBlock] =
    group.rawDataLength match {
      case Some(len) =>
        group.dataAddress.map(a => Vector(DataBlock(a, RawId, 0L, len.toInt))).getOrElse(Vector.empty)
      case None => blockList(src, group.dataAddress)
    }

  // ---- Block map & selective range reading (Phase 2) ----------------------

  /**
   * A single leaf data block (DT/SD/DZ) in the logical record stream, with its
   * cumulative byte offset. Used to read a byte range while decompressing only
   * the blocks that cover it.
   */
  final case class DataBlock(address: Long, id: String, logicalStart: Long, logicalLength: Int) {
    def logicalEnd: Long = logicalStart + logicalLength
  }

  /** Ordered leaf blocks (DT/SD/DZ) behind a data link, with cumulative offsets. */
  def blockList(src: BinarySource, dataAddress: Option[Long]): Vector[DataBlock] = {
    val leaves = Vector.newBuilder[(Long, String, Int)]

    def walk(addr: Long): Unit = {
      val header = BlockHeader.read(src, addr)
      header.id match {
        case Mdf4Constants.ID_DT | Mdf4Constants.ID_SD =>
          leaves += ((addr, header.id, header.dataSectionSize.toInt))
        case Mdf4Constants.ID_DZ =>
          val m = DzBlock.readMeta(src, addr)
          leaves += ((addr, header.id, m.originalDataLength.toInt))
        case Mdf4Constants.ID_DL =>
          var cur: Option[DlBlock] = Some(DlBlock.read(src, addr))
          while (cur.isDefined) {
            cur.get.dataLinks.foreach(walk)
            cur = cur.get.dlNext.map(DlBlock.read(src, _))
          }
        case Mdf4Constants.ID_HL =>
          HlBlock.read(src, addr).dlFirst.foreach(walk)
        case other =>
          throw new IllegalStateException(s"Unexpected data block id '$other' at offset $addr")
      }
    }

    dataAddress.foreach(walk)

    var start = 0L
    leaves.result().map { case (a, id, len) =>
      val b = DataBlock(a, id, start, len); start += len; b
    }.toVector
  }

  /** Total logical (uncompressed) byte length spanned by a block list. */
  def totalLength(blocks: Vector[DataBlock]): Long =
    blocks.lastOption.map(_.logicalEnd).getOrElse(0L)

  /** Fully materialise one leaf block's uncompressed bytes. */
  def decompressBlock(src: BinarySource, block: DataBlock): Array[Byte] = block.id match {
    case RawId =>
      src.read(block.address, block.logicalLength)
    case Mdf4Constants.ID_DT | Mdf4Constants.ID_SD =>
      val off = BlockHeader.read(src, block.address).dataSectionOffset
      src.read(off, block.logicalLength)
    case Mdf4Constants.ID_DZ =>
      val m = DzBlock.readMeta(src, block.address)
      inflateDz(m, src.read(m.compressedOffset, m.dataLength.toInt))
    case other =>
      throw new IllegalStateException(s"Cannot decompress block '$other'")
  }

  /**
   * Read the logical byte range `[from, until)` from a block list, reading only
   * (and decompressing only) the blocks that overlap the range. Uncompressed
   * blocks are read partially; compressed blocks are inflated whole then sliced.
   */
  def readRange(src: BinarySource, blocks: Vector[DataBlock], from: Long, until: Long): Array[Byte] = {
    val length = (until - from).toInt
    if (length <= 0) return Array.emptyByteArray
    val out = new Array[Byte](length)
    var i = 0
    while (i < blocks.length) {
      val b = blocks(i)
      if (b.logicalEnd > from && b.logicalStart < until) {
        val ov0 = math.max(from, b.logicalStart)
        val ov1 = math.min(until, b.logicalEnd)
        val inBlock = (ov0 - b.logicalStart).toInt
        val n = (ov1 - ov0).toInt
        val bytes = b.id match {
          case RawId =>
            src.read(b.address + inBlock, n)
          case Mdf4Constants.ID_DT | Mdf4Constants.ID_SD =>
            val off = BlockHeader.read(src, b.address).dataSectionOffset
            src.read(off + inBlock, n)
          case _ =>
            decompressBlock(src, b).slice(inBlock, inBlock + n)
        }
        System.arraycopy(bytes, 0, out, (ov0 - from).toInt, n)
      }
      i += 1
    }
    out
  }

  private def resolve(src: BinarySource, addr: Long): Array[Byte] = {
    val id = BlockHeader.read(src, addr).id
    id match {
      case Mdf4Constants.ID_DT | Mdf4Constants.ID_SD => readRaw(src, addr)
      case Mdf4Constants.ID_DZ => decompress(DzBlock.read(src, addr))
      case Mdf4Constants.ID_DL => concatList(src, DlBlock.read(src, addr))
      case Mdf4Constants.ID_HL =>
        val hl = HlBlock.read(src, addr)
        hl.dlFirst match {
          case Some(dl) => concatList(src, DlBlock.read(src, dl))
          case None     => Array.emptyByteArray
        }
      case other =>
        throw new IllegalStateException(s"Unexpected data block id '$other' at offset $addr")
    }
  }

  /** DT/SD block: the data section is exactly the payload bytes. */
  private def readRaw(src: BinarySource, addr: Long): Array[Byte] = {
    val header = BlockHeader.read(src, addr)
    if (header.dataSectionSize <= 0) Array.emptyByteArray
    else src.read(header.dataSectionOffset, header.dataSectionSize.toInt)
  }

  /** Concatenate every DT/DZ block referenced by a DL chain, in order. */
  private def concatList(src: BinarySource, first: DlBlock): Array[Byte] = {
    val parts = Array.newBuilder[Array[Byte]]
    var current: Option[DlBlock] = Some(first)
    while (current.isDefined) {
      val dl = current.get
      var i = 0
      while (i < dl.dataLinks.length) {
        parts += resolve(src, dl.dataLinks(i))
        i += 1
      }
      current = dl.dlNext.map(DlBlock.read(src, _))
    }
    concat(parts.result())
  }

  /** Inflate a DZ block, undoing byte transposition when zip_type == 1. */
  private[parser] def decompress(dz: DzBlock): Array[Byte] = {
    val inflated = inflate(dz.compressed, dz.originalDataLength.toInt)
    dz.zipType match {
      case Mdf4Constants.ZipType.Deflate          => inflated
      case Mdf4Constants.ZipType.TransposeDeflate => untranspose(inflated, dz.zipParameter.toInt)
      case other =>
        throw new IllegalStateException(s"Unsupported DZ zip type $other")
    }
  }

  /** Inflate DZ payload described by its metadata. asammdf only writes deflate /
   * transpose+deflate to MDF4; LZ4/ZSTD are not emitted, so are not handled. */
  private def inflateDz(m: DzMeta, compressed: Array[Byte]): Array[Byte] = {
    val inflated = inflate(compressed, m.originalDataLength.toInt)
    m.zipType match {
      case Mdf4Constants.ZipType.Deflate          => inflated
      case Mdf4Constants.ZipType.TransposeDeflate => untranspose(inflated, m.zipParameter.toInt)
      case other =>
        throw new IllegalStateException(s"Unsupported DZ zip type $other")
    }
  }

  private def inflate(compressed: Array[Byte], expectedLen: Int): Array[Byte] = {
    val inflater = new Inflater()
    try {
      inflater.setInput(compressed)
      val out = new Array[Byte](expectedLen)
      var offset = 0
      while (!inflater.finished() && offset < expectedLen) {
        val n = inflater.inflate(out, offset, expectedLen - offset)
        if (n == 0 && inflater.needsInput()) {
          // No more input but not finished: truncated/corrupt stream.
          throw new IllegalStateException("DZ stream ended before expected length")
        }
        offset += n
      }
      if (offset != expectedLen) {
        throw new IllegalStateException(
          s"DZ inflate produced $offset bytes, expected $expectedLen"
        )
      }
      out
    } finally inflater.end()
  }

  /**
   * Undo the transposition applied before deflate. The inflated bytes are a
   * column-major (cols, rows) matrix; convert back to row-major (rows, cols).
   * Any trailing remainder bytes were stored untransposed.
   */
  private[parser] def untranspose(data: Array[Byte], cols: Int): Array[Byte] = {
    if (cols <= 0) return data
    val m = data.length
    val rows = m / cols
    val block = rows * cols
    val out = new Array[Byte](m)
    var c = 0
    while (c < cols) {
      var r = 0
      val base = c * rows
      while (r < rows) {
        out(r * cols + c) = data(base + r)
        r += 1
      }
      c += 1
    }
    if (block < m) System.arraycopy(data, block, out, block, m - block)
    out
  }

  private def concat(parts: Array[Array[Byte]]): Array[Byte] = {
    val total = parts.foldLeft(0)(_ + _.length)
    val out = new Array[Byte](total)
    var pos = 0
    var i = 0
    while (i < parts.length) {
      val p = parts(i)
      System.arraycopy(p, 0, out, pos, p.length)
      pos += p.length
      i += 1
    }
    out
  }
}
