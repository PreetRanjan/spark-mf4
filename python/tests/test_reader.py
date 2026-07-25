"""Tests for the asammdf-backed reader core (no Spark required)."""
import json
import os

import pytest

from spark_mf4.reader import mf4_to_pandas, sanitize_columns

FIXTURES = os.path.normpath(
    os.path.join(os.path.dirname(__file__), "..", "..", "src", "test", "resources", "mf4")
)


def _fixture(name):
    return os.path.join(FIXTURES, name)


def _expected(name):
    with open(_fixture(name) + ".expected.json", encoding="utf-8") as f:
        return json.load(f)


def test_sanitize_columns_dedups_and_cleans():
    assert sanitize_columns(["a.b", "a b", "a.b", ""]) == ["a_b", "a_b_1", "a_b_2", "col"]


@pytest.mark.parametrize("name,rows", [
    ("sorted_dt_numeric.mf4", 10),
    ("sorted_dz_numeric.mf4", 10),
    ("v3_numeric.mdf", 8),
])
def test_reads_rows(name, rows):
    df = mf4_to_pandas(_fixture(name))
    assert len(df) == rows
    assert df.columns[0] == "timestamp"
    # non-empty, numeric channels present
    assert any(c != "timestamp" for c in df.columns)


def test_values_match_oracle():
    df = mf4_to_pandas(_fixture("sorted_dt_numeric.mf4")).sort_values("timestamp")
    exp = _expected("sorted_dt_numeric.mf4")
    scaled = next(c for c in exp["groups"][0]["channels"] if c["name"] == "Scaled")["values"]
    assert list(df["Scaled"].astype(float)) == pytest.approx(scaled)


def test_reads_from_bytes():
    data = open(_fixture("sorted_dz_numeric.mf4"), "rb").read()
    df = mf4_to_pandas(data)  # bytes -> BytesIO -> asammdf
    assert len(df) == 10 and "U8" in df.columns


def test_channel_group_selection():
    # multi_group has two groups; selecting group 0 yields its channels (A, B).
    df = mf4_to_pandas(_fixture("multi_group.mf4"), channel_group=0)
    assert "A" in df.columns and "B" in df.columns
    assert len(df) == 5
