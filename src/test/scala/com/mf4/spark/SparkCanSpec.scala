package com.mf4.spark

import com.mf4.blocks.Mdf4Constants.DataType
import com.mf4.testutil.{Fixtures, MdfBuilder}
import com.mf4.testutil.MdfBuilder.{ChSpec, rec}
import org.apache.spark.sql.functions._
import org.apache.spark.sql.{Row, SparkSession}
import org.json4s._
import org.json4s.jackson.JsonMethods
import org.scalatest.BeforeAndAfterAll
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.nio.file.Files
import scala.io.Source

/**
 * End-to-end CAN decoding through the Spark source: a synthetic CANedge-style
 * MF4 (an `ID` numeric channel + a `DataBytes` byte-array channel, reusing the
 * Phase 1 binary-channel support) is decoded with `option("dbc")` and checked
 * against the canmatrix oracle.
 */
class SparkCanSpec extends AnyFunSuite with Matchers with BeforeAndAfterAll {

  private implicit val fmt: Formats = DefaultFormats
  private var spark: SparkSession = _
  private var mf4Path: String = _
  private var frames: Seq[(Long, Array[Byte], JValue)] = _

  override def beforeAll(): Unit = {
    spark = SparkSession.builder().appName("mf4-can").master("local[2]")
      .config("spark.ui.enabled", "false").getOrCreate()
    spark.sparkContext.setLogLevel("WARN")

    // Load the oracle frames and build a matching CAN MF4 fixture.
    val oracle = {
      val s = Source.fromFile(Fixtures.file("can_oracle.json"), "UTF-8")
      try JsonMethods.parse(s.mkString) finally s.close()
    }
    frames = (oracle \ "frames").children.map { f =>
      val id = (f \ "id").extract[Long]
      val data = (f \ "data").extract[Seq[Int]].map(_.toByte).toArray
      (id, data, f)
    }

    // Record layout: master f64 (8) + CAN id u32 (8..11) + DataBytes[8] (12..19).
    val records = frames.zipWithIndex.flatMap { case ((id, data, _), i) =>
      rec.concat(rec.f64le(i * 0.01), rec.u32le(id), data)
    }.toArray

    val bytes = MdfBuilder.build(
      channels = Seq(
        ChSpec("t", DataType.FloatLE, byteOffset = 0, bitCount = 64, isMaster = true),
        ChSpec("CAN_DataFrame.ID", DataType.UintLE, byteOffset = 8, bitCount = 32),
        ChSpec("CAN_DataFrame.DataBytes", DataType.ByteArray, byteOffset = 12, bitCount = 64)
      ),
      cycles = frames.length,
      records = records,
      dataBytes = 20
    )
    val tmp = Files.createTempFile("can_log", ".mf4")
    Files.write(tmp, bytes)
    mf4Path = tmp.toAbsolutePath.toString
  }

  override def afterAll(): Unit = if (spark != null) spark.stop()

  private def canDf() =
    spark.read.format("mf4").option("dbc", Fixtures.path("test.dbc")).load(mf4Path)

  test("dbc option yields the CAN signal schema") {
    canDf().schema.fieldNames.toSeq shouldBe
      Seq("timestamp", "can_id", "message", "signal", "value", "value_text", "unit")
  }

  test("decoded signal rows match the canmatrix oracle") {
    val df = canDf().cache()
    val totalSignals = frames.map { case (_, _, f) => (f \ "signals").children.size }.sum
    df.count() shouldBe totalSignals.toLong

    val rows = df.collect()
    frames.zipWithIndex.foreach { case ((id, _, f), i) =>
      val ts = i * 0.01
      (f \ "signals").children.foreach { es =>
        val name = (es \ "name").extract[String]
        val row: Row = rows.find(r =>
          math.abs(r.getDouble(0) - ts) < 1e-9 && r.getString(3) == name
        ).getOrElse(fail(s"no row for frame $i ($name)"))

        row.getLong(1) shouldBe id
        row.getString(2) shouldBe (es \ "message").extract[String]
        (es \ "text") match {
          case JString(t) =>
            row.getString(5) shouldBe t
            row.isNullAt(4) shouldBe true
          case _ =>
            row.getDouble(4) shouldBe ((es \ "value").extract[Double] +- 1e-9)
        }
      }
    }
  }

  test("frames whose id is absent from the DBC produce no rows") {
    // message id 999 is not in the DBC.
    val records = rec.concat(rec.f64le(0.0), rec.u32le(999L), Array.fill[Byte](8)(0x11))
    val bytes = MdfBuilder.build(
      channels = Seq(
        ChSpec("t", DataType.FloatLE, 0, 64, isMaster = true),
        ChSpec("CAN_DataFrame.ID", DataType.UintLE, 8, 32),
        ChSpec("CAN_DataFrame.DataBytes", DataType.ByteArray, 12, 64)
      ),
      cycles = 1, records = records, dataBytes = 20
    )
    val tmp = Files.createTempFile("can_unknown", ".mf4")
    Files.write(tmp, bytes)
    spark.read.format("mf4").option("dbc", Fixtures.path("test.dbc"))
      .load(tmp.toAbsolutePath.toString).count() shouldBe 0L
  }
}
