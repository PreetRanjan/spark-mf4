package com.mf4.spark

import com.mf4.model.{Mdf4Channel, Mdf4Group, ValueKind}
import org.apache.spark.sql.types._

import scala.collection.mutable

/**
 * Derives the Spark [[StructType]] for an MDF4 read and, crucially, the exact
 * ordered channel-to-column mapping the reader must follow so that schema
 * inference and row production never drift apart.
 *
 * All value columns are `DoubleType` and nullable (a null encodes an invalid
 * sample). Wide mode exposes one group; long mode is a fixed tidy schema.
 */
object Mf4SchemaInference {

  /** A resolved wide-mode column: its Spark name and the channel it reads. */
  final case class WideColumn(name: String, channel: Mdf4Channel)

  /**
   * Ordered wide-mode columns for a group: the master (as `timeColumn`) first,
   * if present, then every numeric data channel in file order. Names are made
   * unique and non-empty so they are valid Spark column names.
   */
  def wideColumns(group: Mdf4Group, opts: Mf4Options): Seq[WideColumn] = {
    val used = mutable.HashSet.empty[String]
    val out = mutable.ArrayBuffer.empty[WideColumn]

    def add(desired: String, ch: Mdf4Channel): Unit = {
      val name = uniqueName(desired, used)
      used += name
      out += WideColumn(name, ch)
    }

    group.master.foreach(m => add(opts.timeColumn, m))
    group.dataChannels
      .filter(isDecodable)
      .zipWithIndex
      .foreach { case (ch, i) =>
        val desired = if (ch.name.nonEmpty) ch.name else s"channel_$i"
        add(desired, ch)
      }
    out.toSeq
  }

  /** The Spark type for a channel, based on its value kind. */
  def sparkType(ch: Mdf4Channel): DataType = ch.valueKind match {
    case ValueKind.Numeric    => DoubleType
    case ValueKind.StringKind => StringType
    case ValueKind.Binary     => BinaryType
  }

  private def isDecodable(ch: Mdf4Channel): Boolean =
    ch.isSupportedNumeric || ch.isString || ch.isBinary

  def wideSchema(group: Mdf4Group, opts: Mf4Options): StructType =
    StructType(wideColumns(group, opts).map(c => StructField(c.name, sparkType(c.channel), nullable = true)))

  /**
   * Fixed schema for CAN/LIN signal decoding (`option("dbc", ...)`): one row per
   * decoded signal per frame. Numeric signals fill `value`; enum signals fill
   * `value_text`.
   */
  val canSignalSchema: StructType = StructType(Seq(
    StructField("timestamp", DoubleType, nullable = true),
    StructField("can_id", LongType, nullable = false),
    StructField("message", StringType, nullable = false),
    StructField("signal", StringType, nullable = false),
    StructField("value", DoubleType, nullable = true),
    StructField("value_text", StringType, nullable = true),
    StructField("unit", StringType, nullable = true)
  ))

  /**
   * Fixed long/tidy schema. Numeric samples populate `value`; text/enum samples
   * populate `value_text` (the other is null).
   */
  val longSchema: StructType = StructType(Seq(
    StructField("timestamp", DoubleType, nullable = true),
    StructField("group", IntegerType, nullable = false),
    StructField("channel", StringType, nullable = false),
    StructField("value", DoubleType, nullable = true),
    StructField("value_text", StringType, nullable = true),
    StructField("unit", StringType, nullable = true)
  ))

  private def uniqueName(desired: String, used: mutable.HashSet[String]): String = {
    val base = sanitize(desired)
    if (!used.contains(base)) base
    else {
      var i = 1
      while (used.contains(s"${base}_$i")) i += 1
      s"${base}_$i"
    }
  }

  /** Replace characters that are awkward in Spark column names. */
  private def sanitize(name: String): String = {
    val cleaned = name.map(c => if (c == '.' || c == ' ' || c == ',' || c == ';') '_' else c)
    if (cleaned.isEmpty) "channel" else cleaned
  }
}
