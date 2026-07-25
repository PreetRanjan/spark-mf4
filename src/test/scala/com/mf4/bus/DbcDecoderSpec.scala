package com.mf4.bus

import com.mf4.model.MdfValue
import com.mf4.testutil.Fixtures
import org.json4s._
import org.json4s.jackson.JsonMethods
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import scala.io.Source

/**
 * Validates the DBC parser and CAN signal decoder against a `canmatrix`-decoded
 * oracle (frames + expected physical/enum values in can_oracle.json), covering
 * little-endian, big-endian, signed, and value-table (enum) signals.
 */
class DbcDecoderSpec extends AnyFunSuite with Matchers {

  private implicit val fmt: Formats = DefaultFormats
  private val Tol = 1e-9

  private val dbc: Dbc = Dbc.read(Fixtures.source("test.dbc"))

  private def oracle(): JValue = {
    val f = Fixtures.file("can_oracle.json")
    val s = Source.fromFile(f, "UTF-8")
    try JsonMethods.parse(s.mkString) finally s.close()
  }

  test("DBC parses messages and signals") {
    dbc.message(256).map(_.name) shouldBe Some("EngineData")
    val eng = dbc.message(256).get.signals.find(_.name == "EngineSpeed").get
    eng.startBit shouldBe 0
    eng.size shouldBe 16
    eng.littleEndian shouldBe true
    eng.factor shouldBe 0.25
    dbc.message(256).get.signals.find(_.name == "Temp").get.signed shouldBe true
    dbc.message(291).get.signals.find(_.name == "Pressure").get.littleEndian shouldBe false
    dbc.message(256).get.signals.find(_.name == "Gear").get.valueTable(2L) shouldBe "Second"
  }

  test("every oracle frame decodes to the expected signal values") {
    (oracle() \ "frames").children.foreach { frame =>
      val id = (frame \ "id").extract[Long]
      val data = (frame \ "data").extract[Seq[Int]].map(_.toByte).toArray
      val decoded = CanDecoder.decode(dbc, id, data).map(d => d.name -> d.value).toMap

      (frame \ "signals").children.foreach { es =>
        val name = (es \ "name").extract[String]
        val got = decoded.getOrElse(name, fail(s"signal $name not decoded for id $id"))
        withClue(s"id=$id signal=$name: ") {
          (es \ "text") match {
            case JString(t) => got shouldBe MdfValue.Text(t)
            case _ =>
              val expected = (es \ "value").extract[Double]
              got.asDouble shouldBe (expected +- Tol)
          }
        }
      }
    }
  }
}
