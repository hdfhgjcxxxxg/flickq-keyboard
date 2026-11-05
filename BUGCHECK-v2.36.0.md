# FlickQ Keyboard v2.36.0 — bugcheck

- applicationId: `com.flickq.keyboard.v2192`
- versionCode: `61`
- versionName: `2.36.0`
- expected APK: `FlickQKeyboard-v2.36.0.apk`

## 新規実装

- `CorpusLanguageModel.kt`: FQLM1 loader + contextual hashed 2〜5-gram scoring
- `AdaptiveNeuralRanker.kt`: 32→16→1 MLP + pairwise online learning + private-file persistence
- `tools/train_corpus_lm.py`: fixed-memory streaming model trainer
- `app/src/main/assets/jp_corpus_lm_v1.bin`: starter statistical model
- explicit Japanese candidate selection now supplies displayed alternatives to the neural learner
- reset Japanese learning resets both dynamic statistics and neural weights

## 実施した検査

- new Kotlin classes: `kotlinc` compile OK with Android API stubs
- full `FluencyJapaneseEngine.kt` core: `kotlinc` compile OK with API/prefs stubs
- Corpus model load/score test: OK
- neural pairwise-learning test: preference margin increased after learning
- engine regression test: representative conversion cases remain #1 including `へんかんがおわってる -> 変換が終わってる`
- neural-specific engine test: repeated `かみ -> 髪` selection can move `髪` to #1 even when dynamic-list persistence is stubbed out
- XML parse / shell `bash -n` / package + version checks are performed again before packaging

## Build limitation

The execution container does not include a complete Android SDK/Gradle installation. Therefore a real Android `assembleDebug` is attempted only if the required toolchain is available; otherwise this document must not claim APK build success. The Termux OneTap installs/uses the Android toolchain and performs the real APK build on-device.
