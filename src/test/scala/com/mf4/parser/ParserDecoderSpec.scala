package com.mf4.parser

import com.mf4.testutil.Fixtures
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

/**
 * Verifies the pure-Scala parser and decoder against real asammdf-generated
 * fixtures: every decoded physical value must match asammdf's own read-back
 * (the `.expected.json` oracle), for both uncompressed (DT) and compressed
 * transposed-deflate (DZ) files, and for multi-group files.
 */
class ParserDecoderSpec extends AnyFunSuite with Matchers {

  private val Tol = 1e-4

  private def checkFixture(name: String): Unit = {
    val src = Fixtures.source(name)
    try {
      val mdf = MdfParser.parse(src)
      val exp = Fixtures.expected(name)

      mdf.groupCount shouldBe exp.groups.length

      mdf.groups.zip(exp.groups).foreach { case (g, eg) =>
        val gd = GroupData.read(src, g)
        gd.cycleCount shouldBe eg.cycleCount

        // Master (time) channel matches the expected master values.
        g.master.foreach { m =>
          val got = gd.doubleColumn(m).map(_.getOrElse(fail(s"invalid master sample in $name")))
          got.zip(eg.master).foreach { case (a, b) => a shouldBe (b +- Tol) }
        }

        // Each numeric data channel matches, looked up by name.
        g.dataChannels.filter(_.isSupportedNumeric).foreach { ch =>
          val ec = eg.channels.find(_.name == ch.name)
            .getOrElse(fail(s"expected channel '${ch.name}' missing in $name"))
          ec.values.foreach { expectedVals =>
            val got = gd.doubleColumn(ch).map(_.getOrElse(fail(s"invalid sample for ${ch.name}")))
            withClue(s"$name / ${ch.name}: ") {
              got.length shouldBe expectedVals.length
              got.zip(expectedVals).foreach { case (a, b) => a shouldBe (b +- Tol) }
            }
          }
        }
      }
    } finally src.close()
  }

  test("sorted uncompressed (DT) numeric fixture decodes to expected values") {
    checkFixture("sorted_dt_numeric.mf4")
  }

  test("sorted compressed (DZ, transpose+deflate) fixture decodes to expected values") {
    checkFixture("sorted_dz_numeric.mf4")
  }

  test("multi-group fixture: both groups and their timebases decode correctly") {
    checkFixture("multi_group.mf4")
  }

  test("rational conversion fixture decodes to expected values") {
    checkFixture("rational.mf4")
  }

  test("legacy MDF v3 numeric file decodes to expected values") {
    checkFixture("v3_numeric.mdf")
  }

  test("legacy MDF v3 multi-group file decodes to expected values") {
    checkFixture("v3_multigroup.mdf")
  }

  test("DT and DZ variants of the same data decode identically") {
    val a = Fixtures.source("sorted_dt_numeric.mf4")
    val b = Fixtures.source("sorted_dz_numeric.mf4")
    try {
      val ga = Mdf4Parser.parse(a)
      val gb = Mdf4Parser.parse(b)
      val gda = GroupData.read(a, ga.group(0))
      val gdb = GroupData.read(b, gb.group(0))
      ga.group(0).dataChannels.zip(gb.group(0).dataChannels).foreach { case (ca, cb) =>
        gda.doubleColumn(ca) shouldBe gdb.doubleColumn(cb)
      }
    } finally { a.close(); b.close() }
  }

  test("parser reads channel names, units and identifies the master channel") {
    val src = Fixtures.source("sorted_dt_numeric.mf4")
    try {
      val g = MdfParser.parse(src).group(0)
      g.master.isDefined shouldBe true
      g.dataChannels.map(_.name) should contain allOf ("U8", "I16", "U32", "F32", "F64", "Scaled")
      g.dataChannels.find(_.name == "U32").flatMap(_.unit) shouldBe Some("rpm")
    } finally src.close()
  }
}
