package com.mf4.spark

/** Output shape of the reader. */
sealed trait Mf4Mode
object Mf4Mode {
  /** One column per channel of the selected group (master -> `timestamp`). */
  case object Wide extends Mf4Mode
  /** Tidy schema across all groups: (timestamp, group, channel, value, unit). */
  case object Long extends Mf4Mode

  def parse(s: String): Mf4Mode = s.trim.toLowerCase match {
    case "wide" => Wide
    case "long" => Long
    case other  => throw new IllegalArgumentException(s"Unknown mf4 mode '$other' (use 'wide' or 'long')")
  }
}

/**
 * Reader options for the `mf4` data source.
 *
 * @param mode           `wide` (default) or `long`.
 * @param channelGroup   which channel group to expose in `wide` mode (default 0).
 * @param timeColumn     name of the master/time column in `wide` mode.
 * @param includeInvalid if true, invalid samples are emitted as their raw value
 *                       instead of null (default false -> null).
 */
final case class Mf4Options(
    mode: Mf4Mode,
    channelGroup: Int,
    timeColumn: String,
    includeInvalid: Boolean,
    maxRecordsPerPartition: Int,
    dbc: Option[String]
) {
  /** When a DBC is supplied, the reader decodes CAN frames into signal rows. */
  def canDecode: Boolean = dbc.isDefined
}

object Mf4Options {
  val ModeKey = "mode"
  val ChannelGroupKey = "channelGroup"
  val TimeColumnKey = "timeColumn"
  val IncludeInvalidKey = "includeInvalid"
  val MaxRecordsPerPartitionKey = "maxRecordsPerPartition"
  val DbcKey = "dbc"

  val DefaultMaxRecordsPerPartition = 1000000

  def from(options: Map[String, String]): Mf4Options = {
    // Spark lower-cases option keys; look them up case-insensitively.
    val lower = options.map { case (k, v) => k.toLowerCase -> v }
    Mf4Options(
      mode = lower.get(ModeKey.toLowerCase).map(Mf4Mode.parse).getOrElse(Mf4Mode.Wide),
      channelGroup = lower.get(ChannelGroupKey.toLowerCase).map(_.toInt).getOrElse(0),
      timeColumn = lower.getOrElse(TimeColumnKey.toLowerCase, "timestamp"),
      includeInvalid = lower.get(IncludeInvalidKey.toLowerCase).exists(_.toBoolean),
      maxRecordsPerPartition =
        lower.get(MaxRecordsPerPartitionKey.toLowerCase).map(_.toInt).filter(_ > 0)
          .getOrElse(DefaultMaxRecordsPerPartition),
      dbc = lower.get(DbcKey.toLowerCase).filter(_.nonEmpty)
    )
  }
}
