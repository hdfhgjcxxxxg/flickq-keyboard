# FlickQ v2.38.0 bug check

## Update identity
- applicationId: `com.flickq.keyboard.v2192` (unchanged)
- versionCode: `64`
- versionName: `2.38.0`
- v2.37.1 (`versionCode 63`) can therefore be updated in-place when the signing key is compatible.

## Japanese conversion changes
- phrase beam search keeps exact + inflected lexemes and now also keeps penalized alternative segmentation even when a whole-word match exists
- common inflection expansion includes negative-past, polite-negative, conditional, volitional, and selected potential/causative forms
- fixed corpus model remains UTF-16 character 2..5-gram
- on-device dynamic context learning increased from max 4-gram to max 5-gram; older 1..3-history learned entries remain readable and new 4-history entries are learned incrementally
- pretrained LLM scores are exposed as candidate conditional sequence log-probabilities and blended into the hybrid ranker instead of simply replacing the first six candidates' order
- user frequency/recency + `AdaptiveNeuralRanker` are applied after pretrained scoring
- dynamic context correction is applied at the final stage

## Privacy / failure behavior
- all Japanese candidate scoring/inference runs locally on-device
- the pretrained model is downloaded during the Termux build and verified by pinned SHA-256
- if ONNX/tokenizer loading or inference fails, high-accuracy conversion falls back to local statistical + personal ranking

## Checks performed for this package
- all XML files parse successfully
- all JSON files parse successfully
- all shell scripts pass `bash -n`
- Python tools pass `py_compile`
- `FluencyJapaneseEngine.kt` + `AdaptiveNeuralRanker.kt` + `CorpusLanguageModel.kt` compile against Android/API-shape stubs
- `PretrainedJapaneseNeuralReranker.kt` compiles against ONNX Runtime/tokenizer API-shape stubs
- source smoke test confirms `へんかんがおわってる` includes `変換が終わってる`
- source smoke test confirms `おわってる` includes `終わってる`
- package ID/version and v2.38 hybrid-pipeline invariants were source-scanned

## Environment limitation
The current build container does not contain the Android SDK/Gradle dependency cache or the ~153 MB pinned ONNX asset, so the final Android `assembleDebug` is intentionally delegated to `AUTO.sh` / the Termux OneTap builder. The builder verifies the model before Gradle starts and refuses to hand a failed/invalid APK to the installer.
