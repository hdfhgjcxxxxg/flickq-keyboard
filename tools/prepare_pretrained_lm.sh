#!/usr/bin/env bash
set -Eeuo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/app/src/main/assets/neural"
CACHE="${FLICKQ_MODEL_CACHE:-$HOME/.cache/flickq-pretrained-lm}"
MODEL="$OUT/llm-jp-3-150m-instruct3-int8.onnx"
TOKENIZER="$OUT/tokenizer.json"
CACHE_MODEL="$CACHE/llm-jp-3-150m-instruct3-int8.onnx"
CACHE_TOKENIZER="$CACHE/tokenizer.json"
MODEL_URL="https://huggingface.co/onnx-community/llm-jp-3-150m-instruct3-ONNX/resolve/main/onnx/model_int8.onnx"
TOKENIZER_URL="https://huggingface.co/onnx-community/llm-jp-3-150m-instruct3-ONNX/resolve/main/tokenizer.json"
MODEL_SHA="12b5772a9f242607774d19f75e8395ab05ca33f6c7071303158ba4380dce7ad9"
mkdir -p "$OUT" "$CACHE"

download() {
  local url="$1" out="$2"
  local tmp="$out.part"
  rm -f "$tmp"
  curl -fL --retry 5 --retry-delay 3 --connect-timeout 20 "$url" -o "$tmp"
  mv -f "$tmp" "$out"
}

valid_model() {
  [[ -s "$1" ]] && [[ "$(sha256sum "$1" | awk '{print $1}')" == "$MODEL_SHA" ]]
}

if ! valid_model "$CACHE_MODEL"; then
  rm -f "$CACHE_MODEL"
  echo "[FlickQ] Downloading real pretrained LLM-jp INT8 ONNX (~153 MB)..."
  download "$MODEL_URL" "$CACHE_MODEL"
fi
ACTUAL="$(sha256sum "$CACHE_MODEL" | awk '{print $1}')"
[[ "$ACTUAL" == "$MODEL_SHA" ]] || {
  echo "[ERROR] pretrained model SHA-256 mismatch"
  echo "expected=$MODEL_SHA"
  echo "actual=$ACTUAL"
  rm -f "$CACHE_MODEL"
  exit 1
}

if [[ ! -s "$CACHE_TOKENIZER" ]] || [[ "$(wc -c < "$CACHE_TOKENIZER")" -lt 5000000 ]]; then
  rm -f "$CACHE_TOKENIZER"
  echo "[FlickQ] Downloading matching LLM-jp tokenizer (~6.4 MB)..."
  download "$TOKENIZER_URL" "$CACHE_TOKENIZER"
fi
[[ "$(wc -c < "$CACHE_TOKENIZER")" -ge 5000000 ]]
grep -q '"model"' "$CACHE_TOKENIZER"

# The OneTap source is recreated each run, but the 153 MB verified download is
# persistent. Hard-link when possible so repeated builds do not copy/redownload it.
rm -f "$MODEL" "$TOKENIZER"
ln "$CACHE_MODEL" "$MODEL" 2>/dev/null || cp -f "$CACHE_MODEL" "$MODEL"
ln "$CACHE_TOKENIZER" "$TOKENIZER" 2>/dev/null || cp -f "$CACHE_TOKENIZER" "$TOKENIZER"

echo "[FlickQ] Pretrained model ready"
echo "  model_sha256=$ACTUAL"
echo "  model_bytes=$(wc -c < "$MODEL")"
echo "  tokenizer_bytes=$(wc -c < "$TOKENIZER")"
