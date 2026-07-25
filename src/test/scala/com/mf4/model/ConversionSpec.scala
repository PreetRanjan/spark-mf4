package com.mf4.model

import com.mf4.blocks.{BlockHeader, CcBlock, Mdf4Constants}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

/** Unit tests for conversion math and CCBLOCK resolution. */
class ConversionSpec extends AnyFunSuite with Matchers {

  private val Tol = 1e-9
  private def d(v: MdfValue): Double = v.asDouble

  private def cc(ccType: Int, values: Array[Double] = Array.empty, refs: Array[Long] = Array.empty): CcBlock =
    CcBlock(BlockHeader(Mdf4Constants.ID_CC, 0, 0, 0), ccType, refs.length, values, refs)

  test("identity conversion returns the raw value") {
    d(Conversion.Identity(42.0)) shouldBe 42.0
  }

  test("linear conversion computes offset + factor * raw") {
    val c = Conversion.Linear(offset = 10.0, factor = 0.5)
    d(c(0.0)) shouldBe 10.0
    d(c(4.0)) shouldBe 12.0
    d(c(-2.0)) shouldBe 9.0
  }

  test("value-to-value with interpolation interpolates between keys") {
    val c = Conversion.ValueToValue(Array(0.0, 10.0, 20.0), Array(0.0, 100.0, 200.0), interpolate = true)
    d(c(0.0)) shouldBe (0.0 +- Tol)
    d(c(5.0)) shouldBe (50.0 +- Tol)
    d(c(15.0)) shouldBe (150.0 +- Tol)
    d(c(-5.0)) shouldBe (0.0 +- Tol)
    d(c(25.0)) shouldBe (200.0 +- Tol)
  }

  test("value-to-value without interpolation snaps to the nearest key") {
    val c = Conversion.ValueToValue(Array(0.0, 10.0, 20.0), Array(1.0, 2.0, 3.0), interpolate = false)
    d(c(1.0)) shouldBe 1.0
    d(c(6.0)) shouldBe 2.0
    d(c(14.0)) shouldBe 2.0
    d(c(16.0)) shouldBe 3.0
  }

  test("rational conversion evaluates the quadratic ratio") {
    // (x^2 + 0 + 0) / (0 + 0 + 1) = x^2
    val c = Conversion.Rational(Array(1.0, 0.0, 0.0, 0.0, 0.0, 1.0))
    d(c(3.0)) shouldBe (9.0 +- Tol)
    d(c(-2.0)) shouldBe (4.0 +- Tol)
  }

  test("algebraic conversion evaluates a formula in X") {
    val c = Conversion.Algebraic("4*X/10 + 2")
    d(c(0.0)) shouldBe (2.0 +- Tol)
    d(c(5.0)) shouldBe (4.0 +- Tol)
    d(c(-5.0)) shouldBe (0.0 +- Tol)
  }

  test("value-to-text maps keys to enum strings with a default") {
    val c = Conversion.ValueToText(Array(0.0, 1.0, 2.0), Array("P", "R", "N"), "?")
    c(1.0) shouldBe MdfValue.Text("R")
    c(2.0) shouldBe MdfValue.Text("N")
    c(9.0) shouldBe MdfValue.Text("?")
    c.isTextual shouldBe true
  }

  test("value-range-to-text maps ranges to enum strings") {
    val c = Conversion.ValueRangeToText(Array(0.0, 10.0), Array(9.0, 19.0), Array("low", "high"), "out")
    c(5.0) shouldBe MdfValue.Text("low")
    c(15.0) shouldBe MdfValue.Text("high")
    c(25.0) shouldBe MdfValue.Text("out")
  }

  test("Conversion.fromCc resolves a linear CCBLOCK") {
    val c = Conversion.fromCc(cc(Mdf4Constants.ConversionType.Linear, Array(10.0, 0.5)), _ => "")
    c shouldBe a[Conversion.Linear]
    d(c(4.0)) shouldBe 12.0
  }

  test("Conversion.fromCc resolves value-to-text with a text resolver") {
    // 2 keys, 3 refs (2 texts + default). resolveText returns per-address text.
    val texts = Map(100L -> "P", 101L -> "R", 102L -> "def")
    val block = cc(Mdf4Constants.ConversionType.ValueToText, Array(0.0, 1.0), Array(100L, 101L, 102L))
    val c = Conversion.fromCc(block, texts)
    c shouldBe a[Conversion.ValueToText]
    c(0.0) shouldBe MdfValue.Text("P")
    c(1.0) shouldBe MdfValue.Text("R")
    c(5.0) shouldBe MdfValue.Text("def")
  }

  test("Conversion.fromCc falls back to identity for unsupported types") {
    Conversion.fromCc(cc(Mdf4Constants.ConversionType.TextToText), _ => "") shouldBe Conversion.Identity
  }
}
