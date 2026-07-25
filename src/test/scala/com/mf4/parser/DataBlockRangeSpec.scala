package com.mf4.parser

import com.mf4.testutil.Fixtures
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

/**
 * Phase 2: block map and selective range reading over the large, multi-block
 * (HL -> DL -> several DZ) fixture. Verifies that reading a byte range yields
 * exactly the same bytes as a full read, and that decoding a mid-file cycle
 * slice reproduces the known formula (V[i]=i, C[i]=i mod 65536).
 */
class DataBlockRangeSpec extends AnyFunSuite with Matchers {

  test("large fixture is stored as several data blocks") {
    val src = Fixtures.source("large_dz.mf4")
    try {
      val g = Mdf4Parser.parse(src).group(0)
      val blocks = DataBlockReader.blockList(src, g.dataAddress)
      blocks.length should be > 1
      val full = DataBlockReader.readAll(src, g.dataAddress)
      DataBlockReader.totalLength(blocks) shouldBe full.length.toLong
    } finally src.close()
  }

  test("readRange returns the same bytes as a full read, including across block boundaries") {
    val src = Fixtures.source("large_dz.mf4")
    try {
      val g = Mdf4Parser.parse(src).group(0)
      val blocks = DataBlockReader.blockList(src, g.dataAddress)
      val full = DataBlockReader.readAll(src, g.dataAddress)
      val boundary = blocks(0).logicalLength.toLong

      val ranges = Seq(
        (0L, 100L),
        (boundary - 7, boundary + 40), // spans the first/second block boundary
        (full.length - 33L, full.length.toLong),
        (0L, full.length.toLong)
      )
      ranges.foreach { case (from, until) =>
        withClue(s"range [$from,$until): ") {
          DataBlockReader.readRange(src, blocks, from, until).toSeq shouldBe
            full.slice(from.toInt, until.toInt).toSeq
        }
      }
    } finally src.close()
  }

  test("decoding a mid-file cycle slice reproduces the expected values") {
    val src = Fixtures.source("large_dz.mf4")
    try {
      val g = Mdf4Parser.parse(src).group(0)
      val blocks = DataBlockReader.blockList(src, g.dataAddress)
      val recordLen = g.recordLength
      val startCycle = 123456
      val n = 16

      val records = DataBlockReader.readRange(
        src, blocks, startCycle.toLong * recordLen, (startCycle + n).toLong * recordLen)
      val gd = GroupData.fromBytes(src, g, records, baseCycle = startCycle)

      val v = g.dataChannels.find(_.name == "V").get
      val c = g.dataChannels.find(_.name == "C").get
      gd.doubleColumn(v).map(_.get).toSeq shouldBe (startCycle until startCycle + n).map(_.toDouble)
      gd.doubleColumn(c).map(_.get).toSeq shouldBe (startCycle until startCycle + n).map(i => (i % 65536).toDouble)
    } finally src.close()
  }
}
