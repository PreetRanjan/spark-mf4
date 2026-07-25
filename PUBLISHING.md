# Publishing `spark-mf4` to Maven Central

The build is already configured for release: MIT license, POM metadata, GPG
signing (`sbt-pgp`), cross-building for Scala 2.12 + 2.13, and publishing to the
**Sonatype Central Portal** (`sbt-sonatype`). What remains are the steps that
require *your* accounts and keys — they can't be done for you.

> Publishing to Central is **permanent**: released coordinates can never be
> deleted or overwritten, only superseded by a new version. Do the SNAPSHOT/dry
> steps first.

## 1. Details (already filled in)

`build.sbt` is configured with groupId `com.pritishranjan`, GitHub user
`PreetRanjan`, repo `spark-mf4`, and the MIT metadata. Two things to do yourself:

- Confirm the `developers` display name (currently "Preet Ranjan").
- Set a **release version** (Central rejects `-SNAPSHOT`):
  `ThisBuild / version := "0.1.0"`.

## 2. Verify the namespace

Create an account at <https://central.sonatype.com>, then **Add Namespace →
`com.pritishranjan`**. The portal shows a **DNS TXT record** — add it to the
`pritishranjan.com` DNS zone and click *Verify*. (This proves you own the domain
and is what lets you publish under `com.pritishranjan`.)

## 3. Create a GPG signing key

```bash
gpg --gen-key                             # RSA 4096; note the KEY_ID
gpg --keyserver keyserver.ubuntu.com --send-keys <KEY_ID>   # distribute public key
gpg --armor --export-secret-keys <KEY_ID> > private.key     # for CI, if needed
```

`sbt-pgp` uses your GPG agent by default. (For CI, import the key and set a
passphrase env var — see the sbt-pgp docs.)

## 4. Add your Central credentials

Generate a **user token** in the Central Portal (Account → Generate User Token),
then create `~/.sbt/1.0/sonatype.sbt`:

```scala
credentials += Credentials(
  "Sonatype Nexus Repository Manager",
  "central.sonatype.com",
  "<TOKEN_USERNAME>",
  "<TOKEN_PASSWORD>"
)
```

Keep this file out of git (it holds secrets).

## 5. Publish

```bash
# Optional dry run to a local repo first:
sbt +publishLocalSigned

# Cross-build (2.12 + 2.13), sign, bundle, upload, and release:
sbt clean
sbt +publishSigned
sbt sonatypeBundleRelease
```

`sonatypeBundleRelease` uploads the signed bundle and releases it to Central.
(If your `sbt-sonatype` version exposes the Central-specific task
`sonatypeCentralUpload`/`sonatypeCentralRelease`, use those instead — see the
plugin README. Both require `sonatypeCredentialHost := "central.sonatype.com"`,
already set in `build.sbt`.)

Artifacts published (both Scala versions):

```
com.pritishranjan:spark-mf4_2.12:0.1.0
com.pritishranjan:spark-mf4_2.13:0.1.0
```

They appear on <https://central.sonatype.com> immediately and sync to
`repo1.maven.org` (search.maven.org) within ~30 minutes.

## 6. Consume it

```scala
// sbt
libraryDependencies += "com.pritishranjan" %% "spark-mf4" % "0.1.0"
```

```xml
<!-- Maven (note the _2.12 / _2.13 Scala suffix) -->
<dependency>
  <groupId>com.pritishranjan</groupId>
  <artifactId>spark-mf4_2.12</artifactId>
  <version>0.1.0</version>
</dependency>
```

## Checklist

- [ ] Namespace verified on central.sonatype.com; `organization` matches it
- [ ] Placeholders in `build.sbt` replaced; `version` is not a SNAPSHOT
- [ ] GPG key generated and public key sent to a keyserver
- [ ] `~/.sbt/1.0/sonatype.sbt` has your Central user token
- [ ] `sbt +test` green, `sbt +publishLocalSigned` works
- [ ] `sbt +publishSigned && sbt sonatypeBundleRelease`
