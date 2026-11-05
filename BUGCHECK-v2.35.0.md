# FlickQ Keyboard v2.35.0 — Probabilistic Fluency / Bug Check

## Build identity
- applicationId: `com.flickq.keyboard.v2192` (unchanged)
- versionCode: `58`
- versionName: `2.35.0`
- expected APK: `FlickQKeyboard-v2.35.0.apk`

## Conversion engine replacement
The Japanese conversion path is the clean-room `FluencyJapaneseEngine` only. Legacy
`JapaneseConverter`, `JapaneseContextPredictor`, and `GoogleJapaneseConversionProvider`
are not referenced by the app. SwiftKey proprietary native libraries and Japanese
language-pack data are not bundled or redistributed.

The v2.35 engine uses probabilistic/log-score combination of:
- static language-model prior
- dynamic per-reading user learning
- global dynamic term frequency / recency
- up to 4-gram context model with backoff
- exact / close-match / prefix / partial / multi-term / katakana / verbatim candidate families
- input correction lattice including replacement, swap, inferred spaces and kana-key relationships

Parameters observed in the supplied SwiftKey APK that are mirrored where applicable include:
`node-expansion-limit=15`, `prefix-candidate-limit=50000`, `multi-term-leniency=45`,
`exact-match-threshold=0.1`, `num-exact-match-limit=3`, `partial-probability=0.1`,
`partial-skip-probability=0.001`, `max-correction-rank=1`, `max-multi-term-rank=10`,
`max-prefix-rank=3`, `max-partial-rank=50`, `replace-probability=3e-6`,
`anykey-probability=3e-5`, `swap-probability=4.1e-6`, `infer-space-probability=0.0006`,
`dynamic language weighting=0.33`, and `verbatim-probability=2e-7`.

## Migration
On first construction of the new engine, obsolete stores from the legacy converter,
legacy Japanese context predictor, and v2.34 Fluency dynamic model are cleared once.
The user dictionary is retained. A marker in the v2 dynamic store prevents repeated purge.

## Checks performed in the development container
- Engine sources compiled with local Kotlin compiler and Android/test stubs.
- Representative conversions passed:
  - `へんかん -> 変換`
  - `へんがん -> 変換`
  - `きょう -> 今日`
  - `すうぃふときー -> SwiftKey`
  - `こうにゅうするほうほう -> 購入する方法`
  - `りょうほうのさいず -> 両方のサイズ`
  - `せっていできて -> 設定できて`
- Full bundled TSV sweep: 295 entries, 0 missing expected candidates. 292/295 were the first candidate; the three non-first cases are duplicate-reading dictionary entries (`から`, `した`).
- Multi-term checks passed for 今日予定 / 明日予定 / 設定方法 / 購入方法 / 両方サイズ.
- Dynamic learning check: repeated selection moved `髪` to rank 1 for `かみ`.
- Context learning check: repeated `今日は -> 雨` learned `雨` as next candidate.
- Kana modifier checks passed: `つ -> づ`, `は -> ぱ`, `つ -> っ`.
- Migration check passed and old learning stores are not purged repeatedly.
- Japanese/English layout assertions passed, including あ↑う / か↑く / さ↑す / や↑ゆ / や↓よ / わ←を / 小↑濁点 / 小→半濁点 / q-p↑1-0 / Backspace←全文削除.
- All project XML files parsed successfully.
- All shell scripts and Gradle launcher passed `bash -n`.
- `applicationId`, versionCode/versionName, and removal of legacy converter references were checked mechanically.

## Full Android Gradle build status
A complete Android APK build could not be run in this container because Gradle and the
Android SDK are not installed, and external dependency downloads fail due to DNS/network
resolution being unavailable. Therefore this report does **not** claim an APK build success.
The Termux OneTap flow performs the actual Gradle/SDK setup and `assembleDebug` on-device and
fails visibly with a saved log if the build does not complete.
