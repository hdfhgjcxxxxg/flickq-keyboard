#!/usr/bin/env python3
"""Build FlickQ's fixed-memory hashed Japanese character n-gram model.

This trainer is streaming: memory depends on --bucket-bits, not corpus size. It
can therefore process very large corpora (including 1B+ units) given sufficient
CPU/time/storage bandwidth. The generated model records the *actual* number of
UTF-16 units and lines processed; FlickQ does not fake a corpus-size claim.
"""
from __future__ import annotations
import argparse, bz2, gzip, lzma, os, struct, sys, unicodedata
from array import array
from pathlib import Path

MAGIC = b"FQLM1\0\0\0"
VERSION = 1
FNV_OFFSET = 0x811C9DC5
FNV_PRIME = 0x01000193


def iter_files(paths):
    for raw in paths:
        p = Path(raw)
        if p.is_dir():
            for child in sorted(p.rglob("*")):
                if child.is_file() and child.suffix.lower() in {".txt", ".text", ".gz", ".bz2", ".xz"}:
                    yield child
        elif p.is_file():
            yield p


def open_text(path: Path):
    suffix = path.suffix.lower()
    if suffix == ".gz": return gzip.open(path, "rt", encoding="utf-8", errors="ignore")
    if suffix == ".bz2": return bz2.open(path, "rt", encoding="utf-8", errors="ignore")
    if suffix == ".xz": return lzma.open(path, "rt", encoding="utf-8", errors="ignore")
    return open(path, "rt", encoding="utf-8", errors="ignore", buffering=1024*1024)


def normalize(text: str) -> str:
    text = unicodedata.normalize("NFKC", text)
    out, prev_space = [], False
    for ch in text:
        if ch.isspace():
            if not prev_space: out.append(" ")
            prev_space = True
        elif unicodedata.category(ch) != "Cc":
            out.append(ch); prev_space = False
    return "".join(out).strip()


def utf16_units(text: str):
    raw = text.encode("utf-16le", "surrogatepass")
    return [raw[i] | (raw[i+1] << 8) for i in range(0, len(raw), 2)]


def hash_units(units, start, end):
    h = FNV_OFFSET
    for i in range(start, end):
        code = units[i]
        h = ((h ^ (code & 0xff)) * FNV_PRIME) & 0xffffffff
        h = ((h ^ ((code >> 8) & 0xff)) * FNV_PRIME) & 0xffffffff
    return h


def add_line(line, tables, totals, mask, min_n, max_n):
    units = utf16_units(normalize(line))
    for end in range(len(units)):
        for n in range(min_n, max_n + 1):
            start = end - n + 1
            if start < 0: continue
            idx = n - min_n
            bucket = hash_units(units, start, end + 1) & mask
            old = tables[idx][bucket]
            if old != 0xffffffff:
                tables[idx][bucket] = old + 1
            totals[idx] += 1
    return len(units)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("inputs", nargs="+", help="UTF-8 text files/directories; .gz/.bz2/.xz supported")
    ap.add_argument("-o", "--output", required=True)
    ap.add_argument("--bucket-bits", type=int, default=17, choices=range(8, 21))
    ap.add_argument("--min-order", type=int, default=2)
    ap.add_argument("--max-order", type=int, default=5)
    ap.add_argument("--max-units", type=int, default=0, help="0=no limit; useful for smoke tests")
    args = ap.parse_args()
    if not (1 <= args.min_order <= args.max_order <= 6): ap.error("orders must satisfy 1<=min<=max<=6")
    buckets = 1 << args.bucket_bits
    tables = [array("I", [0]) * buckets for _ in range(args.max_order - args.min_order + 1)]
    totals = [0] * len(tables)
    units_total = lines_total = 0
    files = list(iter_files(args.inputs))
    if not files: raise SystemExit("No corpus files found")
    for path in files:
        print(f"[corpus] {path}", file=sys.stderr)
        with open_text(path) as f:
            for line in f:
                units_total += add_line(line, tables, totals, buckets - 1, args.min_order, args.max_order)
                lines_total += 1
                if args.max_units and units_total >= args.max_units: break
        if args.max_units and units_total >= args.max_units: break
    out = Path(args.output); out.parent.mkdir(parents=True, exist_ok=True)
    with open(out, "wb") as f:
        f.write(MAGIC)
        f.write(struct.pack(">iiiiqq", VERSION, args.bucket_bits, args.min_order, args.max_order, units_total, lines_total))
        for total, table in zip(totals, tables):
            f.write(struct.pack(">q", total))
            # DataInputStream is big endian. array bytes are native endian on Android/Linux/most PCs.
            for value in table:
                f.write(struct.pack(">I", value))
    print(f"output={out}")
    print(f"training_utf16_units={units_total}")
    print(f"training_lines={lines_total}")
    print(f"buckets={buckets} orders={args.min_order}-{args.max_order}")

if __name__ == "__main__": main()
