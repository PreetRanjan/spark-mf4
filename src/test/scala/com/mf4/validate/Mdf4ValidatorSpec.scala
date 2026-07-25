package com.mf4.validate

import com.mf4.blocks.Mdf4Constants.DataType
import com.mf4.io.BinarySource
import com.mf4.testutil.{Fixtures, MdfBuilder}
import com.mf4.testutil.MdfBuilder.{ChSpec, rec}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

/**
 * Validator test matrix: each crafted input should trip exactly the expected
 * code, and clean files should validate. Corrupt files come both from the
 * byte-patched asammdf fixtures and from the in-memory [[MdfBuilder]].
 */
class Mdf4ValidatorSpec extends AnyFunSuite with Matchers {

  private def validateFixture(name: String): ValidationReport = {
    val src = Fixtures.source(name)
    try Mdf4Validator.validate(src) finally src.close()
  }

  private def validateBytes(bytes: Array[Byte]): ValidationReport =
    Mdf4Validator.validate(BinarySource.fromBytes(bytes))

  // ---- Clean files ---------------------------------------------------------

  test("clean uncompressed fixture validates with no issues") {
    validateFixture("sorted_dt_numeric.mf4").isClean shouldBe true
  }

  test("clean compressed (DZ) fixture is valid") {
    validateFixture("sorted_dz_numeric.mf4").isValid shouldBe true
  }

  test("clean multi-group fixture is valid") {
    validateFixture("multi_group.mf4").isValid shouldBe true
  }

  test("a legacy MDF v3 file validates (light check, no v4 block walk)") {
    validateFixture("v3_numeric.mdf").isValid shouldBe true
  }

  // ---- MAGIC ---------------------------------------------------------------

  test("MAGIC: a non-MDF file is reported and invalid") {
    val r = validateFixture("not_mdf.bin")
    r.hasCode(Mdf4Validator.Code.Magic) shouldBe true
    r.isValid shouldBe false
  }

  test("MAGIC: an unsupported (below 2.0) version number is reported") {
    validateFixture("old_version.mf4").hasCode(Mdf4Validator.Code.Magic) shouldBe true
  }

  // ---- BLOCK_ID ------------------------------------------------------------

  test("BLOCK_ID: a corrupted HD block id is reported") {
    validateFixture("bad_hd.mf4").hasCode(Mdf4Validator.Code.BlockId) shouldBe true
  }

  // ---- LINK_RANGE / LENGTH -------------------------------------------------

  test("truncated file is reported as invalid (link range or length)") {
    val r = validateFixture("truncated.mf4")
    r.isValid shouldBe false
    (r.hasCode(Mdf4Validator.Code.LinkRange) || r.hasCode(Mdf4Validator.Code.Length)) shouldBe true
  }

  // ---- String channels are now decodable (no DTYPE warning) ----------------

  test("a VLSD string-channel file is valid with no dtype warning") {
    val r = validateFixture("string_channel.mf4")
    r.hasCode(Mdf4Validator.Code.DtypeSupported) shouldBe false
    r.isValid shouldBe true
  }

  // ---- UNFINALIZED ---------------------------------------------------------

  test("UNFINALIZED: the unfinalized flag is reported as a warning") {
    val bytes = java.nio.file.Files.readAllBytes(Fixtures.file("sorted_dt_numeric.mf4").toPath)
    bytes(60) = 1 // set id_unfin_flags low byte
    val r = validateBytes(bytes)
    r.hasCode(Mdf4Validator.Code.Unfinalized) shouldBe true
    r.isValid shouldBe true // warning only
  }

  // ---- CYCLE_COUNT (built) -------------------------------------------------

  test("CYCLE_COUNT: cg_cycle_count inconsistent with data size is an error") {
    val cycles = 4
    val records = (0 until cycles).flatMap(i => rec.u8(i)).toArray
    val bytes = MdfBuilder.build(
      channels = Seq(ChSpec("v", DataType.UintLE, 0, 8)),
      cycles = cycles,
      records = records,
      dataBytes = 1,
      cycleCountField = Some((cycles + 5).toLong) // lie about the count
    )
    val r = validateBytes(bytes)
    r.hasCode(Mdf4Validator.Code.CycleCount) shouldBe true
    r.isValid shouldBe false
  }

  // ---- SORTED (built) ------------------------------------------------------

  test("SORTED: a data group with a record id size is warned as unsorted") {
    val cycles = 2
    // With rec id size 1, each record is prefixed by 1 id byte.
    val records = (0 until cycles).flatMap(i => rec.concat(rec.u8(0), rec.u8(i))).toArray
    val bytes = MdfBuilder.build(
      channels = Seq(ChSpec("v", DataType.UintLE, 0, 8)),
      cycles = cycles,
      records = records,
      dataBytes = 1,
      recIdSize = 1
    )
    val r = validateBytes(bytes)
    r.hasCode(Mdf4Validator.Code.Sorted) shouldBe true
  }

  // ---- REC_LEN (built) -----------------------------------------------------

  test("REC_LEN: a channel extending past the payload is an error") {
    val cycles = 2
    val records = (0 until cycles).flatMap(_ => rec.u32le(0)).toArray // 4 bytes/record
    val bytes = MdfBuilder.build(
      channels = Seq(ChSpec("wide", DataType.UintLE, byteOffset = 8, bitCount = 32)), // ends at 12 > 4
      cycles = cycles,
      records = records,
      dataBytes = 4
    )
    validateBytes(bytes).hasCode(Mdf4Validator.Code.RecLen) shouldBe true
  }
}
