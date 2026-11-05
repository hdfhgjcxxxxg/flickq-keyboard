# FlickQ v2.37.0 bug check

## Scope

v2.37.0 keeps `applicationId = com.flickq.keyboard.v2192` and increments only the
update version to `versionCode = 62`, `versionName = 2.37.0`.

The Japanese flick layout, dakuten/handakuten gestures, English QWERTY, OTP,
Smart Enter, backspace, cursor drag, candidate UI, haptics and theme code were not
rewritten for this change. The change is limited to high-accuracy Japanese candidate
ranking, build dependencies/model preparation, version strings and documentation.

## Real pretrained model

The Termux/CI build now requires the pinned INT8 ONNX model from
`onnx-community/llm-jp-3-150m-instruct3-ONNX` and matching `tokenizer.json`.
`tools/prepare_pretrained_lm.sh` verifies the ONNX SHA-256 before Gradle runs.
The app Gradle `preBuild` verification checks the same pinned hash, so an APK cannot be
built as v2.37.0 while silently omitting or replacing the model.

Upstream reports 2.1T total seen tokens for LLM-jp 3. The model is used only as an
offline second-stage reranker for the first six high-accuracy FlickQ conversion
candidates. The fast/UI conversion path never performs transformer inference.

## Static/regression checks run in this environment

- all shell scripts: `bash -n` passed
- all Android XML files: parsed successfully
- new `PretrainedJapaneseNeuralReranker.kt`: compiled with API-shape stubs for Android,
  ONNX Runtime and Hugging Face Tokenizers
- merged-decoder `use_cache_branch` is supplied as an ONNX BOOL tensor with shape `[1]`
  (not a scalar), matching the exported merged decoder contract; the ByteBuffer BOOL
  construction was recompiled against the ONNX Runtime Java API shape
- existing Japanese conversion engine compiled with the pretrained reranker stubbed
  and the v2.35.2/v2.36 regression suite passed, including:
  - `へんかん -> 変換`
  - `へんがん -> 変換`
  - `きょう -> 今日`
  - `おわってる -> 終わってる`
  - `へんかんがおわってる -> 変換が終わってる`
  - `きょうはへんかんがおわってる -> 今日は変換が終わってる`
  - `こうにゅうするほうほう -> 購入する方法`
  - explicit candidate learning still moves `髪` to rank 1 for `かみ`
- legacy `applicationId` remains fixed at `com.flickq.keyboard.v2192`
- `versionCode` is 62
- no large model binary is mislabeled as bundled in the source ZIP; OneTap fetches and
  verifies it before the actual APK build

## What could not be executed here

This container does not have the Android SDK/Gradle toolchain and cannot fetch the
153 MB Hugging Face ONNX artifact into the container. Therefore a full
`assembleDebug` and real ONNX inference were **not** claimed as successful here.
The OneTap script performs both the verified model download and the Android build on
Termux. Build failure remains fail-closed: no broken APK is handed to the installer.
