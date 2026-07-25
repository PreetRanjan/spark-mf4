#!/usr/bin/env python
"""
Generate deterministic MDF4 (.mf4) test fixtures using asammdf, plus a sibling
<name>.expected.json capturing the *physical* values asammdf itself decodes.

Because the expected values are asammdf's own read-back of the file it wrote,
they are ground truth: the Scala reader must reproduce them exactly. This keeps
the test oracle independent of any assumptions about byte layout or conversion
semantics.

Fixtures written to src/test/resources/mf4/:
  sorted_dt_numeric.mf4   1 group, mixed int/float widths + a linear conversion,
                          uncompressed (DTBLOCK).
  sorted_dz_numeric.mf4   same signals, transposed-deflate compression (DZBLOCK).
  multi_group.mf4         2 channel groups with different timebases.
  string_channel.mf4      a string channel (exercises the validator dtype warning).
Corrupt variants for the validator are produced by byte-patching:
  not_mdf.bin, old_version.mf4, bad_hd.mf4, truncated.mf4

Run:  python tools/gen_fixtures.py
"""
import json
import os
import shutil

import numpy as np
from asammdf import MDF, Signal
from asammdf.blocks import v4_constants as v4c
from asammdf.blocks.v4_blocks import ChannelConversion
from asammdf.blocks import v2_v3_constants as v3c
from asammdf.blocks.v2_v3_blocks import ChannelConversion as ChannelConversionV3

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.normpath(os.path.join(HERE, "..", "src", "test", "resources", "mf4"))

# asammdf compression algorithms
NO_COMPRESSION = 0
DEFLATE = 1
TRANSPOSED_DEFLATE = 2

MASTER_TYPES = (v4c.CHANNEL_TYPE_MASTER, v4c.CHANNEL_TYPE_VIRTUAL_MASTER)


def numeric_signals(n=10, dt=0.01):
    t = np.arange(n, dtype=np.float64) * dt
    linear = ChannelConversion(conversion_type=v4c.CONVERSION_TYPE_LIN, a=0.5, b=10.0)
    return t, [
        Signal(np.arange(n, dtype=np.uint8), t, name="U8", unit="count"),
        Signal((np.arange(n, dtype=np.int16) - 5), t, name="I16", unit="C"),
        Signal((np.arange(n, dtype=np.uint32) + 100), t, name="U32", unit="rpm"),
        Signal((np.arange(n, dtype=np.float32) * 1.5), t, name="F32", unit="V"),
        Signal((np.arange(n, dtype=np.float64) * 0.1), t, name="F64", unit="s"),
        Signal(np.arange(n, dtype=np.uint16), t, name="Scaled", unit="x", conversion=linear),
    ]


def build_numeric(path, compression):
    mdf = MDF(version="4.10")
    t, signals = numeric_signals()
    mdf.append(signals, comment="numeric group")
    mdf.save(path, overwrite=True, compression=compression)
    mdf.close()


def build_multi_group(path):
    mdf = MDF(version="4.10")
    t0 = np.arange(5, dtype=np.float64) * 0.02
    mdf.append(
        [
            Signal(np.arange(5, dtype=np.uint8), t0, name="A", unit="a"),
            Signal(np.arange(5, dtype=np.float64) * 2.0, t0, name="B", unit="b"),
        ],
        comment="group0",
    )
    t1 = np.arange(3, dtype=np.float64) * 0.05
    mdf.append(
        [
            Signal((np.arange(3, dtype=np.int16) - 1), t1, name="C", unit="c"),
            Signal(np.arange(3, dtype=np.float32) * 0.25, t1, name="D", unit="d"),
        ],
        comment="group1",
    )
    mdf.save(path, overwrite=True, compression=NO_COMPRESSION)
    mdf.close()


