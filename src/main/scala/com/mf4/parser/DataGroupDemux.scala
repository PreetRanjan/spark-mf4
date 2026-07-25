package com.mf4.parser

import com.mf4.io.ByteReader

import java.io.ByteArrayOutputStream

/**
 * Demultiplexes an **unsorted** data group's byte stream into per-channel-group
 * record buffers.
 *
 * In an unsorted data group several channel groups share one data block and
 * each record is prefixed by a record id (`dg_rec_id_size` bytes, 1/2/4/8,
 * little-endian). This walks the stream, routing each record's payload to the
 * buffer for its record id, so each group can then be decoded as if sorted.
 */
object DataGroupDemux {

  /**
   * @param data      the concatenated (already decompressed) data-group bytes.
   * @param recIdSize record-id prefix size in bytes (1/2/4/8).
   * @param layout    record id -> record length (payload + invalidation bytes).
   * @return record id -> concatenated record payloads (id prefixes stripped).
   */
  def demux(data: Array[Byte], recIdSize: Int, layout: Map[Long, Int]): Map[Long, Array[Byte]] = {
    val buffers = layout.keys.map(id => id -> new ByteArrayOutputStream()).toMap
    var pos = 0
    var continue = true
    while (continue && pos + recIdSize <= data.length) {
      val id = readId(data, pos, recIdSize)
      pos += recIdSize
      layout.get(id) match {
        case Some(recLen) if pos + recLen <= data.length =>
          buffers(id).write(data, pos, recLen)
          pos += recLen
        case _ =>
          // Unknown id or truncated record: stop rather than misinterpret bytes.
          continue = false
      }
    }
    buffers.map { case (id, buf) => id -> buf.toByteArray }
  }

  private def readId(data: Array[Byte], pos: Int, size: Int): Long = size match {
    case 1 => ByteReader.u8(data, pos).toLong
    case 2 => ByteReader.u16le(data, pos).toLong
    case 4 => ByteReader.u32le(data, pos)
    case 8 => ByteReader.i64le(data, pos)
    case other => throw new IllegalArgumentException(s"Invalid record id size $other")
  }
}
