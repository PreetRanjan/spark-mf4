package com.mf4.blocks

/**
 * Constants from the ASAM MDF 4.x specification: block identifiers, channel
 * data types, channel types, conversion types and relevant flags.
 *
 * Only the subset needed by the MVP (sorted, numeric channels) is given
 * meaningful handling elsewhere; the rest are defined for validation and
 * future extension.
 */
object Mdf4Constants {

  // ---- Block identifiers (4 ASCII bytes, e.g. "##HD") ----------------------
  val ID_HD = "##HD"
  val ID_FH = "##FH"
  val ID_DG = "##DG"
  val ID_CG = "##CG"
  val ID_CN = "##CN"
  val ID_CC = "##CC"
  val ID_DT = "##DT"
  val ID_SD = "##SD" // signal data (VLSD values)
  val ID_DZ = "##DZ"
  val ID_DL = "##DL"
  val ID_HL = "##HL"
  val ID_TX = "##TX"
  val ID_MD = "##MD"
  val ID_SI = "##SI"

  /** Common block header size: id(4) + reserved(4) + length(8) + link_count(8). */
  val BlockHeaderSize = 24

  /** ID (identification) block size in bytes; it has no common header. */
  val IdBlockSize = 64

  val IdFileMagic = "MDF"

  // ---- cn_data_type (CNBLOCK) ---------------------------------------------
  object DataType {
    val UintLE = 0
    val UintBE = 1
    val IntLE  = 2 // two's complement, little-endian
    val IntBE  = 3
    val FloatLE = 4 // IEEE 754, little-endian
    val FloatBE = 5
    val StringSbc  = 6
    val StringUtf8 = 7
    val StringUtf16LE = 8
    val StringUtf16BE = 9
    val ByteArray = 10
    val MimeSample = 11
    val MimeStream = 12
    val CanopenDate = 13
    val CanopenTime = 14

    /** Numeric fixed-length types supported by the MVP decoder. */
    def isSupportedNumeric(t: Int): Boolean =
      t == UintLE || t == UintBE || t == IntLE || t == IntBE || t == FloatLE || t == FloatBE

    def isBigEndian(t: Int): Boolean = t == UintBE || t == IntBE || t == FloatBE
    def isSigned(t: Int): Boolean    = t == IntLE || t == IntBE
    def isFloat(t: Int): Boolean     = t == FloatLE || t == FloatBE
  }

  // ---- cn_type (CNBLOCK) ---------------------------------------------------
  object ChannelType {
    val FixedLength = 0 // ordinary fixed-length data channel
    val VariableLength = 1 // VLSD
    val Master = 2 // master channel (usually time)
    val VirtualMaster = 3
    val Sync = 4
    val MaxLengthData = 5
    val VirtualData = 6

    def isMaster(t: Int): Boolean = t == Master || t == VirtualMaster
  }

  // ---- cc_type (CCBLOCK) ---------------------------------------------------
  object ConversionType {
    val Identity   = 0 // 1:1, no conversion
    val Linear     = 1 // phys = a + b * raw
    val Rational   = 2
    val Algebraic  = 3
    val ValueToValueInterp    = 4 // tabular, with interpolation
    val ValueToValueNoInterp  = 5 // tabular, no interpolation
    val ValueRangeToValue     = 6
    val ValueToText           = 7
    val ValueRangeToText      = 8
    val TextToValue           = 9
    val TextToText            = 10

    /** Conversion types the MVP applies numerically; others fall back to raw. */
    def isSupported(t: Int): Boolean =
      t == Identity || t == Linear || t == ValueToValueInterp || t == ValueToValueNoInterp
  }

  // ---- cg_flags (CGBLOCK) --------------------------------------------------
  object CgFlags {
    val Vlsd     = 0x0001 // channel group is a VLSD group
    val BusEvent = 0x0002
    val PlainBusEvent = 0x0004
  }

  // ---- dz_zip_type (DZBLOCK) ----------------------------------------------
  object ZipType {
    val Deflate           = 0
    val TransposeDeflate  = 1
  }
}
