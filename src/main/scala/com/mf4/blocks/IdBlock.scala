package com.mf4.blocks

import com.mf4.io.{BinarySource, ByteReader}

/**
 * The 64-byte identification block at the very start of an MDF file. It is the
 * only block without a common header.
 *
 * {{{
 *   id_file    : 8 bytes  "MDF     "
 *   id_vers    : 8 bytes  version string, e.g. "4.10    "
 *   id_prog    : 8 bytes  program identifier that created the file
 *   reserved   : 4 bytes
 *   id_ver     : uint16   version number (e.g. 410)
 *   ...        : remaining reserved / unfinalized-flags bytes
 * }}}
 */
final case class IdBlock(
    fileId: String,
    versionString: String,
    program: String,
    versionNumber: Int,
    byteOrder: Int,
    unfinalizedFlags: Int,
    customUnfinalizedFlags: Int
) {
  def isMdf: Boolean = fileId.startsWith(Mdf4Constants.IdFileMagic)
  def isVersion4: Boolean = versionNumber >= 400
  def isVersion3: Boolean = versionNumber >= 200 && versionNumber < 400

  /** MDF3 global byte order: 0 = little-endian (Intel), non-zero = big-endian. */
  def isBigEndian: Boolean = byteOrder != 0

  /** A finalized file has both unfinalized-flag words zero. */
  def isUnfinalized: Boolean = unfinalizedFlags != 0 || customUnfinalizedFlags != 0
}

object IdBlock {
  def read(src: BinarySource): IdBlock = {
    val b = src.read(0, Mdf4Constants.IdBlockSize)
    val fileId = ByteReader.fixedString(b, 0, 8)
    val versionString = ByteReader.fixedString(b, 8, 8)
    val program = ByteReader.fixedString(b, 16, 8)
    // bytes 24..27 reserved, id_ver at 28; unfinalized flags at 60/62.
    val byteOrder = ByteReader.u16le(b, 24) // MDF3 global byte order (0 = LE)
    val versionNumber = ByteReader.u16le(b, 28)
    val unfin = ByteReader.u16le(b, 60)
    val customUnfin = ByteReader.u16le(b, 62)
    IdBlock(fileId, versionString, program, versionNumber, byteOrder, unfin, customUnfin)
  }
}