def build_string_channel(path):
    mdf = MDF(version="4.10")
    n = 4
    t = np.arange(n, dtype=np.float64) * 0.1
    labels = np.array(["idle", "run", "run", "stop"], dtype="S8")
    mdf.append(
        [
            Signal(np.arange(n, dtype=np.uint8), t, name="Num", unit="n"),
            Signal(labels, t, name="Label", unit="", encoding="latin-1"),
        ],
        comment="string group",
    )
    mdf.save(path, overwrite=True, compression=NO_COMPRESSION)
    mdf.close()


def build_enum(path):
    """A uint8 channel with a value-to-text (enum) conversion."""
    mdf = MDF(version="4.10")
    n = 6
    t = np.arange(n, dtype=np.float64) * 0.1
    raw = np.array([0, 1, 2, 0, 3, 1], dtype=np.uint8)
    conv = {
        "conversion_type": v4c.CONVERSION_TYPE_TABX,
        "val_0": 0.0, "val_1": 1.0, "val_2": 2.0,
        "text_0": b"P", "text_1": b"R", "text_2": b"N",
        "default": b"unknown",
    }
    mdf.append([Signal(raw, t, name="Gear", unit="", conversion=conv)], comment="enum group")
    mdf.save(path, overwrite=True, compression=NO_COMPRESSION)
    mdf.close()


def build_v3(path, n=8):
    """A legacy MDF v3.30 file with mixed numeric types and a linear conversion."""
    mdf = MDF(version="3.30")
    t = np.arange(n, dtype=np.float64) * 0.01
    lin = ChannelConversionV3(conversion_type=v3c.CONVERSION_TYPE_LINEAR, a=10.0, b=0.5)
    mdf.append(
        [
            Signal(np.arange(n, dtype=np.uint8), t, name="U8", unit="c"),
            Signal((np.arange(n, dtype=np.int16) - 3), t, name="I16", unit="C"),
            Signal((np.arange(n, dtype=np.float32) * 1.5), t, name="F32", unit="V"),
            Signal((np.arange(n, dtype=np.float64) * 0.1), t, name="F64", unit="s"),
            Signal(np.arange(n, dtype=np.uint16), t, name="Scaled", unit="x", conversion=lin),
        ],
        comment="v3 numeric group",
    )
    mdf.save(path, overwrite=True)
    mdf.close()


def build_v3_multigroup(path):
    """A v3.30 file with two channel groups (different lengths/timebases)."""
    mdf = MDF(version="3.30")
    t0 = np.arange(5, dtype=np.float64) * 0.02
    mdf.append(
        [Signal(np.arange(5, dtype=np.uint8), t0, name="A", unit="a"),
         Signal(np.arange(5, dtype=np.float64) * 2.0, t0, name="B", unit="b")],
        comment="g0",
    )
    t1 = np.arange(3, dtype=np.float64) * 0.05
    mdf.append(
        [Signal((np.arange(3, dtype=np.int16) - 1), t1, name="C", unit="c")],
        comment="g1",
    )
    mdf.save(path, overwrite=True)
    mdf.close()


def build_large(path, n=300000):
    """A large single-group file that asammdf splits into multiple compressed
    (HL -> DL -> several DZ) blocks — for block-map / range / partition tests.
    Values follow a known formula so no giant expected JSON is needed:
    V[i] = i, C[i] = i mod 65536, master t[i] = i * 0.001.
    """
    mdf = MDF(version="4.10")
    t = np.arange(n, dtype=np.float64) * 0.001
    mdf.append(
        [
            Signal(np.arange(n, dtype=np.float64), t, name="V", unit="x"),
            Signal((np.arange(n, dtype=np.int64) % 65536).astype(np.uint16), t, name="C", unit="c"),
        ],
        comment="large group",
    )
    mdf.save(path, overwrite=True, compression=TRANSPOSED_DEFLATE)
    mdf.close()


