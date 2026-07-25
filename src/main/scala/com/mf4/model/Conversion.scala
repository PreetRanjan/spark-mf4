package com.mf4.model

import com.mf4.blocks.{CcBlock, Mdf4Constants}

/**
 * A resolved channel-value conversion: maps a raw numeric sample to its
 * physical value, which may be numeric or textual (enum / value-to-text).
 * Kept in the model layer so the decoder and tests can apply and inspect
 * conversions without re-reading blocks.
 *
 * Supported: identity, linear, value-to-value tabular, rational, algebraic
 * (arithmetic formula), value-to-text and value-range-to-text (enums).
 * Unsupported CC types resolve to [[Identity]] (raw pass-through) and are
 * flagged separately by the validator.
 */
sealed trait Conversion {
  def apply(raw: Double): MdfValue

  /** True if this conversion changes the raw value. */
  def isIdentity: Boolean = false

  /** True if this conversion yields text (enum) rather than numbers. */
  def isTextual: Boolean = false
}

object Conversion {

  /** 1:1 pass-through. */
  case object Identity extends Conversion {
    def apply(raw: Double): MdfValue = MdfValue.Num(raw)
    override def isIdentity: Boolean = true
  }

  /** phys = offset + factor * raw. */
  final case class Linear(offset: Double, factor: Double) extends Conversion {
    def apply(raw: Double): MdfValue = MdfValue.Num(offset + factor * raw)
    override def isIdentity: Boolean = offset == 0.0 && factor == 1.0
  }

  /**
   * Value-to-value tabular conversion. `keys` are sorted ascending and paired
   * with `values`. With `interpolate = true`, values between keys are linearly
   * interpolated; otherwise the nearest key's value is used.
   */
  final case class ValueToValue(
      keys: Array[Double],
      values: Array[Double],
      interpolate: Boolean
  ) extends Conversion {
    def apply(raw: Double): MdfValue = MdfValue.Num(compute(raw))

    private def compute(raw: Double): Double = {
      val n = keys.length
      if (n == 0) return raw
      if (raw <= keys(0)) return values(0)
      if (raw >= keys(n - 1)) return values(n - 1)

      var lo = 0
      var hi = n - 1
      while (hi - lo > 1) {
        val mid = (lo + hi) >>> 1
        if (keys(mid) <= raw) lo = mid else hi = mid
      }

      if (!interpolate) {
        if (raw - keys(lo) <= keys(hi) - raw) values(lo) else values(hi)
      } else {
        val span = keys(hi) - keys(lo)
        if (span == 0.0) values(lo)
        else values(lo) + (values(hi) - values(lo)) * (raw - keys(lo)) / span
      }
    }
  }

  /**
   * Rational conversion:
   * phys = (p0·x² + p1·x + p2) / (p3·x² + p4·x + p5).
   */
  final case class Rational(p: Array[Double]) extends Conversion {
    def apply(raw: Double): MdfValue = {
      val x = raw
      val num = p(0) * x * x + p(1) * x + p(2)
      val den = p(3) * x * x + p(4) * x + p(5)
      MdfValue.Num(if (den == 0.0) Double.NaN else num / den)
    }
  }

  /** Arithmetic formula in `X`, e.g. "4*X/10 + 2". Falls back to raw on error. */
  final case class Algebraic(formula: String) extends Conversion {
    private val fn: Double => Double = FormulaEval.compile(formula)
    def apply(raw: Double): MdfValue = MdfValue.Num(fn(raw))
  }

  /**
   * Value-to-text (enum): each key maps to a text; values not matching any key
   * map to `default`.
   */
  final case class ValueToText(keys: Array[Double], texts: Array[String], default: String)
      extends Conversion {
    override def isTextual: Boolean = true
    def apply(raw: Double): MdfValue = {
      var i = 0
      while (i < keys.length) {
        if (raw == keys(i)) return MdfValue.Text(texts(i))
        i += 1
      }
      MdfValue.Text(default)
    }
  }

  /**
   * Value-range-to-text (enum): each `[lower_i, upper_i]` inclusive range maps
   * to a text; values in no range map to `default`.
   */
  final case class ValueRangeToText(
      lowers: Array[Double],
      uppers: Array[Double],
      texts: Array[String],
      default: String
  ) extends Conversion {
    override def isTextual: Boolean = true
    def apply(raw: Double): MdfValue = {
      var i = 0
      while (i < lowers.length) {
        if (raw >= lowers(i) && raw <= uppers(i)) return MdfValue.Text(texts(i))
        i += 1
      }
      MdfValue.Text(default)
    }
  }

  /**
   * Resolve a CCBLOCK into a [[Conversion]]. `resolveText` reads a TXBLOCK's
   * text given its address (used by enum conversions); it should return "" for
   * nil / non-text references. Unsupported or malformed types fall back to
   * [[Identity]].
   */
  def fromCc(cc: CcBlock, resolveText: Long => String): Conversion = {
    val CT = Mdf4Constants.ConversionType
    cc.ccType match {
      case CT.Identity => Identity

      case CT.Linear if cc.values.length >= 2 =>
        Linear(cc.values(0), cc.values(1))

      case CT.Rational if cc.values.length >= 6 =>
        Rational(cc.values.take(6))

      case CT.Algebraic if cc.refs.nonEmpty =>
        val f = resolveText(cc.refs(0))
        if (f.nonEmpty) Algebraic(f) else Identity

      case CT.ValueToValueInterp | CT.ValueToValueNoInterp if cc.values.length >= 2 =>
        val pairs = cc.values.grouped(2).collect { case Array(k, v) => (k, v) }.toArray
        ValueToValue(pairs.map(_._1), pairs.map(_._2), interpolate = cc.ccType == CT.ValueToValueInterp)

      case CT.ValueToText if cc.refs.length >= 1 && cc.values.length >= 1 =>
        // n keys (cc_val), n texts + 1 default (cc_ref).
        val n = math.min(cc.values.length, cc.refs.length - 1)
        val keys = cc.values.take(n)
        val texts = (0 until n).map(i => resolveText(cc.refs(i))).toArray
        val default = resolveText(cc.refs(cc.refs.length - 1))
        ValueToText(keys, texts, default)

      case CT.ValueRangeToText if cc.refs.length >= 1 && cc.values.length >= 2 =>
        // n (min,max) pairs (cc_val), n texts + 1 default (cc_ref).
        val n = math.min(cc.values.length / 2, cc.refs.length - 1)
        val lowers = (0 until n).map(i => cc.values(2 * i)).toArray
        val uppers = (0 until n).map(i => cc.values(2 * i + 1)).toArray
        val texts = (0 until n).map(i => resolveText(cc.refs(i))).toArray
        val default = resolveText(cc.refs(cc.refs.length - 1))
        ValueRangeToText(lowers, uppers, texts, default)

      case _ => Identity
    }
  }
}
