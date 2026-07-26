"""Core MDF/MF4 reading logic, backed by ``asammdf`` and returning pandas frames.

This is the engine behind the Spark reader (see :mod:`spark_mf4.functions`). It is
deliberately Spark-free so it can be unit-tested on its own and reused anywhere.
"""
from __future__ import annotations

import io
import re
from typing import Iterable, Optional, Union

import pandas as pd

_TIME_COL = "timestamp"

# Anything asammdf's MDF() accepts: a path or a binary file-like object.
Mf4Source = Union[str, bytes, io.IOBase]


def sanitize_columns(columns: Iterable[str]) -> list[str]:
    """Make column names safe/unique for Spark (no dots/spaces, no duplicates)."""
    seen: dict[str, int] = {}
    out: list[str] = []
    for raw in columns:
        name = re.sub(r"[^0-9A-Za-z_]+", "_", str(raw)).strip("_") or "col"
        if name in seen:
            seen[name] += 1
            name = f"{name}_{seen[name]}"
        else:
            seen[name] = 0
        out.append(name)
    return out


def mf4_to_pandas(
    source: Mf4Source,
    channels: Optional[list[str]] = None,
    channel_group: Optional[int] = None,
    raster: Optional[float] = None,
    time_from_zero: bool = False,
    reduce_memory_usage: bool = False,
    dbc: Optional[bytes] = None,
) -> pd.DataFrame:
    """Read one MDF/MF4 file into a pandas DataFrame using asammdf.

    ``source`` may be a filesystem path **or** raw bytes / a binary file-like
    object (so Spark can hand over ``binaryFile`` content directly, avoiding any
    dependence on a local filesystem path on the executors).

    - ``dbc`` set (raw bytes of a DBC): decode raw CAN bus logging into physical
      **signals** via asammdf ``extract_bus_logging``; columns become the DBC
      signal names.
    - ``channel_group`` set: read just that channel group (native time base).
    - otherwise: read the whole file as a wide table (asammdf ``to_dataframe``),
      optionally resampled to ``raster`` seconds or restricted to ``channels``.

    The master/time channel becomes a ``timestamp`` column (first column);
    remaining columns are the channels/signals, with names sanitised for Spark.
    """
    from asammdf import MDF

    if isinstance(source, (bytes, bytearray)):
        source = io.BytesIO(source)

    with MDF(source) as mdf:
        if dbc is not None:
            pdf = _decode_can(mdf, dbc, channels=channels, raster=raster, time_from_zero=time_from_zero)
        elif channel_group is not None:
            pdf = mdf.get_group(channel_group, raster=raster, time_from_zero=time_from_zero)
        else:
            pdf = mdf.to_dataframe(
                channels=channels,
                raster=raster,
                time_from_zero=time_from_zero,
                reduce_memory_usage=reduce_memory_usage,
            )

    # asammdf puts the master on the index (named "timestamps").
    pdf = pdf.reset_index()
    pdf = pdf.rename(columns={pdf.columns[0]: _TIME_COL})
    pdf.columns = sanitize_columns(pdf.columns)
    return pdf


def _decode_can(mdf, dbc_bytes: bytes, channels, raster, time_from_zero) -> pd.DataFrame:
    """Decode raw CAN frames into physical signals using a DBC (bytes).

    The DBC is written to a temp file because asammdf's ``extract_bus_logging``
    takes a database path; the decoded MDF's channels are the DBC signals.
    """
    import os
    import tempfile

    fd, dbc_path = tempfile.mkstemp(suffix=".dbc")
    try:
        with os.fdopen(fd, "wb") as f:
            f.write(dbc_bytes)
        decoded = mdf.extract_bus_logging(database_files={"CAN": [(dbc_path, 0)]})
    finally:
        os.unlink(dbc_path)

    try:
        return decoded.to_dataframe(channels=channels, raster=raster, time_from_zero=time_from_zero)
    finally:
        decoded.close()


def infer_pandas_schema(source: Mf4Source, **opts) -> pd.DataFrame:
    """Read a file to learn the column names/dtypes for Spark schema inference."""
    return mf4_to_pandas(source, **opts).iloc[:5]
