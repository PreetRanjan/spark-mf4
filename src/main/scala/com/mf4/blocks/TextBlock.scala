package com.mf4.blocks

import com.mf4.io.BinarySource

import java.nio.charset.StandardCharsets

/**
 * Reader for TXBLOCK (`##TX`) and MDBLOCK (`##MD`) text. Both store a
 * NUL-terminated UTF-8 string in their data section; MDBLOCK content is XML.
 *
 * Channel names come from TXBLOCK; units may come from either. For units we
 * take TX content verbatim and, for MD (XML) content, a best-effort extraction
 * of the inner text is left to callers — the MVP uses plain TX units.
 */
object TextBlock {

  /** Read the raw text of a TX/MD block, stripping the trailing NUL. */
  def read(src: BinarySource, address: Long): String = {
    val (_, _, data) = BlockHeader.readWithLinks(src, address)
    val end = {
      val i = data.indexOf(0.toByte)
      if (i >= 0) i else data.length
    }
    new String(data, 0, end, StandardCharsets.UTF_8).trim
  }

  /** Read text at an optional link, returning None when the link is nil. */
  def readOpt(src: BinarySource, address: Option[Long]): Option[String] =
    address.map(read(src, _))
}