def build_rational(path):
    """A channel with a rational conversion (phys = x^2)."""
    mdf = MDF(version="4.10")
    n = 5
    t = np.arange(n, dtype=np.float64) * 0.1
    raw = np.arange(n, dtype=np.float64)
    conv = ChannelConversion(
        conversion_type=v4c.CONVERSION_TYPE_RAT,
        P1=1.0, P2=0.0, P3=0.0, P4=0.0, P5=0.0, P6=1.0,
    )
    mdf.append([Signal(raw, t, name="Sq", unit="u", conversion=conv)], comment="rational group")
    mdf.save(path, overwrite=True, compression=NO_COMPRESSION)
    mdf.close()


DBC_TEXT = b'''VERSION ""
BS_:
BU_: ECU
BO_ 256 EngineData: 8 ECU
 SG_ EngineSpeed : 0|16@1+ (0.25,0) [0|16383.75] "rpm" ECU
 SG_ Gear : 16|4@1+ (1,0) [0|15] "" ECU
 SG_ Temp : 24|8@1- (1,-40) [-40|215] "degC" ECU
BO_ 291 BEMsg: 8 ECU
 SG_ Pressure : 7|16@0+ (0.1,0) [0|6553.5] "kPa" ECU
VAL_ 256 Gear 0 "Neutral" 1 "First" 2 "Second" ;
'''

# Frames to exercise the decoder: (arbitration id, 8 data bytes).
CAN_FRAMES = [
    (256, [0x80, 0x0C, 0x02, 0x19, 0, 0, 0, 0]),   # EngSpeed 800, Gear 2, Temp -15
    (256, [0x00, 0x04, 0x00, 0x28, 0, 0, 0, 0]),   # EngSpeed 256, Gear Neutral, Temp 0
    (256, [0xFF, 0xFF, 0x01, 0x00, 0, 0, 0, 0]),   # EngSpeed max, Gear First, Temp -40
    (291, [0x01, 0x02, 0, 0, 0, 0, 0, 0]),         # Pressure 25.8 (big-endian)
    (291, [0xAB, 0xCD, 0, 0, 0, 0, 0, 0]),         # Pressure 4398.1 (big-endian)
]


def build_can(dbc_path, oracle_path):
    """Write the DBC and a canmatrix-decoded oracle for the CAN frames."""
    import canmatrix.formats
    with open(dbc_path, "wb") as f:
        f.write(DBC_TEXT)
    db = canmatrix.formats.loadp_flat(dbc_path)

    frames_out = []
    for arb_id, data in CAN_FRAMES:
        frame = db.frame_by_id(canmatrix.ArbitrationId(arb_id))
        decoded = frame.decode(bytes(data))
        sigs = []
        for name, ds in decoded.items():
            s = ds.signal
            raw = float(ds.raw_value)
            table = {int(k): v for k, v in (s.values or {}).items()}
            if int(raw) in table:
                sigs.append({"message": frame.name, "name": name,
                             "value": None, "text": table[int(raw)], "unit": s.unit or ""})
            else:
                phys = raw * float(s.factor) + float(s.offset)
                sigs.append({"message": frame.name, "name": name,
                             "value": phys, "text": None, "unit": s.unit or ""})
        frames_out.append({"id": arb_id, "data": data, "signals": sigs})

    with open(oracle_path, "w", encoding="utf-8") as f:
        json.dump({"dbc": os.path.basename(dbc_path), "frames": frames_out}, f, indent=2)


def to_list(samples):
    """Numeric samples as a list of floats, or None if not numeric."""
    if samples.dtype.kind in ("f", "i", "u", "b"):
        return [float(x) for x in samples.tolist()]
    return None


def to_text_list(samples):
    """String/bytes samples as a list of strings, or None if numeric."""
    if samples.dtype.kind in ("S", "U", "O"):
        out = []
        for x in samples.tolist():
            if isinstance(x, bytes):
                out.append(x.decode("latin-1"))
            else:
                out.append(str(x))
        return out
    return None


