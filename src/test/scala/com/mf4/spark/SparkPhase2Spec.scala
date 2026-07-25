package com.mf4.spark

import com.mf4.testutil.Fixtures
import org.apache.spark.sql.functions._
import org.apache.spark.sql.{DataFrame, SparkSession}
import org.scalatest.BeforeAndAfterAll
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

/**
 * Phase 2: intra-file, cycle-range partitioning of a single large MF4 file.
 * A big sorted group is split into several Spark partitions, each decoding only
 * its own range (decompressing only the covering blocks).
 */
class SparkPhase2Spec extends AnyFunSuite with Matchers with BeforeAndAfterAll {

  private var spark: SparkSession = _
  private val Cycles = 300000L

  override def beforeAll(): Unit = {
    spark = SparkSession.builder()
      .appName("mf4-phase2").master("local[2]")
      .config("spark.ui.enabled", "false")
      .config("spark.sql.shuffle.partitions", "2")
      .getOrCreate()
    spark.sparkContext.setLogLevel("WARN")
  }

  override def afterAll(): Unit = if (spark != null) spark.stop()

  private def large(maxPerPart: Int): DataFrame =
    spark.read.format("mf4")
      .option("maxRecordsPerPartition", maxPerPart.toString)
      .load(Fixtures.path("large_dz.mf4"))

  test("a large file splits into multiple cycle-range partitions") {
    val df = large(50000)
    df.rdd.getNumPartitions should be > 1
    df.count() shouldBe Cycles
  }

  test("partitioned read decodes correct values (V[i]=i, C[i]=i mod 65536)") {
    val df = large(50000)
    val row = df.filter(col("V") === 200000.0).select("C", "timestamp").head()
    row.getDouble(0) shouldBe (200000 % 65536).toDouble
    row.getDouble(1) shouldBe (200000 * 0.001 +- 1e-6)

    df.agg(max("V"), min("V")).head() match {
      case r => r.getDouble(0) shouldBe 299999.0; r.getDouble(1) shouldBe 0.0
    }
  }

  test("no over-splitting when the partition size exceeds the cycle count") {
    large(10000000).rdd.getNumPartitions shouldBe 1
  }

  test("column pruning works through the partitioned scan") {
    val df = large(50000).select("V")
    df.schema.fieldNames.toSeq shouldBe Seq("V")
    df.count() shouldBe Cycles
  }
}
