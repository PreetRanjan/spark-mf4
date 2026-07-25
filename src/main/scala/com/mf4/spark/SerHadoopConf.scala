package com.mf4.spark

import org.apache.hadoop.conf.Configuration

import java.io.{IOException, ObjectInputStream, ObjectOutputStream}

/**
 * A serializable wrapper around a Hadoop [[Configuration]] so it can be captured
 * by the reader closure and shipped to executors. (Configuration itself is
 * Writable but not Serializable.)
 */
final class SerHadoopConf(@transient var value: Configuration) extends Serializable {

  @throws(classOf[IOException])
  private def writeObject(out: ObjectOutputStream): Unit = {
    out.defaultWriteObject()
    value.write(out)
  }

  @throws(classOf[IOException])
  private def readObject(in: ObjectInputStream): Unit = {
    value = new Configuration(false)
    value.readFields(in)
  }
}
