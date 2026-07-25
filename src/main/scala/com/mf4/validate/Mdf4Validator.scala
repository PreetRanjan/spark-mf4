package com.mf4.validate

import com.mf4.blocks._
import com.mf4.blocks.Mdf4Constants.DataType
import com.mf4.io.BinarySource
import com.mf4.parser.DataBlockReader

import scala.collection.mutable.ListBuffer

/**
 * Structural and semantic validator for MDF4 files. It walks the block
 * hierarchy defensively — never throwing on malformed input — and reports each
 * problem as a coded [[ValidationIssue]].
 *
 * Error-level codes mean the file cannot be trusted to parse; warning-level
 * codes mean it parses but uses features outside the MVP's decoding scope.
 *
 * Codes:
 *  - MAGIC            (E) not an MDF v4 file
 *  - BLOCK_ID         (E) a link points at bytes that are not the expected block
 *  - LENGTH           (E) block length is inconsistent or overruns the file
 *  - LINK_RANGE       (E) a link points outside the file / to a partial header
 *  - REC_LEN          (E) a channel extends beyond its record's payload
 *  - CYCLE_COUNT      (E) decoded data size != cycle_count * record_length
 *  - DZ_INTEGRITY     (E) a compressed block failed to inflate to its stated size
 *  - DTYPE_SUPPORTED  (W) a channel uses a data type the MVP does not decode
 *  - SORTED           (W) an unsorted data group (record ids) — MVP unsupported
 *  - VLSD             (W) a variable-length (VLSD) channel group — MVP unsupported
 */
object Mdf4Validator {

  object Code {
    val Magic = "MAGIC"
    val BlockId = "BLOCK_ID"
    val Length = "LENGTH"
    val LinkRange = "LINK_RANGE"
    val RecLen = "REC_LEN"
    val CycleCount = "CYCLE_COUNT"
    val DzIntegrity = "DZ_INTEGRITY"
    val DtypeSupported = "DTYPE_SUPPORTED"
    val Sorted = "SORTED"
    val Vlsd = "VLSD"
    val Unfinalized = "UNFINALIZED"
  }

  def validate(src: BinarySource): ValidationReport = {
    val issues = ListBuffer.empty[ValidationIssue]
    val v = new Validation(src, issues)
    v.run()
    ValidationReport(issues.toList)
  }

  private final class Validation(src: BinarySource, issues: ListBuffer[ValidationIssue]) {
    private val size = src.size

    private def error(code: String, msg: String, addr: Option[Long] = None): Unit =
      issues += ValidationIssue(code, Severity.Error, msg, addr)
    private def warn(code: String, msg: String, addr: Option[Long] = None): Unit =
      issues += ValidationIssue(code, Severity.Warning, msg, addr)

    def run(): Unit = {
      if (size < Mdf4Constants.IdBlockSize) {
        error(Code.Magic, s"File too small ($size bytes) to be an MDF4 file")
        return
      }
      val id = IdBlock.read(src)
      if (!id.isMdf) {
        error(Code.Magic, s"ID block magic '${id.fileId}' is not '${Mdf4Constants.IdFileMagic}'")
        return
      }
      if (id.versionNumber < 200) {
        error(Code.Magic, s"Unsupported MDF version number ${id.versionNumber}")
        return
      }
      if (id.isVersion3) {
        // MDF3 has a different block structure; the deep v4 walk does not apply.
        // A successful parse is validated by the parser/decoder tests instead.
        if (id.isBigEndian) warn(Code.DtypeSupported, "Big-endian MDF3 is not supported")
        return
      }
      if (id.isUnfinalized) {
        warn(Code.Unfinalized,
          s"File is unfinalized (flags=0x${id.unfinalizedFlags.toHexString}); " +
            "cycle counts / block lengths may be incomplete")
      }

      val hdAddr = Mdf4Constants.IdBlockSize.toLong
      if (!checkHeader(hdAddr, Mdf4Constants.ID_HD)) return
      val hd = HdBlock.read(src, hdAddr)
      walkDataGroups(hd)
    }

    private def walkDataGroups(hd: HdBlock): Unit = {
      var dgAddr = hd.dgFirst
      var guard = 0
      while (dgAddr.isDefined && guard < 100000) {
        guard += 1
        val addr = dgAddr.get
        if (!checkHeader(addr, Mdf4Constants.ID_DG)) return
        val dg = DgBlock.read(src, addr)
        if (!dg.isSorted) {
          warn(Code.Sorted, s"Data group has record id size ${dg.recordIdSize} (unsorted)", Some(addr))
        }
        walkChannelGroups(dg)
        dgAddr = dg.dgNext
      }
    }

