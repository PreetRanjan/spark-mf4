"""spark-mf4 (v2): read ASAM MDF/MF4 measurement files into Spark via asammdf.

The heavy lifting is delegated to the mature ``asammdf`` library, so real-world
files (CANedge, Vector, ETAS, vendor variants) that a hand-written parser might
choke on are read reliably.

    from spark_mf4 import read_mf4
    df = read_mf4(spark, "/path/to/logs/")
"""
from .functions import read_mf4
from .reader import mf4_to_pandas, sanitize_columns

__all__ = ["read_mf4", "mf4_to_pandas", "sanitize_columns"]
__version__ = "2.0.0"
