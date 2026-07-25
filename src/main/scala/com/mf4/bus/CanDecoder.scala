package com.mf4.bus

import com.mf4.model.MdfValue

/** One decoded signal from a CAN frame. */
final case class DecodedSignal(message: String, name: String, value: MdfValue, unit: String)

/**
 * Decodes raw CAN frames into physical signal values using a [[Dbc]].
 *
 * Bit extraction follows the DBC conventions, verified against `canmatrix`:
 *  - Little-endian (Intel, `@1`): bits numbered LSB-first across the payload;
 *    the signal's LSB is at `startBit`.
 *  - Big-endian (Motorola, `@0`): MSB-first "sawtooth"; from the start bit we
 *    walk down within a byte, then jump to the next byte's MSB.
 *
 * A signal with a value table (VAL_) yields the enum [[MdfValue.Text]] when the
 * raw value matches; otherwise a numeric [[MdfValue.Num]] of `raw*factor+offset`.
 */
object CanDecoder {

  /** Decode every signal of the message matching `canId`, or Nil if unknown. */
  def decode(dbc: Dbc, canId: Long, data: Array[Byte]): Seq[DecodedSignal] =
    dbc.message(canId) match {
      case Some(msg) => msg.signals.map(s => DecodedSignal(msg.name, s.name, decodeSignal(s, data), s.unit))
      case None      => Seq.empty
    }

  /** Decode a single signal's value from the payload. */
  def decodeSignal(sig: CanSignal, data: Array[Byte]): MdfValue = {
    val raw = rawValue(sig, data)
    sig.valueTable.get(raw) match {
      case Some(text) => MdfValue.Text(text)
      case None       => MdfValue.Num(raw.toDouble * sig.factor + sig.offset)
    }
  }

  /** The signed/unsigned integer raw value of a signal. */
  def rawValue(sig: CanSignal, data: Array[Byte]): Long = {
    val unsigned = if (sig.littleEndian) extractLE(data, sig.startBit, sig.size)
                   else extractBE(data, sig.startBit, sig.size)
    if (sig.signed && sig.size < 64) signExtend(unsigned, sig.size) else unsigned
  }

  private def bitOf(data: Array[Byte], bit: Int): Long = {
    val byteIndex = bit >> 3
    if (byteIndex < 0 || byteIndex >= data.length) 0L
    else ((data(byteIndex) >> (bit & 7)) & 1).toLong
  }

  /** Intel: signal LSB at startBit, bits increase in significance. */
  private def extractLE(data: Array[Byte], start: Int, size: Int): Long = {
    var result = 0L
    var i = 0
    while (i < size) {
      result |= bitOf(data, start + i) << i
      i += 1
    }
    result
  }

  /** Motorola: MSB-first sawtooth from startBit. */
  private def extractBE(data: Array[Byte], start: Int, size: Int): Long = {
    var result = 0L
    var bit = start
    var i = 0
    while (i < size) {
      result = (result << 1) | bitOf(data, bit)
      bit = if ((bit & 7) == 0) bit + 15 else bit - 1
      i += 1
    }
    result
  }

  private def signExtend(raw: Long, size: Int): Long = {
    val signBit = 1L << (size - 1)
    if ((raw & signBit) != 0L) raw | ~((1L << size) - 1L) else raw
  }
}
