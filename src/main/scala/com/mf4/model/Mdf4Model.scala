package com.mf4.model

import com.mf4.blocks.{IdBlock, Mdf4Constants}

/**
 * An in-memory, Spark-agnostic model of an MDF4 file's structure, emulating the
 * HD -> DG -> CG -> CN hierarchy (mirroring the shape of asammdf's `groups`).
 *
 * Only structural metadata lives here; raw samples are read lazily from the
 * [[com.mf4.io.BinarySource]] by the decoder using each group's `dataAddress`.
 */

/** A single channel: how to locate and interpret its bytes within a record. */
final case class Mdf4Channel(
    name: String,
    unit: Option[String],
    channelType: Int,
    dataType: Int,
    bitOffset: Int,
    byteOffset: Int,
    bitCount: Int,
    isMaster: Boolean,
    hasInvalidationBit: Boolean,
    invalBitPos: Int,
    allValuesInvalid: Boolean,
    isVirtual: Boolean,
    isVlsd: Boolean,
    signalDataAddress: Option[Long],
    valueKind: ValueKind,
    conversion: Conversion
) {
  def isSupportedNumeric: Boolean = Mdf4Constants.DataType.isSupportedNumeric(dataType)

  def isString: Boolean = valueKind == ValueKind.StringKind
  def isBinary: Boolean = valueKind == ValueKind.Binary

  /** Number of whole bytes this channel spans within the record payload. */
  def byteWidth: Int = ((bitOffset + bitCount + 7) / 8)

  /** Exclusive end byte position of this channel within the record. */
  def endByte: Int = byteOffset + byteWidth
}

/** A channel group: the record layout and cycle count for jointly sampled channels. */
final case class Mdf4Group(
    index: Int,
    recordId: Long,
    cycleCount: Long,
    dataBytes: Int,
    invalBytes: Int,
    channels: Seq[Mdf4Channel],
    dataAddress: Option[Long],
    recordIdSize: Int,
    sorted: Boolean,
    isVlsd: Boolean,
    dataGroupId: Int,
    siblingLayout: Seq[(Long, Int)],
    // MDF3: data is a headerless raw region at `dataAddress` of this many bytes.
    // None for MDF4 (data is a DT/DZ/DL/HL block tree).
    rawDataLength: Option[Long] = None
) {
  /** Total record length in bytes (payload + invalidation bytes). */
  def recordLength: Int = dataBytes + invalBytes

  /** The master (time) channel, if present. */
  def master: Option[Mdf4Channel] = channels.find(_.isMaster)

  /** Non-master channels, in file order. */
  def dataChannels: Seq[Mdf4Channel] = channels.filterNot(_.isMaster)

  /** True when every channel is a type the decoder can handle (numeric/string/binary). */
  def isFullyDecodable: Boolean =
    !isVlsd && channels.forall(c => c.isSupportedNumeric || c.isString || c.isBinary)
}

/** The whole file: identification, measurement start time, and its groups. */
final case class Mdf4File(
    id: IdBlock,
    startTimeNs: Long,
    groups: Seq[Mdf4Group]
) {
  def group(i: Int): Mdf4Group = groups(i)
  def groupCount: Int = groups.length
}
