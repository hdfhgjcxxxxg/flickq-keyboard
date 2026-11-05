#!/usr/bin/env bash
set -Eeuo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/app/src/main/assets/jp_naist_dictionary.tsv"
CACHE="${FLICKQ_DICTIONARY_CACHE:-$HOME/.cache/flickq-naist-jdic}"
RAW="$CACHE/naist-jdic.csv"
# Pinned jpreprocess/naist-jdic main commit observed for v2.38.1.
COMMIT="394af50de2da4a9c73b1bd04fab43e85bb6f03ff"
URL="https://raw.githubusercontent.com/jpreprocess/naist-jdic/${COMMIT}/naist-jdic.csv"
EXPECTED_GIT_BLOB_SHA1="6585ce3d0a920f2f4af314bfbdd869470f79e364"
MIN_RAW_BYTES=6000000
MIN_TSV_BYTES=1000000
mkdir -p "$CACHE" "$(dirname "$OUT")"

download() {
  local url="$1" out="$2" tmp="$2.part"
  rm -f "$tmp"
  curl -fL --retry 5 --retry-delay 3 --connect-timeout 20 "$url" -o "$tmp"
  mv -f "$tmp" "$out"
}

valid_blob() {
  local file="$1"
  [[ -s "$file" ]] || return 1
  [[ "$(wc -c < "$file")" -ge "$MIN_RAW_BYTES" ]] || return 1
  python - "$file" "$EXPECTED_GIT_BLOB_SHA1" <<'PY' >/dev/null
import hashlib, pathlib, sys
p=pathlib.Path(sys.argv[1]); expected=sys.argv[2]
data=p.read_bytes()
h=hashlib.sha1(); h.update(f"blob {len(data)}\0".encode("ascii")); h.update(data)
raise SystemExit(0 if h.hexdigest()==expected else 1)
PY
}

if ! valid_blob "$RAW"; then
  rm -f "$RAW"
  echo "[FlickQ] Downloading pinned NAIST-JDIC source (~7 MB)..."
  download "$URL" "$RAW"
fi
if ! valid_blob "$RAW"; then
  echo "[ERROR] NAIST-JDIC git blob SHA-1 mismatch"
  exit 1
fi

echo "[FlickQ] Building compact kana→kanji lexicon..."
python "$ROOT/tools/build_naist_lexicon.py" "$RAW" "$OUT"
[[ -s "$OUT" ]] || { echo "[ERROR] generated Japanese dictionary is missing"; exit 1; }
BYTES="$(wc -c < "$OUT")"
[[ "$BYTES" -ge "$MIN_TSV_BYTES" ]] || {
  echo "[ERROR] generated Japanese dictionary is unexpectedly small: $BYTES bytes"
  exit 1
}
LINES="$(wc -l < "$OUT")"
[[ "$LINES" -ge 20000 ]] || {
  echo "[ERROR] generated Japanese dictionary has too few readings: $LINES"
  exit 1
}
echo "[FlickQ] Large Japanese dictionary ready"
echo "  source_commit=$COMMIT"
echo "  source_blob_sha1=$EXPECTED_GIT_BLOB_SHA1"
echo "  generated_lines=$LINES"
echo "  generated_bytes=$BYTES"
