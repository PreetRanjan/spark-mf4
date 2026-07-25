package com.mf4.spark

import com.mf4.bus.{CanBus, Dbc}
import com.mf4.parser.{DataBlockReader, MdfParser}
import org.apache.spark.sql.SparkSession
import org.apache.spark.sql.connector.catalog.{SupportsRead, Table, TableCapability, TableProvider}
import org.apache.spark.sql.connector.expressions.Transform
import org.apache.spark.sql.connector.read._
import org.apache.spark.sql.sources.DataSourceRegister
import org.apache.spark.sql.types.StructType
import org.apache.spark.sql.util.CaseInsensitiveStringMap

import scala.collection.JavaConverters._
import scala.collection.mutable

/**
 * DataSourceV2 entry point for MDF4 files, registered as `mf4`.
 *
 * Unlike a plain file source (one task per file), this plans partitions by
 * **cycle range**: large sorted groups are split so one file can be read by
 * several tasks, and each task decompresses only the blocks covering its range.
 * Unsorted groups are read whole in a single partition.
 */
class Mf4DataSource extends TableProvider with DataSourceRegister {

  override def shortName(): String = "mf4"

  override def inferSchema(options: CaseInsensitiveStringMap): StructType = {
    val map = toMap(options)
    val opts = Mf4Options.from(map)
    if (opts.canDecode) Mf4SchemaInference.canSignalSchema
    else opts.mode match {
      case Mf4Mode.Long => Mf4SchemaInference.longSchema
      case Mf4Mode.Wide =>
        val conf = SparkSession.active.sessionState.newHadoopConf()
        val files = Mf4Files.listFiles(conf, Mf4Files.paths(map))
        val first = files.headOption.getOrElse(
          throw new IllegalArgumentException("No MF4 files found at the given path(s)"))
        Mf4Files.withSource(conf, first) { src =>
          Mf4SchemaInference.wideSchema(Mf4Files.selectGroup(MdfParser.parse(src), opts), opts)
        }
    }
  }

  override def getTable(
      schema: StructType,
      partitioning: Array[Transform],
      properties: java.util.Map[String, String]
  ): Table = new Mf4Table(schema)

  private def toMap(options: CaseInsensitiveStringMap): Map[String, String] =
    options.asScala.toMap
}

/** A read-only table over MDF4 files with the given (inferred or pruned) schema. */
class Mf4Table(tableSchema: StructType) extends Table with SupportsRead {
  override def name(): String = "mf4"
  override def schema(): StructType = tableSchema
  override def capabilities(): java.util.Set[TableCapability] =
    java.util.EnumSet.of(TableCapability.BATCH_READ)
  override def newScanBuilder(options: CaseInsensitiveStringMap): ScanBuilder =
    new Mf4ScanBuilder(tableSchema, options.asScala.toMap)
}

/** Supports column pruning; produces an [[Mf4Scan]]. */
class Mf4ScanBuilder(fullSchema: StructType, options: Map[String, String])
    extends ScanBuilder with SupportsPushDownRequiredColumns {

  private var required: StructType = fullSchema
  override def pruneColumns(requiredSchema: StructType): Unit = required = requiredSchema
  override def build(): Scan = new Mf4Scan(required, options)
}

/** A batch scan that plans cycle-range partitions across the input files. */
class Mf4Scan(requiredSchema: StructType, options: Map[String, String]) extends Scan with Batch {

  private val opts = Mf4Options.from(options)

  override def readSchema(): StructType = requiredSchema

  override def toBatch: Batch = this

  override def planInputPartitions(): Array[InputPartition] = {
    val conf = SparkSession.active.sessionState.newHadoopConf()
    val files = Mf4Files.listFiles(conf, Mf4Files.paths(options))
    val parts = mutable.ArrayBuffer.empty[InputPartition]

    files.foreach { file =>
      Mf4Files.withSource(conf, file) { src =>
        val mdf = MdfParser.parse(src)
        val groups =
          if (opts.canDecode) mdf.groups.filter(g => !g.isVlsd && CanBus.detect(g).isDefined)
          else opts.mode match {
            case Mf4Mode.Wide => Seq(Mf4Files.selectGroup(mdf, opts))
            case Mf4Mode.Long => mdf.groups.filter(!_.isVlsd)
          }
        groups.foreach { g =>
          if (g.sorted && g.recordLength > 0) {
            val blocks = DataBlockReader.groupBlocks(src, g)
            val available = DataBlockReader.totalLength(blocks) / g.recordLength
            val cycles = math.min(g.cycleCount, available)
            var start = 0L
            while (start < cycles) {
              val n = math.min(opts.maxRecordsPerPartition.toLong, cycles - start).toInt
              parts += Mf4InputPartition(file, g.index, start, n)
              start += n
            }
          } else {
            // Unsorted or degenerate group: a single whole-group partition.
            parts += Mf4InputPartition(file, g.index, 0L, g.cycleCount.toInt)
          }
        }
      }
    }
    parts.toArray
  }

  override def createReaderFactory(): PartitionReaderFactory = {
    val conf = SparkSession.active.sessionState.newHadoopConf()
    // Parse the DBC once on the driver; it is serializable and shipped to tasks.
    val dbc = opts.dbc.map(path => Mf4Files.withSource(conf, path)(Dbc.read))
    new Mf4PartitionReaderFactory(requiredSchema, options, new SerHadoopConf(conf), dbc)
  }
}
