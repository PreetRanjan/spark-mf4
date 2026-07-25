package com.mf4.spark

import com.mf4.bus.{CanBus, CanDecoder, CanGroup, Dbc}
import com.mf4.model.{MdfValue, Mdf4Group}
import com.mf4.parser.GroupData
import org.apache.spark.sql.catalyst.InternalRow
import org.apache.spark.sql.catalyst.expressions.GenericInternalRow
import org.apache.spark.unsafe.types.UTF8String

/**
 * Turns a (possibly sliced) [[GroupData]] into Spark rows for the required
 * columns, in either wide or long mode. Shared by every partition reader so
 * schema inference and row production stay in lock-step.
 */
object Mf4RowBuilder {

  /** Wide mode: one column per channel of `group`, projected to `requiredNames`. */
  def wide(gd: GroupData, group: Mdf4Group, opts: Mf4Options, requiredNames: Array[String]): Iterator[InternalRow] = {
    val byName = Mf4SchemaInference.wideColumns(group, opts).map(c => c.name -> c.channel).toMap
    val channels = requiredNames.map { n =>
      byName.getOrElse(n, throw new IllegalStateException(s"Unknown column '$n' for group ${group.index}"))
    }
    val respectInvalid = !opts.includeInvalid

    (0 until gd.cycleCount).iterator.map { cycle =>
      val values = new Array[Any](channels.length)
      var j = 0
      while (j < channels.length) {
        values(j) = cell(gd.value(cycle, channels(j), respectInvalid))
        j += 1
      }
      new GenericInternalRow(values): InternalRow
    }
  }

  private val LongOrder = Array("timestamp", "group", "channel", "value", "value_text", "unit")

  /** Long/tidy mode: rows for one group, projected to `requiredNames`. */
  def long(gd: GroupData, group: Mdf4Group, opts: Mf4Options, requiredNames: Array[String]): Iterator[InternalRow] = {
    val requiredIdx = requiredNames.map(n => LongOrder.indexOf(n))
    val respectInvalid = !opts.includeInvalid
    val master = group.master
    val dataChannels = group.dataChannels.filter(c => c.isSupportedNumeric || c.isString).toArray
    val groupBox: Any = Int.box(group.index)

    (0 until gd.cycleCount).iterator.flatMap { cycle =>
      val ts: Any = master.flatMap(m => gd.value(cycle, m, respectInvalid)).map(v => Double.box(v.asDouble)).orNull
      dataChannels.iterator.map { ch =>
        val decoded = gd.value(cycle, ch, respectInvalid)
        val full = new Array[Any](6)
        full(0) = ts
        full(1) = groupBox
        full(2) = UTF8String.fromString(ch.name)
        full(3) = decoded.collect { case MdfValue.Num(d) => Double.box(d) }.orNull
        full(4) = decoded.collect { case MdfValue.Text(s) => UTF8String.fromString(s) }.orNull
        full(5) = ch.unit.map(UTF8String.fromString).orNull
        val projected = new Array[Any](requiredIdx.length)
        var j = 0
        while (j < requiredIdx.length) { projected(j) = full(requiredIdx(j)); j += 1 }
        new GenericInternalRow(projected): InternalRow
      }
    }
  }

  private val CanOrder = Array("timestamp", "can_id", "message", "signal", "value", "value_text", "unit")

  /**
   * CAN/LIN decode mode: expand each frame in `group` into one row per decoded
   * DBC signal, projected to `requiredNames`.
   */
  def canSignals(
      gd: GroupData,
      group: Mdf4Group,
      canGroup: CanGroup,
      dbc: Dbc,
      opts: Mf4Options,
      requiredNames: Array[String]
  ): Iterator[InternalRow] = {
    val requiredIdx = requiredNames.map(n => CanOrder.indexOf(n))
    val respectInvalid = !opts.includeInvalid
    val master = group.master

    (0 until gd.cycleCount).iterator.flatMap { cycle =>
      CanBus.frameAt(gd, canGroup, cycle) match {
        case None => Iterator.empty
        case Some(frame) =>
          val ts: Any = master.flatMap(m => gd.value(cycle, m, respectInvalid)).map(v => Double.box(v.asDouble)).orNull
          val idBox: Any = Long.box(frame.canId)
          CanDecoder.decode(dbc, frame.canId, frame.data).iterator.map { sig =>
            val full = new Array[Any](7)
            full(0) = ts
            full(1) = idBox
            full(2) = UTF8String.fromString(sig.message)
            full(3) = UTF8String.fromString(sig.name)
            full(4) = sig.value match { case MdfValue.Num(d) => Double.box(d); case _ => null }
            full(5) = sig.value match { case MdfValue.Text(s) => UTF8String.fromString(s); case _ => null }
            full(6) = if (sig.unit.nonEmpty) UTF8String.fromString(sig.unit) else null
            val projected = new Array[Any](requiredIdx.length)
            var j = 0
            while (j < requiredIdx.length) { projected(j) = full(requiredIdx(j)); j += 1 }
            new GenericInternalRow(projected): InternalRow
          }
      }
    }
  }

  /** Convert a decoded value into a Spark cell matching its column type. */
  private def cell(v: Option[MdfValue]): Any = v match {
    case Some(MdfValue.Num(d))  => Double.box(d)
    case Some(MdfValue.Text(s)) => UTF8String.fromString(s)
    case Some(MdfValue.Bin(b))  => b
    case None                   => null
  }
}