    private def walkChannelGroups(dg: DgBlock): Unit = {
      var cgAddr = dg.cgFirst
      var guard = 0
      while (cgAddr.isDefined && guard < 100000) {
        guard += 1
        val addr = cgAddr.get
        if (!checkHeader(addr, Mdf4Constants.ID_CG)) return
        val cg = CgBlock.read(src, addr)
        if (cg.isVlsd) warn(Code.Vlsd, "Channel group is VLSD (variable length)", Some(addr))
        val channels = walkChannels(cg)
        checkRecordLayout(cg, channels)
        if (dg.isSorted && !cg.isVlsd) checkData(dg, cg)
        cgAddr = cg.cgNext
      }
    }

    private def walkChannels(cg: CgBlock): List[CnBlock] = {
      val out = ListBuffer.empty[CnBlock]
      var cnAddr = cg.cnFirst
      var guard = 0
      while (cnAddr.isDefined && guard < 1000000) {
        guard += 1
        val addr = cnAddr.get
        if (!checkHeader(addr, Mdf4Constants.ID_CN)) return out.toList
        val cn = CnBlock.read(src, addr)
        if (!isDecodableType(cn.dataType)) {
          warn(Code.DtypeSupported, s"Channel data type ${cn.dataType} is not decoded", Some(addr))
        }
        // Validate the conversion link, if present, points at a real CC block.
        cn.ccConversion.foreach(cc => checkHeader(cc, Mdf4Constants.ID_CC))
        out += cn
        cnAddr = cn.cnNext
      }
      out.toList
    }

    /** Numeric, string (6–9) and byte-array (10) types are decodable. */
    private def isDecodableType(dt: Int): Boolean =
      DataType.isSupportedNumeric(dt) || (dt >= DataType.StringSbc && dt <= DataType.ByteArray)

    private def checkRecordLayout(cg: CgBlock, channels: List[CnBlock]): Unit = {
      val payload = cg.dataBytes
      channels.foreach { cn =>
        if (DataType.isSupportedNumeric(cn.dataType)) {
          val endByte = cn.byteOffset + (cn.bitOffset + cn.bitCount + 7) / 8
          if (endByte > payload) {
            error(
              Code.RecLen,
              s"Channel '${cn.header.id}' ends at byte $endByte beyond payload $payload",
              Some(cn.header.address)
            )
          }
        }
      }
    }

    private def checkData(dg: DgBlock, cg: CgBlock): Unit = {
      dg.data.foreach { dataAddr =>
        try {
          val bytes = DataBlockReader.readAll(src, Some(dataAddr))
          val recLen = cg.recordLength
          if (recLen > 0) {
            val expected = cg.cycleCount * recLen
            if (bytes.length.toLong != expected) {
              error(
                Code.CycleCount,
                s"Decoded data is ${bytes.length} bytes, expected $expected " +
                  s"(cycle_count=${cg.cycleCount} * record_len=$recLen)",
                Some(dataAddr)
              )
            }
          }
        } catch {
          case ex: IllegalStateException =>
            // DataBlockReader throws on inflate/transpose failures.
            error(Code.DzIntegrity, s"Failed to read data block: ${ex.getMessage}", Some(dataAddr))
          case ex: Exception =>
            error(Code.Length, s"Failed to read data block: ${ex.getMessage}", Some(dataAddr))
        }
      }
    }

    /**
     * Validate a link target: it must lie inside the file with room for a full
     * header, the header id must match, and the block length must not overrun
     * the file. Returns false (and records an issue) on any failure.
     */
    private def checkHeader(addr: Long, expectedId: String): Boolean = {
      if (addr < 0 || addr + Mdf4Constants.BlockHeaderSize > size) {
        error(Code.LinkRange, s"Link 0x${addr.toHexString} outside file (size $size), expected $expectedId", Some(addr))
        return false
      }
      val header =
        try BlockHeader.read(src, addr)
        catch { case _: Exception =>
          error(Code.LinkRange, s"Cannot read header at 0x${addr.toHexString}", Some(addr))
          return false
        }
      if (header.id != expectedId) {
        error(Code.BlockId, s"Expected $expectedId at 0x${addr.toHexString}, found '${header.id}'", Some(addr))
        return false
      }
      val minLen = Mdf4Constants.BlockHeaderSize + header.linkCount * 8
      if (header.length < minLen) {
        error(Code.Length, s"$expectedId length ${header.length} < minimum $minLen", Some(addr))
        return false
      }
      if (addr + header.length > size) {
        error(Code.Length, s"$expectedId at 0x${addr.toHexString} overruns file (len ${header.length})", Some(addr))
        return false
      }
      true
    }
  }
}
