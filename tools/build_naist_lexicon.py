#!/usr/bin/env python3
"""Convert pinned NAIST-JDIC MeCab CSV into FlickQ kana->surface TSV.

The input schema is the jpreprocess NAIST-JDIC schema:
surface,left_id,right_id,cost,pos1,pos2,pos3,pos4,conj_type,conj_form,base,reading,pronunciation,...
Only conversion-relevant fields are retained. Candidate order is derived from
MeCab cost (lower first) and capped to keep Android startup memory bounded.
"""
from __future__ import annotations

import csv
import sys
from collections import defaultdict
from pathlib import Path

MAX_READING_CHARS = 96
MAX_SURFACE_CHARS = 180
MAX_SURFACES = 8
SKIP_MAJOR_POS = {"記号", "フィラー"}


def kata_to_hira(text: str) -> str:
    out: list[str] = []
    for ch in text:
        code = ord(ch)
        if 0x30A1 <= code <= 0x30F6:
            out.append(chr(code - 0x60))
        else:
            out.append(ch)
    return "".join(out)


def valid_reading(text: str) -> bool:
    if not text or len(text) > MAX_READING_CHARS:
        return False
    for ch in text:
        code = ord(ch)
        if 0x3041 <= code <= 0x3096:  # hiragana incl. ゔ
            continue
        if ch in "ーゝゞ":
            continue
        return False
    return True


def valid_surface(text: str) -> bool:
    if not text or len(text) > MAX_SURFACE_CHARS:
        return False
    if any(ord(ch) < 0x20 for ch in text):
        return False
    # FlickQ TSV uses comma as its candidate separator.
    if "," in text or "\t" in text or "\n" in text or "\r" in text:
        return False
    return True


def main() -> int:
    if len(sys.argv) != 3:
        print("usage: build_naist_lexicon.py INPUT.csv OUTPUT.tsv", file=sys.stderr)
        return 2
    src = Path(sys.argv[1])
    dst = Path(sys.argv[2])
    if not src.is_file():
        raise SystemExit(f"input not found: {src}")

    # reading -> surface -> best (lowest) dictionary cost
    grouped: dict[str, dict[str, int]] = defaultdict(dict)
    source_rows = 0
    accepted_rows = 0

    with src.open("r", encoding="utf-8-sig", newline="") as fh:
        reader = csv.reader(fh)
        for row in reader:
            source_rows += 1
            if len(row) < 13:
                continue
            surface = row[0].strip()
            major_pos = row[4].strip()
            reading = kata_to_hira(row[11].strip())
            if major_pos in SKIP_MAJOR_POS or reading == "*":
                continue
            if not valid_reading(reading) or not valid_surface(surface):
                continue
            try:
                cost = int(row[3])
            except (ValueError, IndexError):
                cost = 10000
            prev = grouped[reading].get(surface)
            if prev is None or cost < prev:
                grouped[reading][surface] = cost
            accepted_rows += 1

    dst.parent.mkdir(parents=True, exist_ok=True)
    unique_surfaces = 0
    with dst.open("w", encoding="utf-8", newline="\n") as out:
        out.write("# FlickQ large Japanese lexicon generated from NAIST-JDIC\n")
        out.write("# reading<TAB>candidate1,candidate2,... (top 8 by source dictionary cost)\n")
        for reading in sorted(grouped):
            ranked = sorted(grouped[reading].items(), key=lambda item: (item[1], len(item[0]), item[0]))
            surfaces = [surface for surface, _ in ranked[:MAX_SURFACES]]
            if not surfaces:
                continue
            unique_surfaces += len(surfaces)
            out.write(reading)
            out.write("\t")
            out.write(",".join(surfaces))
            out.write("\n")

    print(f"source_rows={source_rows}")
    print(f"accepted_rows={accepted_rows}")
    print(f"unique_readings={len(grouped)}")
    print(f"retained_surfaces={unique_surfaces}")
    print(f"output_bytes={dst.stat().st_size}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
