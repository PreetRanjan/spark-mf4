package com.mf4.parser

import com.mf4.io.BinarySource
import com.mf4.model.{MdfValue, Mdf4Channel, Mdf4Group}

/**
 * Materialises the record bytes of a channel group (or a cycle-range slice of
 * one) and provides random access to decoded typed values by cycle and channel.
 * Handles virtual master channels (value derived from the absolute cycle index)
 * and VLSD channels (values in a per-channel signal-data block).
 *
 * `baseCycle` is the absolute cycle index of the first record in `records`; it
 * is non-zero when this holds a partition's slice, so virtual/master channels
 * still compute correct absolute values.
 */
final class GroupData private (
    val group: Mdf4Group,
    private val records: Array[Byte],
    private val vlsdData: Map[Int, Array[Byte]],
    val baseCycle: Int
) {

  private val recordLen: Int = group.recordLength

  /** Number of complete records present in this (possibly sliced) data. */
  val cycleCount: Int =
    if (recordLen <= 0) 0 else records.length / recordLen

  /** Decoded value of `ch` at local `cycle`, or None if invalid. */
  def value(cycle: Int, ch: Mdf4Channel, respectInvalid: Boolean = true): Option[MdfValue] = {
    if (ch.isVirtual) {
      // Virtual channels have no stored bytes; raw value is the absolute cycle.
      Some(ch.conversion.apply((baseCycle + cycle).toDouble))
    } else {
      RecordDecoder.decode(
        records, cycle * recordLen, group, ch, respectInvalid,
        vlsdData.getOrElse(ch.byteOffset, null)
      )
    }
  }

  /** All decoded values of one channel, in cycle order. */
  def column(ch: Mdf4Channel): Array[Option[MdfValue]] = {
    val out = new Array[Option[MdfValue]](cycleCount)
    var i = 0
    while (i < cycleCount) { out(i) = value(i, ch); i += 1 }
    out
  }

  /** Convenience: numeric column, for tests. */
  def doubleColumn(ch: Mdf4Channel): Array[Option[Double]] =
    column(ch).map(_.map(_.asDouble))
}

object GroupData {

  /** Read a whole group from the source, demultiplexing unsorted data groups. */
  def read(src: BinarySource, group: Mdf4Group): GroupData = {
    val raw = DataBlockReader.readGroupAll(src, group)
    val records =
      if (group.sorted) raw
      else DataGroupDemux
        .demux(raw, group.recordIdSize, group.siblingLayout.toMap)
        .getOrElse(group.recordId, Array.emptyByteArray)
    fromBytes(src, group, records, baseCycle = 0)
  }

  /** Build from already-materialised record bytes (e.g. a partition slice). */
  def fromBytes(src: BinarySource, group: Mdf4Group, records: Array[Byte], baseCycle: Int = 0): GroupData = {
    val vlsd = group.channels.iterator
      .filter(_.isVlsd)
      .flatMap(ch => ch.signalDataAddress.map(a => ch.byteOffset -> DataBlockReader.readAll(src, Some(a))))
      .toMap
    new GroupData(group, records, vlsd, baseCycle)
  }
}
