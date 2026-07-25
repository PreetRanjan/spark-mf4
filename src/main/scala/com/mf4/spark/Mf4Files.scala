package com.mf4.spark

import com.mf4.io.BinarySource
import com.mf4.model.{Mdf4File, Mdf4Group}
import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.fs.{FileStatus, Path}

/** Path expansion and small helpers shared by the DataSourceV2 stack. */
object Mf4Files {

  /** Extract input paths from the reader options (`path` and/or `paths`). */
  def paths(options: Map[String, String]): Seq[String] = {
    val single = options.get("path").toSeq
    val many = options.get("paths").toSeq.flatMap(parseJsonArray)
    (single ++ many).distinct
  }

  /** A load(a, b, ...) call encodes the list as a JSON array string in `paths`. */
  private def parseJsonArray(s: String): Seq[String] =
    """"((?:[^"\\]|\\.)*)"""".r.findAllMatchIn(s).map(_.group(1)).map(_.replace("\\\"", "\"")).toSeq

  /** Expand paths (globs, directories) into concrete `.mf4` file paths. */
  def listFiles(conf: Configuration, inputs: Seq[String]): Seq[String] = {
    inputs.flatMap { p =>
      val path = new Path(p)
      val fs = path.getFileSystem(conf)
      val matched: Seq[FileStatus] = Option(fs.globStatus(path)).getOrElse(Array.empty[FileStatus]).toSeq
      matched.flatMap { st =>
        if (st.isDirectory) fs.listStatus(st.getPath).filter(_.isFile).map(_.getPath.toString).toSeq
        else Seq(st.getPath.toString)
      }
    }.distinct
  }

  /** Open a file as a random-access source and run `f`, always closing it. */
  def withSource[T](conf: Configuration, path: String)(f: BinarySource => T): T = {
    val p = new Path(path)
    val fs = p.getFileSystem(conf)
    val source = HadoopBinarySource.open(fs, p)
    try f(source) finally source.close()
  }

  /** Select the configured channel group for wide mode, bounds-checked. */
  def selectGroup(mdf: Mdf4File, opts: Mf4Options): Mdf4Group = {
    if (opts.channelGroup < 0 || opts.channelGroup >= mdf.groupCount) {
      throw new IllegalArgumentException(
        s"channelGroup ${opts.channelGroup} out of range (file has ${mdf.groupCount} groups)"
      )
    }
    mdf.group(opts.channelGroup)
  }
}