def dump_expected(path):
    """Read the file back with asammdf and record its decoded physical values."""
    mdf = MDF(path)
    groups = []
    for gi in range(len(mdf.groups)):
        master = np.asarray(mdf.get_master(gi))
        channels = []
        for ci, ch in enumerate(mdf.groups[gi].channels):
            if ch.channel_type in MASTER_TYPES:
                continue
            sig = mdf.get(group=gi, index=ci)
            samples = np.asarray(sig.samples)
            channels.append(
                {
                    "name": ch.name,
                    "unit": sig.unit or "",
                    "data_type": int(ch.data_type),
                    "values": to_list(samples),
                    "texts": to_text_list(samples),
                }
            )
        groups.append(
            {
                "index": gi,
                "cycle_count": int(len(master)),
                "master": {"values": [float(x) for x in master.tolist()]},
                "channels": channels,
            }
        )
    mdf.close()

    expected = {"version": "4.10", "groups": groups}
    with open(path + ".expected.json", "w", encoding="utf-8") as f:
        json.dump(expected, f, indent=2)


def patch(src, dst, edits):
    """Copy src to dst and apply (offset, bytes) edits; optional truncation."""
    with open(src, "rb") as f:
        data = bytearray(f.read())
    truncate_to = None
    for off, val in edits:
        if off == "truncate":
            truncate_to = val
        else:
            data[off:off + len(val)] = val
    if truncate_to is not None:
        data = data[:truncate_to]
    with open(dst, "wb") as f:
        f.write(bytes(data))


def build_corrupt(good):
    # Not an MDF file at all -> MAGIC.
    with open(os.path.join(OUT, "not_mdf.bin"), "wb") as f:
        f.write(b"this is not an mdf file" + bytes(64))
    # Version number (uint16 at offset 28) set below 2.0 -> MAGIC (unsupported).
    patch(good, os.path.join(OUT, "old_version.mf4"),
          [(28, (100).to_bytes(2, "little"))])
    # Corrupt the HD block id (always at offset 64) -> BLOCK_ID.
    patch(good, os.path.join(OUT, "bad_hd.mf4"),
          [(64, b"##XX")])
    # Truncate mid-file -> LINK_RANGE / LENGTH.
    size = os.path.getsize(good)
    patch(good, os.path.join(OUT, "truncated.mf4"),
          [("truncate", size // 2)])


def main():
    if os.path.isdir(OUT):
        for f in os.listdir(OUT):
            if f.endswith((".mf4", ".mdf", ".json", ".bin")):
                os.remove(os.path.join(OUT, f))
    os.makedirs(OUT, exist_ok=True)

    dt = os.path.join(OUT, "sorted_dt_numeric.mf4")
    dz = os.path.join(OUT, "sorted_dz_numeric.mf4")
    mg = os.path.join(OUT, "multi_group.mf4")
    sc = os.path.join(OUT, "string_channel.mf4")

    en = os.path.join(OUT, "enum_conversion.mf4")
    ra = os.path.join(OUT, "rational.mf4")

    build_numeric(dt, NO_COMPRESSION)
    build_numeric(dz, TRANSPOSED_DEFLATE)
    build_multi_group(mg)
    build_string_channel(sc)
    build_enum(en)
    build_rational(ra)

    v3 = os.path.join(OUT, "v3_numeric.mdf")
    v3mg = os.path.join(OUT, "v3_multigroup.mdf")
    build_v3(v3)
    build_v3_multigroup(v3mg)

    for p in (dt, dz, mg, sc, en, ra, v3, v3mg):
        dump_expected(p)

    # Large fixture: no expected JSON (values follow a documented formula).
    build_large(os.path.join(OUT, "large_dz.mf4"))

    # CAN: DBC + canmatrix-decoded oracle (the MF4 CAN fixture is built in Scala).
    build_can(os.path.join(OUT, "test.dbc"), os.path.join(OUT, "can_oracle.json"))

    build_corrupt(dt)

    print("Fixtures written to", OUT)
    for f in sorted(os.listdir(OUT)):
        print("  ", f, os.path.getsize(os.path.join(OUT, f)), "bytes")


if __name__ == "__main__":
    main()
