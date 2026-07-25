package com.mf4.bus

import com.mf4.model.{MdfValue, Mdf4Channel, Mdf4Group}
import com.mf4.parser.GroupData

/**
 * Recognises MDF4 CAN (or LIN) bus-logging groups and extracts raw frames.
 *
 * Bus loggers (e.g. CANedge) store frames as flat channels — an arbitration-id
 * channel (`*.ID`) and a byte-array payload channel (`*.DataBytes`), optionally
 * a `*.DataLength`/`*.DLC` channel. This reuses the existing numeric and
 * byte-array channel decoding; no composition-channel support is required.
 */
final case class CanGroup(
    idChannel: Mdf4Channel,
    dataChannel: Mdf4Channel,
    lengthChannel: Option[Mdf4Channel]
)

/** A raw frame pulled from one record: id, payload (already length-trimmed). */
final case class CanFrame(canId: Long, data: Array[Byte])

object CanBus {

  /** Detect a CAN/LIN frame group by its id + payload channels. */
  def detect(group: Mdf4Group): Option[CanGroup] = {
    val id = group.channels.find(c => c.name.endsWith(".ID") || c.name == "ID")
    val data = group.channels.find(c => c.name.endsWith(".DataBytes") || c.name == "DataBytes")
    for (i <- id; d <- data) yield {
      val len = group.channels.find(c =>
        c.name.endsWith(".DataLength") || c.name.endsWith(".DataBytesLength") || c.name.endsWith(".DLC"))
      CanGroup(i, d, len)
    }
  }

  /** The frame at `cycle`, or None if the id/payload is missing/invalid. */
  def frameAt(gd: GroupData, cg: CanGroup, cycle: Int): Option[CanFrame] = {
    val id = gd.value(cycle, cg.idChannel).map(_.asDouble.toLong)
    val payload = gd.value(cycle, cg.dataChannel).collect { case MdfValue.Bin(b) => b }
    for (canId <- id; bytes <- payload) yield {
      val n = cg.lengthChannel.flatMap(gd.value(cycle, _)).map(_.asDouble.toInt)
      val trimmed = n match {
        case Some(len) if len >= 0 && len < bytes.length => bytes.take(len)
        case _                                           => bytes
      }
      CanFrame(canId, trimmed)
    }
  }
}
