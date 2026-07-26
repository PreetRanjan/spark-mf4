"""Spark entry points for reading MDF/MF4 files via asammdf.

Design: Spark's built-in ``binaryFile`` source lists and reads the files as
``(path, content)`` on any storage it supports (DBFS, S3, ADLS, local). Each
file's bytes are handed to asammdf through an in-memory buffer inside
``mapInPandas``, so there is no dependence on a local filesystem path on the
executors. One file is processed per task, in parallel.

Usage::

    from spark_mf4 import read_mf4
    df = read_mf4(spark, "/Volumes/main/default/logs/")   # dir, glob, or file
    df = read_mf4(spark, "s3://bucket/log.mf4", raster=0.1)
"""
from __future__ import annotations

import re
from typing import Optional, Sequence

from .reader import infer_pandas_schema, mf4_to_pandas


def _col_spark_type(series):
    from pyspark.sql.types import (
        BinaryType, BooleanType, DoubleType, LongType, StringType, TimestampType,
    )

    kind = series.dtype.kind
    if kind == "f":
        return DoubleType()
    if kind in ("i", "u"):
        return LongType()
    if kind == "b":
        return BooleanType()
    if kind == "M":
        return TimestampType()
    if kind in ("S", "V"):
        return BinaryType()
    # object: look at a concrete value
    non_null = series.dropna()
    val = non_null.iloc[0] if len(non_null) else None
    if isinstance(val, (bytes, bytearray)):
        return BinaryType()
    if isinstance(val, bool):
        return BooleanType()
    if isinstance(val, int):
        return LongType()
    if isinstance(val, float):
        return DoubleType()
    return StringType()


def _spark_schema(sample_pdf, add_source_column: bool):
    from pyspark.sql.types import StringType, StructField, StructType

    fields = [StructField(c, _col_spark_type(sample_pdf[c]), True) for c in sample_pdf.columns]
    if add_source_column:
        fields.append(StructField("source_file", StringType(), True))
    return StructType(fields)


def _normalize_path(path: str) -> str:
    """Accept the Python/FUSE form of a mount and rewrite it to the Spark form,
    so both ``/dbfs/mnt/...`` and ``/mnt/...`` work."""
    if path.startswith("/dbfs/"):
        return path[len("/dbfs"):]  # -> "/mnt/..." or "/FileStore/..."
    return path


def read_mf4(
    spark,
    path,
    channels: Optional[list] = None,
    channel_group: Optional[int] = None,
    raster: Optional[float] = None,
    time_from_zero: bool = False,
    add_source_column: bool = True,
    extensions: Optional[Sequence[str]] = ("mf4", "mdf", "dat"),
    path_glob: Optional[str] = None,
    recursive: bool = True,
    dbc: Optional[str] = None,
):
    """Read one or many MDF/MF4 files into a Spark DataFrame (via asammdf).

    ``path`` may be a single file, a directory, or a glob (a Spark path such as
    ``/mnt/...``, ``dbfs:/...``, ``abfss://...``; the Python/FUSE ``/dbfs/...``
    form is accepted and rewritten). Matching files are read in parallel — one
    Spark task per file.

    Files are matched case-insensitively by ``extensions`` (``mf4``/``mdf``/``dat``
    by default). Pass ``extensions=None`` or ``path_glob='*'`` to read regardless
    of extension, or ``path_glob`` for a Spark ``pathGlobFilter``.

    ``dbc`` (a Spark path to a ``.dbc`` database): decode raw CAN logging into
    physical signals — the output columns become the DBC signal names. The DBC is
    read once on the driver and shipped to the executors.

    Other options mirror :func:`spark_mf4.reader.mf4_to_pandas`;
    ``add_source_column`` appends the originating file path as ``source_file``.
    """
    from pyspark.sql.types import StringType

    # A DBC turns raw CAN frames into signals. Read it once on the driver and
    # ship its (small) bytes to the executors via the closure.
    dbc_bytes = None
    if dbc is not None:
        dbc_row = spark.read.format("binaryFile").load(_normalize_path(dbc)).head()
        if dbc_row is None:
            raise ValueError(f"DBC file not found at: {dbc}")
        dbc_bytes = bytes(dbc_row["content"])

    opts = dict(
        channels=channels,
        channel_group=channel_group,
        raster=raster,
        time_from_zero=time_from_zero,
        dbc=dbc_bytes,
    )

    from pyspark.sql.functions import col

    spark_path = _normalize_path(path)
    reader = spark.read.format("binaryFile").option("recursiveFileLookup", str(recursive).lower())
    if path_glob:
        reader = reader.option("pathGlobFilter", path_glob)
    binary = reader.load(spark_path).select("path", "content")

    # Case-insensitive extension filter (unless the caller pinned a path_glob).
    if not path_glob and extensions:
        pattern = r"(?i)\.(" + "|".join(re.escape(e) for e in extensions) + r")$"
        binary = binary.filter(col("path").rlike(pattern))

    first = binary.head()
    if first is None:
        raise ValueError(
            f"No MDF/MF4 files found at: {spark_path} "
            f"(extensions={tuple(extensions) if extensions else None}). "
            f"If your files use a different extension, pass extensions=None or path_glob='*'."
        )

    sample = infer_pandas_schema(bytes(first["content"]), **opts)
    schema = _spark_schema(sample, add_source_column)
    field_names = [f.name for f in schema.fields]
    string_cols = {f.name for f in schema.fields if isinstance(f.dataType, StringType)}

    def _map(iterator):
        for batch in iterator:
            for src_path, content in zip(batch["path"], batch["content"]):
                pdf = mf4_to_pandas(bytes(content), **opts)
                if add_source_column:
                    pdf["source_file"] = src_path
                # Align to the inferred schema: add missing cols, order, coerce strings.
                for name in field_names:
                    if name not in pdf.columns:
                        pdf[name] = None
                for name in string_cols:
                    pdf[name] = pdf[name].map(lambda v: None if v is None else str(v))
                yield pdf[field_names]

    return binary.mapInPandas(_map, schema=schema)
