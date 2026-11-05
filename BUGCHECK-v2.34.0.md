# FlickQ Keyboard v2.34.0 — Fluency Rebuild / Bug Check

## Build identity

- applicationId: `com.flickq.keyboard.v2192` (unchanged)
- versionCode: `57`
- versionName: `2.34.0`
- expected APK: `FlickQKeyboard-v2.34.0.apk`

## Reference APK inspected

`Microsoft SwiftKey AI Keyboard 9.13.14.5`

SHA-256:
`12ef6899087614c25bb49d854023027aad7be5af4f789975b74f8f71771f02fd`

Observable components used as architectural reference:

- `libfluency-java-internal.so`
- Predictor / Tokenizer / InputMapper / KeyPressModel JNI interfaces
- Static + dynamic model interfaces, term/ngram counts and learning APIs
- Prediction result metadata: exact, close match, prefix, partial, verbatim,
  keypress-corrected, space-inferred, etc.
- bundled `fluency_params.json` Romaji settings, including node expansion,
  prefix candidate limit, multi-term search, correction rank, prefix rank,
  partial rank and stochastic tokenization controls.

The Japanese SwiftKey language pack itself is not bundled in the supplied APK;
`languagePacksGlobal.json` points to a separately delivered `ja_JP` model. That
proprietary model, SwiftKey dictionary, native library and code are NOT copied,
embedded or redistributed by FlickQ. The new engine is an independent
implementation of the observable architecture using FlickQ's own lexicon.

## Old Japanese conversion system removal

Removed source files:

- `JapaneseConverter.kt`
- `JapaneseContextPredictor.kt`
- `GoogleJapaneseConversionProvider.kt`

The Japanese conversion path no longer calls Google kana-to-kanji conversion or
Japanese web-search suggestions. `OnlineSuggestionProvider` remains for English
prediction only.

On first launch of v2.34.0, obsolete Japanese learning stores from the pre-Fluency
engine are cleared once so their rankings cannot leak into the new model:

- `flickq_conversion_learning`
- `flickq_japanese_context_prediction`

## New conversion engine

`FluencyJapaneseEngine.kt` now owns the Japanese pipeline:

1. reading normalization/tokenization
2. exact static lexicon candidates
3. exact user/dynamic model candidates
4. close-match correction with weighted kana edit distance
5. prefix and partial prediction
6. bounded multi-term beam search
7. katakana/verbatim fallback
8. unified ranking using candidate type, static prior, dynamic learning,
   context n-grams, frequency and recency
9. on-device learning from selected candidates and committed context
10. latest-input-first cancellation checks for expensive scans

Japanese kana modifier/dakuten/handakuten behavior was moved into the new engine
without changing its mappings.

## Runtime-style engine tests

The new engine was compiled with `kotlinc` against lightweight Android preference
stubs and the real FlickQ `jp_dictionary.tsv`. Tests passed for:

- `へんかん` -> `変換`
- `きょう` -> `今日`
- `すうぃふときー` -> `SwiftKey`
- typo correction `へんがん` -> `変換`
- multi-term `こうにゅうするほうほう` -> `購入する方法`
- repeated selection learning: `かみ` promotes `髪` to first place
- context learning: `今日は` promotes learned `雨`
- `つ` + dakuten -> `づ`
- `は` + handakuten -> `ぱ`
- `つ` + small-kana modifier -> `っ`
- one-time legacy-learning purge and migration marker

A discovered multi-term bug where raw kana segmentation could outrank a useful
correction was fixed; a multi-term result identical to the original reading is no
longer emitted as a conversion candidate.

## Regression/static checks

Passed:

- all project XML files parse successfully
- AndroidManifest parses successfully
- all Termux `.sh` files pass `bash -n`
- `applicationId` remains fixed
- versionCode/versionName are consistent
- no Kotlin source reference remains to the deleted Japanese conversion classes
- Japanese online/cloud conversion path is absent
- whole Kotlin source parse-oriented check reported no Kotlin parser/syntax
  diagnostics; unresolved Android/JSON symbols are expected without Android SDK
- `FlickKeyView.kt`, `KeySpec.kt`, `KeyboardLayouts.kt`, `KeyboardRootView.kt`,
  `Prefs.kt`, OTP service, user dictionary and English predictor files are byte-for-byte
  unchanged from v2.33.0

This preserves the existing Japanese flick layout, English QWERTY, OTP, vibration,
Backspace/cursor, candidate UI, theme and other unrelated behavior at source level.

## Gradle / APK build status in this environment

A real `./gradlew :app:assembleDebug` was attempted.

Result: **not built in this container**. The repository's local `gradlew` wrapper
reports `Gradle is not installed`, and this environment has no Android SDK/Gradle
installation. Therefore this report does NOT claim APK build success.

The Termux OneTap script installs/uses Gradle 8.9, Android SDK Platform 34 and the
Termux-native `aapt2`, runs `assembleDebug`, validates the APK ZIP structure,
package name, optional signature verification and SHA-256, then copies the APK to
Downloads. Any Gradle failure stops the script and writes a failure log instead of
claiming success.
