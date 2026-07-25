package com.mf4.spark

import com.mf4.testutil.Fixtures
import org.apache.spark.sql.{DataFrame, Row, SparkSession}
import org.scalatest.BeforeAndAfterAll
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

/**
 * End-to-end tests of the `mf4` Spark data source over the generated fixtures:
 * schema inference, wide and long output modes, and reader options.
 */
class SparkMf4Spec extends AnyFunSuite with Matchers with BeforeAndAfterAll {

  private var spark: SparkSession = _

  override def beforeAll(): Unit = {
    spark = SparkSession.builder()
      .appName("mf4-test")
      .master("local[2]")
      .config("spark.ui.enabled", "false")
      .config("spark.sql.shuffle.partitions", "2")
      .getOrCreate()
    spark.sparkContext.setLogLevel("WARN")
  }

  override def afterAll(): Unit = if (spark != null) spark.stop()

  private def read(name: String): DataFrame =
    spark.read.format("mf4").load(Fixtures.path(name))

  test("format short name 'mf4' is registered and infers a wide schema") {
    val df = read("sorted_dt_numeric.mf4")
    df.schema.fieldNames.head shouldBe "timestamp"
    df.schema.fieldNames should contain allOf ("U8", "I16", "U32", "F32", "F64", "Scaled")
    df.count() shouldBe 10L
  }

  test("wide mode decodes physical values matching the expected oracle") {
    val exp = Fixtures.expected("sorted_dt_numeric.mf4")
    val expScaled = exp.channel(0, "Scaled").values.get

    val rows = read("sorted_dt_numeric.mf4")
      .select("timestamp", "Scaled")
      .collect()
      .sortBy(_.getDouble(0))

    rows.map(_.getDouble(1)).toSeq shouldBe expScaled
  }

  test("channelGroup option selects a specific group in wide mode") {
    val g0 = spark.read.format("mf4").option("channelGroup", "0").load(Fixtures.path("multi_group.mf4"))
    val g1 = spark.read.format("mf4").option("channelGroup", "1").load(Fixtures.path("multi_group.mf4"))

    g0.schema.fieldNames should contain allOf ("A", "B")
    g0.count() shouldBe 5L
    g1.schema.fieldNames should contain allOf ("C", "D")
    g1.count() shouldBe 3L
  }

  test("long mode produces a tidy frame spanning all groups") {
    val df = spark.read.format("mf4").option("mode", "long").load(Fixtures.path("multi_group.mf4"))
    df.schema.fieldNames.toSeq shouldBe Seq("timestamp", "group", "channel", "value", "value_text", "unit")

    // group0: 5 cycles * 2 channels + group1: 3 cycles * 2 channels = 16 rows.
    df.count() shouldBe 16L

    val channels = df.select("channel").distinct().collect().map(_.getString(0)).toSet
    channels shouldBe Set("A", "B", "C", "D")

    val g1Count = df.filter("group = 1").count()
    g1Count shouldBe 6L
  }

  test("long mode value column matches the expected oracle for a channel") {
    val exp = Fixtures.expected("multi_group.mf4")
    val expB = exp.channel(0, "B").values.get

    val df = spark.read.format("mf4").option("mode", "long").load(Fixtures.path("multi_group.mf4"))
    val gotB = df.filter("channel = 'B'")
      .collect()
      .sortBy(_.getDouble(0)) // by timestamp
      .map(_.getAs[Double]("value"))
      .toSeq

    gotB shouldBe expB
  }

  test("enum channel is exposed as a StringType column with decoded values") {
    import org.apache.spark.sql.types.StringType
    val df = read("enum_conversion.mf4")
    df.schema("Gear").dataType shouldBe StringType

    val exp = Fixtures.expected("enum_conversion.mf4").channel(0, "Gear").texts.get
    val got = df.select("timestamp", "Gear")
      .collect()
      .sortBy(_.getDouble(0))
      .map(r => Option(r.getString(1)).getOrElse(""))
      .toSeq
    got shouldBe exp
  }

  test("VLSD string channel is a StringType column") {
    import org.apache.spark.sql.types.StringType
    val df = read("string_channel.mf4")
    df.schema("Label").dataType shouldBe StringType
    df.count() shouldBe 4L
  }

  test("legacy MDF v3 file is read through the same data source") {
    val df = read("v3_numeric.mdf")
    df.schema.fieldNames.head shouldBe "timestamp"
    df.schema.fieldNames should contain allOf ("U8", "I16", "F32", "F64", "Scaled")

    val exp = Fixtures.expected("v3_numeric.mdf").channel(0, "Scaled").values.get
    val got = df.select("timestamp", "Scaled").collect().sortBy(_.getDouble(0)).map(_.getDouble(1)).toSeq
    got shouldBe exp
    df.count() shouldBe 8L
  }

  test("v3 channelGroup option selects a group") {
    val g1 = spark.read.format("mf4").option("channelGroup", "1").load(Fixtures.path("v3_multigroup.mdf"))
    g1.schema.fieldNames should contain ("C")
    g1.count() shouldBe 3L
  }

  test("column pruning: selecting a subset yields only those columns") {
    val df = read("sorted_dt_numeric.mf4").select("F64")
    df.schema.fieldNames.toSeq shouldBe Seq("F64")
    df.count() shouldBe 10L
  }
}
