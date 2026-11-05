# FlickQ v2.38.1 — real large-corpus pretrained Japanese reranker

v2.38.1 adds a real pretrained transformer model to the Japanese conversion pipeline.
It does **not** fabricate a billion-word counter and does not claim that FlickQ's tiny
starter corpus itself contains a billion words.

## Model

- Base: `llm-jp/llm-jp-3-150m-instruct3` (Apache-2.0)
- Android representation: `onnx-community/llm-jp-3-150m-instruct3-ONNX`, INT8
- ONNX SHA-256: `12b5772a9f242607774d19f75e8395ab05ca33f6c7071303158ba4380dce7ad9`
- Model card reported total seen tokens: **2.1T tokens**
- Reported Japanese pretraining mixture includes:
  - Wikipedia 2.6B tokens
  - Common Crawl 762.8B tokens
  - WARP/PDF 237.3B tokens
  - WARP/HTML 2.7B tokens
  - Kaken 1.8B tokens

The Japanese portion alone therefore exceeds one trillion reported tokens, far beyond
one billion. "token" is the precise unit used by the upstream model card; FlickQ does
not relabel these as literal dictionary words.

## Runtime use

FlickQ still generates kana/kanji candidates with its local conversion lattice. The
pretrained transformer is a second-stage **offline candidate reranker**. Only the first
six high-accuracy candidates are scored in one batch on the background conversion
thread. Fast key handling never runs the transformer.

The user's composing/context text is processed locally with ONNX Runtime. It is not
sent to the model provider or to a network service. If the large model cannot load,
FlickQ falls back to the v2.36 local statistical + personal adaptive neural ranking.

## Build

`tools/prepare_pretrained_lm.sh` downloads the model/tokenizer and verifies the ONNX
SHA-256 before Gradle starts. The 153 MB model is cached under Termux's home directory
so subsequent OneTap builds do not redownload it. The source ZIP intentionally excludes
the huge binary; the OneTap builder fetches the pinned verified artifact.

## v2.38 integration

The ONNX pass now exposes candidate conditional log-probabilities to the hybrid ranker.
The fixed statistical model narrows candidates first; the pretrained score is then combined
with on-device personalization and a final dynamic context correction. This avoids treating
the pretrained rank as an all-or-nothing replacement for local evidence.
