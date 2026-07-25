package com.mf4.model

import scala.collection.mutable

/**
 * A minimal arithmetic-expression evaluator for MDF4 algebraic (`cc_type = 3`)
 * conversions. Supports the variable `X`, decimal literals, the operators
 * `+ - * / ^`, unary minus, and parentheses — sufficient for the common linear
 * / polynomial formulas loggers emit. Anything it cannot parse compiles to the
 * identity function (the validator flags such channels separately).
 *
 * The formula is parsed once (shunting-yard to RPN) and reused per sample.
 */
object FormulaEval {

  def compile(formula: String): Double => Double =
    try {
      val rpn = toRpn(tokenize(formula))
      (x: Double) => evalRpn(rpn, x)
    } catch {
      case _: Exception => (x: Double) => x
    }

  private sealed trait Tok
  private final case class Num(v: Double) extends Tok
  private case object Var extends Tok
  private final case class Op(c: Char) extends Tok
  private case object LParen extends Tok
  private case object RParen extends Tok

  private def tokenize(s: String): List[Tok] = {
    val out = mutable.ListBuffer.empty[Tok]
    var i = 0
    val n = s.length
    while (i < n) {
      val c = s(i)
      if (c.isWhitespace) i += 1
      else if (c.isDigit || c == '.') {
        val start = i
        while (i < n && (s(i).isDigit || s(i) == '.' || s(i) == 'e' || s(i) == 'E' ||
          ((s(i) == '+' || s(i) == '-') && (s(i - 1) == 'e' || s(i - 1) == 'E')))) i += 1
        out += Num(s.substring(start, i).toDouble)
      } else if (c == 'X' || c == 'x') { out += Var; i += 1 }
      else if ("+-*/^".indexOf(c.toInt) >= 0) { out += Op(c); i += 1 }
      else if (c == '(') { out += LParen; i += 1 }
      else if (c == ')') { out += RParen; i += 1 }
      else throw new IllegalArgumentException(s"Unexpected char '$c' in formula")
    }
    out.toList
  }

  private def prec(c: Char): Int = c match {
    case '+' | '-' => 1
    case '*' | '/' => 2
    case '^'       => 3
    case _         => 0
  }
  private def rightAssoc(c: Char): Boolean = c == '^'

  /** Shunting-yard, inserting a leading 0 to turn unary minus into binary. */
  private def toRpn(tokens: List[Tok]): Array[Tok] = {
    val output = mutable.ListBuffer.empty[Tok]
    val ops = mutable.Stack.empty[Tok]
    var prev: Option[Tok] = None

    tokens.foreach {
      case t @ Num(_) => output += t; prev = Some(t)
      case Var        => output += Var; prev = Some(Var)
      case Op(c) =>
        // Unary minus/plus: at start, after another operator, or after '('.
        val unary = c == '-' || c == '+'
        val atUnaryPos = prev.isEmpty || prev.contains(LParen) || prev.exists(_.isInstanceOf[Op])
        if (unary && atUnaryPos) output += Num(0.0)
        while (ops.headOption.exists {
          case Op(o) => prec(o) > prec(c) || (prec(o) == prec(c) && !rightAssoc(c))
          case _     => false
        }) output += ops.pop()
        ops.push(Op(c)); prev = Some(Op(c))
      case LParen => ops.push(LParen); prev = Some(LParen)
      case RParen =>
        while (ops.headOption.exists(_ != LParen)) output += ops.pop()
        if (ops.isEmpty) throw new IllegalArgumentException("Unbalanced parentheses")
        ops.pop() // discard LParen
        prev = Some(RParen)
    }
    while (ops.nonEmpty) {
      val op = ops.pop()
      if (op == LParen) throw new IllegalArgumentException("Unbalanced parentheses")
      output += op
    }
    output.toArray
  }

  private def evalRpn(rpn: Array[Tok], x: Double): Double = {
    val st = mutable.Stack.empty[Double]
    var i = 0
    while (i < rpn.length) {
      rpn(i) match {
        case Num(v) => st.push(v)
        case Var    => st.push(x)
        case Op(c) =>
          val b = st.pop()
          val a = st.pop()
          st.push(c match {
            case '+' => a + b
            case '-' => a - b
            case '*' => a * b
            case '/' => a / b
            case '^' => math.pow(a, b)
          })
        case _ => throw new IllegalStateException("Bad RPN")
      }
      i += 1
    }
    st.pop()
  }
}
