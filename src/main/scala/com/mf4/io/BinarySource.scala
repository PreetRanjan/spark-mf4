package com.mf4.io

import java.io.{Closeable, RandomAccessFile}
import java.nio.file.{Files, Path}

/**
 * A seekable, random-access view over the raw bytes of an MDF4 file.
 *
 * MDF4 is a link-based binary format: blocks reference each other by absolute
 * byte offset within the file, so parsing is inherently random-access rather
 * than streaming. Implementations must support reading an arbitrary window of
 * bytes at any position.
 */
trait BinarySource extends Closeable {

  /** Total number of bytes in the underlying file. */
  def size: Long

  /**
   * Read `len` bytes starting at absolute offset `pos`.
   *
   * @throws IllegalArgumentException if the requested window falls outside the file.
   */
  def read(pos: Long, len: Int): Array[Byte]

  override def close(): Unit = ()

  protected def checkRange(pos: Long, len: Int): Unit = {
    if (pos < 0 || len < 0 || pos + len > size) {
      throw new IllegalArgumentException(
        s"Read out of bounds: pos=$pos len=$len size=$size"
      )
    }
  }
}

object BinarySource {

  /** Wrap an in-memory byte array. Convenient for tests and small files. */
  def fromBytes(bytes: Array[Byte]): BinarySource = new ArraySource(bytes)

  /** Read an entire file into memory and wrap it. */
  def fromPath(path: Path): BinarySource = new ArraySource(Files.readAllBytes(path))

  /** Random-access view over a file on disk without loading it fully. */
  def fromFile(raf: RandomAccessFile): BinarySource = new RandomAccessSource(raf)
}

/** In-memory implementation backed by a byte array. */
final class ArraySource(private val bytes: Array[Byte]) extends BinarySource {
  override def size: Long = bytes.length.toLong

  override def read(pos: Long, len: Int): Array[Byte] = {
    checkRange(pos, len)
    val out = new Array[Byte](len)
    System.arraycopy(bytes, pos.toInt, out, 0, len)
    out
  }
}

/** Disk-backed implementation using RandomAccessFile. */
final class RandomAccessSource(raf: RandomAccessFile) extends BinarySource {
  override def size: Long = raf.length()

  override def read(pos: Long, len: Int): Array[Byte] = {
    checkRange(pos, len)
    val out = new Array[Byte](len)
    raf.seek(pos)
    raf.readFully(out)
    out
  }

  override def close(): Unit = raf.close()
}
