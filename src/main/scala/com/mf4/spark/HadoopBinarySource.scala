package com.mf4.spark

import com.mf4.io.BinarySource
import org.apache.hadoop.fs.{FSDataInputStream, FileSystem, Path}

/**
 * A [[BinarySource]] backed by a Hadoop file, giving the MDF4 parser random
 * access to files on any Hadoop-supported filesystem (local, HDFS, S3, ...)
 * without loading them fully into memory.
 */
final class HadoopBinarySource(in: FSDataInputStream, val size: Long) extends BinarySource {

  override def read(pos: Long, len: Int): Array[Byte] = {
    checkRange(pos, len)
    val out = new Array[Byte](len)
    in.readFully(pos, out, 0, len)
    out
  }

  override def close(): Unit = in.close()
}

object HadoopBinarySource {

  /** Open a path on the given filesystem as a random-access source. */
  def open(fs: FileSystem, path: Path): HadoopBinarySource = {
    val len = fs.getFileStatus(path).getLen
    val in = fs.open(path)
    new HadoopBinarySource(in, len)
  }
}
