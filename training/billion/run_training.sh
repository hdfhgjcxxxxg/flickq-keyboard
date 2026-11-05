#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
python3 -m pip install --target "$PWD/deps" -r requirements.txt
export PYTHONPATH="$PWD/deps${PYTHONPATH:+:$PYTHONPATH}"
g++ -O3 -shared -fPIC -std=c++17 ngram.cpp -o ngram.so
REV=af9c13333eb981300149d5ca60a8e9d659b276b9
# About 10 GB of source data. A fresh run also needs space for temporary tables.
# The trainer verifies both source SHA-256 digests before processing them.
for FILE in 000_00000.parquet 000_00001.parquet; do
 if [[ ! -f "$FILE" ]]; then
  curl -fL --retry 3 "https://huggingface.co/datasets/HuggingFaceFW/fineweb-2/resolve/$REV/data/jpn_Jpan/train/$FILE" -o "$FILE.part"
  mv "$FILE.part" "$FILE"
 fi
done
python3 test_native.py
python3 train.py
python3 evaluate.py
