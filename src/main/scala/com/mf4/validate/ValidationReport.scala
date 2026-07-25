package com.mf4.validate

/** Severity of a validation finding. */
sealed trait Severity
object Severity {
  /** A structural defect that prevents (correct) parsing. */
  case object Error extends Severity
  /** A file that parses but uses a feature outside MVP scope, or is suspect. */
  case object Warning extends Severity
}

/**
 * A single validation finding, identified by a stable `code` (see the codes in
 * [[Mdf4Validator]]) so tests and callers can assert on specific checks.
 */
final case class ValidationIssue(
    code: String,
    severity: Severity,
    message: String,
    blockAddress: Option[Long] = None
) {
  override def toString: String = {
    val at = blockAddress.map(a => s" @0x${a.toHexString}").getOrElse("")
    s"[$severity] $code: $message$at"
  }
}

/** The collected result of validating a file. */
final case class ValidationReport(issues: Seq[ValidationIssue]) {
  def errors: Seq[ValidationIssue]   = issues.filter(_.severity == Severity.Error)
  def warnings: Seq[ValidationIssue] = issues.filter(_.severity == Severity.Warning)

  /** True when there are no error-level findings (warnings are allowed). */
  def isValid: Boolean = errors.isEmpty

  /** True when there are no findings at all. */
  def isClean: Boolean = issues.isEmpty

  def codes: Set[String] = issues.map(_.code).toSet
  def hasCode(code: String): Boolean = issues.exists(_.code == code)

  override def toString: String =
    if (issues.isEmpty) "ValidationReport(clean)"
    else "ValidationReport:\n" + issues.map("  " + _).mkString("\n")
}

object ValidationReport {
  val clean: ValidationReport = ValidationReport(Nil)
}
