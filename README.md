# spark-mf4

[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)
[![Scala 2.12 / 2.13](https://img.shields.io/badge/scala-2.12%20%7C%202.13-red.svg)](build.sbt)
[![Spark 3.5](https://img.shields.io/badge/spark-3.5-orange.svg)](build.sbt)

A native **Scala Spark data source for ASAM MDF4 (`.mf4`) files** — read automotive /
measurement logger data directly in Spark, without a Python pre-conversion step:

```scala
// Wide: one column per channel of the selected channel group (master -> `timestamp`)
val df = spark.read.format("mf4").option("channelGroup", "0").load("data.mf4")
df.printSchema()   // timestamp, EngineRPM, VehSpeed, ...

// Long / tidy: one unified schema across all groups
spark.read.format("mf4").option("mode", "long").load("data.mf4")
//   timestamp | group | channel | value | unit
```

MDF4 is the dominant format for CAN/LIN/analog data loggers (CANedge, Vector, ETAS, INCA).
The usual Spark path is "convert to Parquet with `asammdf` + PyArrow, then read Parquet"; this
library instead reads `.mf4` files in place and in parallel across a cluster.

## Add the dependency

Once published to Maven Central (see [PUBLISHING.md](PUBLISHING.md)), pick the artifact matching
your cluster's Scala version (Databricks runtimes are **2.12**; vanilla Spark 3.5 can be 2.12 or 2.13):

```scala
// sbt — the %% picks the right Scala suffix automatically
libraryDependencies += "com.pritishranjan" %% "spark-mf4" % "0.1.0"
```

```xml
<!-- Maven — note the explicit _2.12 / _2.13 suffix -->
<dependency>
  <groupId>com.pritishranjan</groupId>
  <artifactId>spark-mf4_2.12</artifactId>
  <version>0.1.0</version>
</dependency>
```

Or build locally: `sbt +package` produces `target/scala-2.12/…​.jar` and `target/scala-2.13/…​.jar`,
usable via `spark-submit --jars` or as a Databricks cluster library.

## Status / scope

Supported — **MDF v4** (`.mf4`) and **legacy MDF v2/v3** (`.mdf`/`.dat`, little-endian), read
through the same `format("mf4")` source (version is auto-detected from the ID block):

- **Sorted and unsorted** data groups (record-id demultiplexing).
- Uncompressed `DT` and compressed `DZ`/`DL`/`HL` (deflate and transpose+deflate).
- Fixed-length **numeric** channels (integer & IEEE float, little- and big-endian).
- **String** channels (SBC / UTF-8 / UTF-16) and **byte-array** channels, both fixed-length
  and **VLSD** (`SD` signal data) — exposed as typed `String` / `Binary` columns.
- **Conversions**: `1:1`, linear, value-to-value tabular, rational, algebraic (formula), and
  **value-to-text / range-to-text (enums)** — enum channels surface as `String` columns.
- Virtual master channels, invalidation bits.
- **Intra-file parallelism**: large sorted groups are split into **cycle-range partitions**, so
  one file is read by several Spark tasks, each decompressing only the blocks covering its range
  (DataSourceV2). Unsorted groups are read whole in one partition.
- **Unfinalized files** are detected (validator warning); cycle counts fall back to the data size.
- **CAN/LIN bus decoding**: with `option("dbc", "file.dbc")` the reader recognises `CAN_DataFrame`
  groups (an `*.ID` + `*.DataBytes` channel) and decodes each frame into physical **signals** via
  the DBC — little- and big-endian bit layouts, signed signals, factor/offset, and value tables
  (enums). Output is a tidy frame: `timestamp, can_id, message, signal, value, value_text, unit`.

Not yet supported: array/composition channels, big-endian MDF3, multiplexed CAN signals, and
writing. (LZ4/ZSTD are intentionally not implemented — asammdf only ever writes standard deflate /
transpose+deflate to MDF4.) Undecodable channel types are skipped by the reader and flagged by
the validator.

### CAN decoding example

```scala
spark.read.format("mf4")
  .option("dbc", "signals.dbc")
  .load("raw_can.mf4")
  .show()
// timestamp | can_id | message    | signal      | value | value_text | unit
// 0.01      | 256    | EngineData | EngineSpeed | 800.0 | null       | rpm
// 0.01      | 256    | EngineData | Gear        | null  | Second     |
```

## Reader options

| Option | Default | Meaning |
|--------|---------|---------|
| `mode` | `wide` | `wide` (column per channel) or `long` (tidy: timestamp, group, channel, value, unit) |
| `channelGroup` | `0` | Which channel group to expose in `wide` mode |
| `timeColumn` | `timestamp` | Name of the master/time column in `wide` mode |
| `includeInvalid` | `false` | Emit invalid samples as their raw value instead of `null` |
| `maxRecordsPerPartition` | `1000000` | Max cycles per Spark partition (splits large sorted groups) |
| `dbc` | — | Path to a DBC file; switches to CAN/LIN signal-decode output |

## Layout

```
src/main/scala/com/mf4/
  io/         BinarySource (random access), ByteReader/Cursor (LE primitives)
  blocks/     ID + common header + HD/DG/CG/CN/CC + DT/DZ/DL/HL + text blocks + constants
  model/      Mdf4File / Mdf4Group / Mdf4Channel + resolved Conversion
  parser/     MdfParser (version dispatch) -> Mdf4Parser / Mdf3Parser; DataBlockReader
              (DT/DZ/DL/HL + MDF3 raw region), RecordDecoder, GroupData, DataGroupDemux
  validate/   Mdf4Validator + ValidationReport (coded structural/semantic checks)
  bus/        Dbc (DBC parser), CanDecoder (Intel/Motorola bit extraction), CanBus (group detection)
  spark/      Mf4DataSource (V2, registered as `mf4`) + Table/Scan/Partition, schema, row builder
tools/        gen_fixtures.py — asammdf-based fixture generator
```

The `com.mf4.parser` stack is **Spark-agnostic** and independently testable; the `com.mf4.spark`
layer wraps it in Spark's **DataSourceV2** API (`Mf4DataSource`), planning one partition per
cycle-range chunk of each sorted group so large files are read in parallel.

## Build & test

Requires a JDK (tested on 17) and sbt. Spark 3.5 / Scala 2.13.

```bash
# 1. Generate deterministic test fixtures (writes src/test/resources/mf4/*.mf4 + expected JSON)
python -m pip install -r tools/requirements.txt
python tools/gen_fixtures.py

# 2. Compile, test, package
sbt test
sbt package        # -> target/scala-2.13/spark-mf4_2.13-0.1.0-SNAPSHOT.jar
```

Use with spark-shell / spark-submit:

```bash
spark-shell --jars target/scala-2.13/spark-mf4_2.13-0.1.0-SNAPSHOT.jar
```

### How the tests validate correctness

The fixtures are generated by `asammdf`, and each fixture's `.expected.json` records the
**physical values asammdf itself decodes** — an independent oracle. The Scala reader must
reproduce those values byte-for-byte, for both uncompressed and transpose-deflate-compressed
files. Big-endian channels, invalidation bits, and the full validator matrix are covered by
in-memory files built via `MdfBuilder` for deterministic control.

## The validator

`com.mf4.validate.Mdf4Validator.validate(source)` walks the block hierarchy defensively (never
throwing on malformed input) and returns a `ValidationReport` of coded findings:

| Code | Sev | Check |
|------|-----|-------|
| `MAGIC` | E | MDF v4 identification |
| `BLOCK_ID` | E | link targets the expected block |
| `LENGTH` | E | block length consistent & within file |
| `LINK_RANGE` | E | links point inside the file |
| `REC_LEN` | E | channels fit within the record payload |
| `CYCLE_COUNT` | E | data size == cycle_count × record_length |
| `DZ_INTEGRITY` | E | compressed blocks inflate to their stated size |
| `DTYPE_SUPPORTED` | W | channel data type is MVP-decodable |
| `SORTED` | W | sorted (no record-id) data group |
| `VLSD` | W | non-VLSD channel group |

## References

- ASAM MDF standard: https://www.asam.net/standards/detail/mdf/wiki/
- `asammdf` (reference behaviour, LGPL — used only to generate fixtures): https://github.com/danielhrisca/asammdf
- Spark data sources: https://spark.apache.org/docs/latest/sql-data-sources.html

## Contributing

Issues and pull requests are welcome. Please run `sbt +test` (cross-builds and tests on both
Scala 2.12 and 2.13) before submitting. Test fixtures are regenerated with
`python tools/gen_fixtures.py` (requires the packages in `tools/requirements.txt`).

## License

Licensed under the [MIT License](LICENSE).

The parser is a clean-room Scala implementation written against the public ASAM MDF specification
and observed file structure. The Python `asammdf` library (LGPL) is used only in `tools/` to
generate test fixtures and oracle values — none of its source is copied or distributed, so this
project is not a derivative work and is free to be MIT-licensed.
