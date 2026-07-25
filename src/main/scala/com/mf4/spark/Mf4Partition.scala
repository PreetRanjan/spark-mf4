package com.mf4.spark

import com.mf4.bus.{CanBus, Dbc}
import com.mf4.parser.{DataBlockReader, GroupData, MdfParser}
import org.apache.spark.sql.catalyst.InternalRow
import org.apache.spark.sql.connector.read.{InputPartition, PartitionReader, PartitionReaderFactory}
import org.apache.spark.sql.types.StructType

/**
 * One unit of work: a contiguous cycle range `[startCycle, startCycle+numCycles)`
 * of a single channel group in a single file. Sorted groups are split into
 * several of these; unsorted groups produce exactly one (covering all cycles).
 */
case class Mf4InputPartition(
    path: String,
    groupIndex: Int,
    startCycle: Long,
    numCycles: Int
) extends InputPartition

/**
 * Creates readers on executors. Carries only serializable state (schema,
 * options, Hadoop config); the file is opened lazily per partition.
 */
class Mf4PartitionReaderFactory(
    requiredSchema: StructType,
    options: Map[String, String],
    serConf: SerHadoopConf,
    dbc: Option[Dbc]
) extends PartitionReaderFactory {

  override def createReader(partition: InputPartition): PartitionReader[InternalRow] =
    partition match {
      case p: Mf4InputPartition => new Mf4PartitionReader(p, requiredSchema, options, serConf, dbc)
      case other => throw new IllegalArgumentException(s"Unexpected partition type: $other")
    }
}

/**
 * Reads one partition: opens the file, parses metadata, materialises only its
 * cycle range (decompressing only the covering blocks for sorted groups), and
 * emits the required columns in wide or long mode.
 */
class Mf4PartitionReader(
    partition: Mf4InputPartition,
    requiredSchema: StructType,
    options: Map[String, String],
    serConf: SerHadoopConf,
    dbc: Option[Dbc]
) extends PartitionReader[InternalRow] {

  private val opts = Mf4Options.from(options)
  private val source = {
    val p = new org.apache.hadoop.fs.Path(partition.path)
    HadoopBinarySource.open(p.getFileSystem(serConf.value), p)
  }

  private val rows: Iterator[InternalRow] = {
    val mdf = MdfParser.parse(source)
    val group = mdf.group(partition.groupIndex)
    val requiredNames = requiredSchema.fieldNames

    val gd =
      if (group.sorted) {
        val recordLen = group.recordLength
        val blocks = DataBlockReader.groupBlocks(source, group)
        val from = partition.startCycle * recordLen
        val until = (partition.startCycle + partition.numCycles) * recordLen
        val records = DataBlockReader.readRange(source, blocks, from, until)
        GroupData.fromBytes(source, group, records, baseCycle = partition.startCycle.toInt)
      } else {
        // Unsorted groups are read whole in a single partition.
        GroupData.read(source, group)
      }

    if (opts.canDecode) {
      val cg = CanBus.detect(group).getOrElse(
        throw new IllegalStateException(s"Group ${group.index} is not a CAN frame group"))
      Mf4RowBuilder.canSignals(gd, group, cg, dbc.get, opts, requiredNames)
    } else opts.mode match {
      case Mf4Mode.Wide => Mf4RowBuilder.wide(gd, group, opts, requiredNames)
      case Mf4Mode.Long => Mf4RowBuilder.long(gd, group, opts, requiredNames)
    }
  }

  override def next(): Boolean = rows.hasNext
  override def get(): InternalRow = rows.next()
  override def close(): Unit = source.close()
}
