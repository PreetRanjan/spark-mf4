package com.mf4.testutil

import com.mf4.io.BinarySource
import org.json4s._
import org.json4s.jackson.JsonMethods

import java.io.File
import scala.io.Source

/** A channel's expected physical values: numeric in `values`, text in `texts`. */
final case class ExpChannel(
    name: String,
    unit: String,
    dataType: Int,
    values: Option[Seq[Double]],
    texts: Option[Seq[String]]
)

/** A group's expected contents, as decoded by asammdf itself. */
final case class ExpGroup(index: Int, cycleCount: Int, master: Seq[Double], channels: Seq[ExpChannel])

/** The `<fixture>.expected.json` oracle produced by tools/gen_fixtures.py. */
final case class Expected(version: String, groups: Seq[ExpGroup]) {
  def group(i: Int): ExpGroup = groups(i)
  def channel(group: Int, name: String): ExpChannel =
    groups(group).channels.find(_.name == name).getOrElse(
      throw new NoSuchElementException(s"No channel '$name' in group $group")
    )
}

/**
 * Test-side access to the generated fixtures and their expected-value oracles.
 * Fixtures live under src/test/resources/mf4 and are read from the working
 * directory (the project base dir when tests fork).
 */
object Fixtures {
  private implicit val formats: Formats = DefaultFormats

  val dir = new File("src/test/resources/mf4")

  def file(name: String): File = new File(dir, name)

  def source(name: String): BinarySource = BinarySource.fromPath(file(name).toPath)

  def path(name: String): String = file(name).getAbsolutePath

  def expected(fixtureName: String): Expected = {
    val f = new File(dir, fixtureName + ".expected.json")
    val text = {
      val s = Source.fromFile(f, "UTF-8")
      try s.mkString finally s.close()
    }
    val json = JsonMethods.parse(text)

    val version = (json \ "version").extract[String]
    val groups = (json \ "groups").children.map { g =>
      val index = (g \ "index").extract[Int]
      val cycleCount = (g \ "cycle_count").extract[Int]
      val master = (g \ "master" \ "values").extract[Seq[Double]]
      val channels = (g \ "channels").children.map { c =>
        val values = (c \ "values") match {
          case JNull | JNothing => None
          case arr              => Some(arr.extract[Seq[Double]])
        }
        val texts = (c \ "texts") match {
          case JNull | JNothing => None
          case arr              => Some(arr.extract[Seq[String]])
        }
        ExpChannel(
          name = (c \ "name").extract[String],
          unit = (c \ "unit").extract[String],
          dataType = (c \ "data_type").extract[Int],
          values = values,
          texts = texts
        )
      }
      ExpGroup(index, cycleCount, master, channels)
    }
    Expected(version, groups)
  }
}
