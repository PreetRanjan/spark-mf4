// GPG signing of published artifacts (required by Maven Central).
addSbtPlugin("com.github.sbt" % "sbt-pgp" % "2.2.1")

// Publishing to the Sonatype Central Portal (successor to OSSRH).
addSbtPlugin("org.xerial.sbt" % "sbt-sonatype" % "3.11.3")
