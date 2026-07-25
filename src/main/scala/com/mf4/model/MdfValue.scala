package com.mf4.model

/**
 * A decoded channel sample. MDF4 channels are not all numeric: string and
 * byte-array channels, and value-to-text (enum) conversions, produce text or
 * binary values. [[MdfValue]] carries whichever a channel yields so the value
 * can flow unchanged from the decoder through schema inference to Spark rows.
 *
 * An invalid sample is represented as `None` (i.e. `Option[MdfValue]`), never
 * as a distinct case here.
 */
sealed trait MdfValue {
  /** Numeric view, or NaN for non-numeric values (callers usually pattern match). */
  def asDouble: Double
}

object MdfValue {
  final case class Num(value: Double) extends MdfValue { def asDouble: Double = value }
  final case class Text(value: String) extends MdfValue { def asDouble: Double = Double.NaN }
  final case class Bin(value: Array[Byte]) extends MdfValue { def asDouble: Double = Double.NaN }

  def num(d: Double): MdfValue = Num(d)
}

/**
 * The Spark-facing kind of a channel's values, decided once from the channel's
 * data type and conversion. Drives schema inference (Double/String/Binary).
 */
sealed trait ValueKind
object ValueKind {
  case object Numeric extends ValueKind
  case object StringKind extends ValueKind
  case object Binary extends ValueKind

  /**
   * The Spark-facing value kind for a channel, from its (MDF4-coded) data type
   * and resolved conversion. A value-to-text conversion makes an otherwise
   * numeric channel textual. Shared by the MDF4 and MDF3 parsers.
   */
  def of(dataType: Int, conversion: Conversion): ValueKind = {
    import com.mf4.blocks.Mdf4Constants.DataType._
    if (conversion.isTextual) StringKind
    else dataType match {
      case StringSbc | StringUtf8 | StringUtf16LE | StringUtf16BE => StringKind
      case ByteArray | MimeSample | MimeStream | CanopenDate | CanopenTime => Binary
      case _ => Numeric
    }
  }
}
