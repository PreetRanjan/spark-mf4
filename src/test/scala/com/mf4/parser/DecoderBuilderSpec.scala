package com.mf4.parser

import com.mf4.blocks.Mdf4Constants.DataType
import com.mf4.io.BinarySource
import com.mf4.testutil.MdfBuilder
import com.mf4.testutil.MdfBuilder.{ChSpec, rec}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

/**
 * Decoder tests over hand-built MDF files that exercise features asammdf does
 * not readily emit: big-endian channels and invalidation bits.
 */
class DecoderBuilderSpec extends AnyFunSuite with Matchers {

  test("big-endian integer and float channels decode correctly") {
    val cycles = 3
    // Record: master f64 (8) + i16 BE (2) + f32 BE (4) = 14 payload bytes.
    val recordBytes = (0 until cycles).flatMap { i =>
      rec.concat(
        rec.f64le(i * 0.25),
        rec.i16be(-100 + i),
        rec.f32be(1.5f * i)
      )
    }.toArray

    val bytes = MdfBuilder.build(
      channels = Seq(
        ChSpec("t", DataType.FloatLE, byteOffset = 0, bitCount = 64, isMaster = true),
        ChSpec("beI16", DataType.IntBE, byteOffset = 8, bitCount = 16),
        ChSpec("beF32", DataType.FloatBE, byteOffset = 10, bitCount = 32)
      ),
      cycles = cycles,
      records = recordBytes,
      dataBytes = 14
    )

    val src = BinarySource.fromBytes(bytes)
    val g = Mdf4Parser.parse(src).group(0)
    val gd = GroupData.read(src, g)

    val beI16 = g.dataChannels.find(_.name == "beI16").get
    val beF32 = g.dataChannels.find(_.name == "beF32").get

    gd.doubleColumn(beI16).map(_.get) shouldBe Seq(-100.0, -99.0, -98.0)
    gd.doubleColumn(beF32).map(_.get) shouldBe Seq(0.0, 1.5, 3.0)
  }

  test("invalidation bit yields None for the flagged cycle") {
    val cycles = 4
    // Payload: master f64 (8) + u8 value (1) = 9 bytes; + 1 invalidation byte.
    val recordBytes = (0 until cycles).flatMap { i =>
      val invalByte: Byte = if (i == 2) 0x01 else 0x00 // bit 0 set on cycle 2
      rec.concat(rec.f64le(i * 0.1), rec.u8(i), Array(invalByte))
    }.toArray

    val bytes = MdfBuilder.build(
      channels = Seq(
        ChSpec("t", DataType.FloatLE, byteOffset = 0, bitCount = 64, isMaster = true),
        ChSpec("v", DataType.UintLE, byteOffset = 8, bitCount = 8, hasInval = true, invalBitPos = 0)
      ),
      cycles = cycles,
      records = recordBytes,
      dataBytes = 9,
      invalBytes = 1
    )

    val src = BinarySource.fromBytes(bytes)
    val g = Mdf4Parser.parse(src).group(0)
    val gd = GroupData.read(src, g)
    val v = g.dataChannels.find(_.name == "v").get

    gd.doubleColumn(v) shouldBe Seq(Some(0.0), Some(1.0), None, Some(3.0))
  }

  test("linear conversion from a built CCBLOCK is applied") {
    val cycles = 3
    val recordBytes = (0 until cycles).flatMap(i => rec.u8(i)).toArray
    val bytes = MdfBuilder.build(
      channels = Seq(
        ChSpec("scaled", DataType.UintLE, byteOffset = 0, bitCount = 8, linear = Some((10.0, 0.5)))
      ),
      cycles = cycles,
      records = recordBytes,
      dataBytes = 1
    )
    val src = BinarySource.fromBytes(bytes)
    val g = Mdf4Parser.parse(src).group(0)
    val gd = GroupData.read(src, g)
    gd.doubleColumn(g.dataChannels.head).map(_.get) shouldBe Seq(10.0, 10.5, 11.0)
  }
}
