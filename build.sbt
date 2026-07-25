// Maven groupId = reverse-DNS of pritishranjan.com. Verify this namespace on
// central.sonatype.com via the DNS TXT record before releasing (see PUBLISHING.md).
// (It intentionally differs from the Scala package names, which stay com.mf4.*.)
ThisBuild / organization := "com.pritishranjan"
ThisBuild / version      := "0.1.0-SNAPSHOT"
ThisBuild / scalaVersion := "2.13.14"
// Databricks runtimes are Scala 2.12; cross-build so a matching jar is available.
ThisBuild / crossScalaVersions := Seq("2.13.14", "2.12.18")

lazy val sparkVersion = "3.5.1"

// ---- Open-source / Maven Central publishing metadata --------------------------
// TODO: replace the <...> placeholders with your details before releasing.
ThisBuild / organizationName := "spark-mf4"
ThisBuild / homepage    := Some(url("https://github.com/PreetRanjan/spark-mf4"))
ThisBuild / licenses    := List("MIT" -> url("https://opensource.org/licenses/MIT"))
ThisBuild / description := "A native Apache Spark data source for ASAM MDF (MF4/MDF v3) measurement files, with CAN/DBC signal decoding."
ThisBuild / developers := List(
  Developer(
    id    = "PreetRanjan",
    name  = "Preet Ranjan", // change if you prefer a different display name
    email = "preetish.888@gmail.com",
    url   = url("https://github.com/PreetRanjan")
  )
)
ThisBuild / scmInfo := Some(ScmInfo(
  url("https://github.com/PreetRanjan/spark-mf4"),
  "scm:git:https://github.com/PreetRanjan/spark-mf4.git"
))
ThisBuild / versionScheme := Some("early-semver")

// Sonatype Central Portal (the successor to legacy OSSRH).
ThisBuild / publishTo := sonatypePublishToBundle.value
ThisBuild / sonatypeCredentialHost := "central.sonatype.com"
ThisBuild / sonatypeProfileName := "com.pritishranjan"
ThisBuild / publishMavenStyle := true
ThisBuild / pomIncludeRepository := { _ => false }

lazy val root = (project in file("."))
  .settings(
    name := "spark-mf4",
    // Spark is provided by the cluster at runtime.
    libraryDependencies ++= Seq(
      "org.apache.spark" %% "spark-sql" % sparkVersion % Provided,
      "org.apache.spark" %% "spark-core" % sparkVersion % Provided,
      // Tests run a local Spark, so we need spark on the test classpath too.
      "org.apache.spark" %% "spark-sql" % sparkVersion % Test,
      "org.scalatest"    %% "scalatest" % "3.2.19"     % Test
    ),
    // Spark 3.5 targets Java 8/11/17; keep bytecode at 8 for broad compatibility.
    javacOptions ++= Seq("-source", "1.8", "-target", "1.8"),
    scalacOptions ++= Seq(
      "-deprecation",
      "-feature",
      "-unchecked",
      "-encoding", "UTF-8"
    ),
    // Spark's use of reflection / Java module access needs these on JDK 17.
    Test / fork := true,
    Test / javaOptions ++= Seq(
      "--add-opens=java.base/java.lang=ALL-UNNAMED",
      "--add-opens=java.base/java.nio=ALL-UNNAMED",
      "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED",
      "--add-opens=java.base/java.util=ALL-UNNAMED",
      "-Dspark.ui.enabled=false",
      "-Dspark.master=local[2]"
    ),
    Test / parallelExecution := false
  )
