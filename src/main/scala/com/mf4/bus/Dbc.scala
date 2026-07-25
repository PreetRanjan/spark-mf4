package com.mf4.bus

import com.mf4.io.BinarySource

import java.nio.charset.StandardCharsets
import scala.collection.mutable

/**
 * A CAN signal definition from a DBC database.
 *
 * @param startBit     DBC start bit (LSB for little-endian, sawtooth MSB for big-endian).
 * @param size         bit length.
 * @param littleEndian true for Intel (`@1`), false for Motorola (`@0`).
 * @param signed       true for signed (`-`) signals.
 * @param valueTable   raw value -> enum text (VAL_), empty if none.
 */
final case class CanSignal(
    name: String,
    startBit: Int,
    size: Int,
    littleEndian: Boolean,
    signed: Boolean,
    factor: Double,
    offset: Double,
    unit: String,
    valueTable: Map[Long, String]
)

/** A CAN message (BO_) and its signals, keyed elsewhere by normalized id. */
final case class CanMessage(id: Long, extended: Boolean, name: String, dlc: Int, signals: Seq[CanSignal])

/**
 * A parsed DBC database. Messages are looked up by arbitration id (the extended
 * flag bit is ignored; only the low 29 bits are matched, which is what MDF CAN
 * frames carry).
 */
final class Dbc(val messages: Vector[CanMessage]) extends Serializable {
  private val byId: Map[Long, CanMessage] =
    messages.map(m => (m.id & Dbc.IdMask) -> m).toMap

  def message(canId: Long): Option[CanMessage] = byId.get(canId & Dbc.IdMask)
  def isEmpty: Boolean = messages.isEmpty
}

object Dbc {
  private val IdMask = 0x1fffffffL
  private val ExtendedFlag = 0x80000000L

  private val Bo = """\s*BO_\s+(\d+)\s+(\w+)\s*:\s*(\d+)\s+(\w+).*""".r
  // name, [optional mux token], start|size@order sign (factor,offset) [min|max] "unit"
  private val Sg =
    """\s*SG_\s+(\w+)\s*\w*\s*:\s*(\d+)\|(\d+)@([01])([+-])\s*\(([-+0-9.eE]+),([-+0-9.eE]+)\)\s*\[[^\]]*\]\s*"([^"]*)".*""".r
  private val Val = """\s*VAL_\s+(\d+)\s+(\w+)\s+(.*);\s*""".r
  private val ValPair = """(-?\d+)\s+"([^"]*)"""".r

  def parse(text: String): Dbc = {
    val messages = mutable.ArrayBuffer.empty[MutableMsg]
    var current: Option[MutableMsg] = None
    // Deferred value tables: (msgId, signalName) -> table.
    val valTables = mutable.Map.empty[(Long, String), Map[Long, String]]

    text.linesIterator.foreach {
      case Bo(id, name, dlc, _) =>
        val raw = id.toLong
        val m = new MutableMsg(raw & IdMask, (raw & ExtendedFlag) != 0, name, dlc.toInt)
        messages += m
        current = Some(m)
      case Sg(name, start, size, order, sign, factor, offset, unit) =>
        current.foreach { m =>
          m.signals += CanSignal(name, start.toInt, size.toInt, order == "1", sign == "-",
            factor.toDouble, offset.toDouble, unit, Map.empty)
        }
      case Val(id, signal, rest) =>
        val table = ValPair.findAllMatchIn(rest).map(m => m.group(1).toLong -> m.group(2)).toMap
        valTables((id.toLong & IdMask, signal)) = table
      case _ => // ignore other lines
    }

    val finalized = messages.map { m =>
      val signals = m.signals.map { s =>
        valTables.get((m.id, s.name)).map(t => s.copy(valueTable = t)).getOrElse(s)
      }.toVector
      CanMessage(m.id, m.extended, m.name, m.dlc, signals)
    }.toVector
    new Dbc(finalized)
  }

  def read(src: BinarySource): Dbc =
    parse(new String(src.read(0, src.size.toInt), StandardCharsets.ISO_8859_1))

  private final class MutableMsg(val id: Long, val extended: Boolean, val name: String, val dlc: Int) {
    val signals = mutable.ArrayBuffer.empty[CanSignal]
  }
}
