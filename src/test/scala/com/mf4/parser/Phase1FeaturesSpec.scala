package com.mf4.parser

import com.mf4.model.MdfValue
import com.mf4.testutil.Fixtures
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

/**
 * Phase 1 feature coverage against asammdf oracles: value-to-text (enum)
 * conversions, VLSD string channels, and record-id demux of unsorted groups.
 */
class Phase1FeaturesSpec extends AnyFunSuite with Matchers {

  private def textColumn(name: String, channel: String): Seq[String] = {
    val src = Fixtures.source(name)
    try {
      val g = Mdf4Parser.parse(src).group(0)
      val ch = g.channels.find(_.name == channel).getOrElse(fail(s"no channel $channel"))
      val gd = GroupData.read(src, g)
      gd.column(ch).map {
        case Some(MdfValue.Text(s)) => s
        case Some(other)            => fail(s"expected text, got $other")
        case None                   => ""
      }.toSeq
    } finally src.close()
  }

  test("value-to-text (enum) conversion yields the expected strings") {
    val exp = Fixtures.expected("enum_conversion.mf4").channel(0, "Gear").texts.get
    textColumn("enum_conversion.mf4", "Gear") shouldBe exp
  }

  test("VLSD string channel decodes to the expected strings") {
    val exp = Fixtures.expected("string_channel.mf4").channel(0, "Label").texts.get
    textColumn("string_channel.mf4", "Label") shouldBe exp
  }

  test("enum channel is typed as a string value kind") {
    val src = Fixtures.source("enum_conversion.mf4")
    try {
      val gear = Mdf4Parser.parse(src).group(0).channels.find(_.name == "Gear").get
      gear.isString shouldBe true
      gear.conversion.isTextual shouldBe true
    } finally src.close()
  }

  test("DataGroupDemux routes interleaved records by record id") {
    // Two groups: id 1 -> 2-byte records, id 2 -> 1-byte records. 1-byte id prefix.
    val data = Array[Byte](
      1, 0x0A, 0x0B, // id 1, record {0A,0B}
      2, 0x21,       // id 2, record {21}
      1, 0x0C, 0x0D, // id 1, record {0C,0D}
      2, 0x22        // id 2, record {22}
    )
    val layout = Map(1L -> 2, 2L -> 1)
    val out = DataGroupDemux.demux(data, recIdSize = 1, layout)
    out(1L).toSeq shouldBe Seq[Byte](0x0A, 0x0B, 0x0C, 0x0D)
    out(2L).toSeq shouldBe Seq[Byte](0x21, 0x22)
  }
}
