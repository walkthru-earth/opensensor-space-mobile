#!/usr/bin/env python3
# /// script
# requires-python = ">=3.11"
# dependencies = []
# ///
"""Write the bundled offline country boundaries of the location picker from Natural Earth 10m.

    uv run tools/places/make_countries.py                                      # downloads the zip
    uv run tools/places/make_countries.py path/to/ne_10m_admin_0_countries.zip

Natural Earth (https://www.naturalearthdata.com) publishes Admin 0 Countries at 1:10m in the public
domain. This script keeps what `CountryIndex` needs and writes one GeoParquet file to

    ui/map/src/commonMain/composeResources/files/places/countries.parquet

One row per country, sorted by code, with two columns

    iso_a2  geometry

- `iso_a2` is the `ISO_A2_EH` column, the ISO 3166-1 alpha-2 code with Natural Earth's fixes for
  France, Norway, Kosovo (XK) and Taiwan. Rows without a two letter code (Somaliland, Northern
  Cyprus, the sovereign base areas and other disputed areas) and Antarctica are dropped, so a cell
  there gets no country.
- `geometry` is the WKB polygon, simplified with a 0.005 degree tolerance (keeping every island and
  ring valid) and snapped to a 1/2048 degree grid (about 50 m), so the doubles compress. A simplified
  border can sit up to about 500 m from the Natural Earth line, which is itself a 1:10m drawing.
  `CountryIndex` fills no country for a cell whose centre or corners touch two countries, so most
  border cells get none. A cell near a border can still get the neighbour. The app only fills an
  empty country, and the owner can edit it before Save.
- GZIP compression, because `:core:parquet` reads it on Android and iOS without ZSTD.

Natural Earth 5.1.1 writes 244 rows (238 codes) in about 1.36 MB. `CountryIndexTest` keeps the file
under 1,500,000 bytes. Requires `duckdb` with the spatial extension on PATH.
"""
from __future__ import annotations

import subprocess
import sys
import tempfile
import urllib.request
import zipfile
from pathlib import Path

SOURCE = "https://naciscdn.org/naturalearth/10m/cultural/ne_10m_admin_0_countries.zip"
SHP = "ne_10m_admin_0_countries.shp"
OUT = Path(__file__).resolve().parents[2] / "ui/map/src/commonMain/composeResources/files/places/countries.parquet"

SQL = """
INSTALL spatial;
LOAD spatial;
COPY (
  SELECT
    ISO_A2_EH AS iso_a2,
    ST_ReducePrecision(ST_SimplifyPreserveTopology(geom, 0.005), 1.0 / 2048) AS geometry
  FROM ST_Read('{shp}')
  WHERE ISO_A2_EH ~ '^[A-Z]{{2}}$' AND ISO_A2_EH <> 'AQ'
  ORDER BY iso_a2
) TO '{out}' (FORMAT PARQUET, COMPRESSION GZIP);
"""


def write(zip_path: Path) -> None:
    with tempfile.TemporaryDirectory() as tmp:
        with zipfile.ZipFile(zip_path) as z:
            z.extractall(tmp)
        shp = Path(tmp) / SHP
        subprocess.run(["duckdb", "-c", SQL.format(shp=quoted(shp), out=quoted(OUT))], check=True)


def quoted(path: Path) -> str:
    """The path inside a SQL string literal, with each single quote doubled."""
    return str(path).replace("'", "''")


def main() -> None:
    OUT.parent.mkdir(parents=True, exist_ok=True)
    if len(sys.argv) > 1:
        write(Path(sys.argv[1]).resolve())
    else:
        with tempfile.NamedTemporaryFile(suffix=".zip") as tmp:
            with urllib.request.urlopen(SOURCE) as r:  # noqa: S310, a fixed https URL
                tmp.write(r.read())
            tmp.flush()
            write(Path(tmp.name))
    print(f"{OUT.stat().st_size} bytes, {OUT}")


if __name__ == "__main__":
    main()
