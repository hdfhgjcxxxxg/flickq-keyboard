# FlickQ Keyboard v2.35.2 — Japanese conversion regression check

## Version
- applicationId: `com.flickq.keyboard.v2192`
- versionCode: `60`
- versionName: `2.35.2`
- expected APK: `FlickQKeyboard-v2.35.2.apk`

## Fixed in v2.35.2
The v2.35.1 clean-room Fluency engine used a compact lemma dictionary. Common colloquial inflections were not generated, so a phrase such as `へんかんがおわってる` could not create `変換が終わってる` and fell back to katakana/verbatim.

v2.35.2 adds a morphology index generated from dictionary lemmas and feeds those forms into both exact conversion and multi-term Beam Search. It also treats particles/function words as boundaries and suppresses shorter function-word splits when a longer lexical/inflected match exists.

## JVM engine tests actually executed
All of the following were required to be candidate #1 and passed:

- `へんかんがおわってる` -> `変換が終わってる`
- `おわってる` -> `終わってる`
- `へんかんがおわった` -> `変換が終わった`
- `へんかんがおわっている` -> `変換が終わっている`
- `きょうはへんかんがおわってる` -> `今日は変換が終わってる`
- `へんかんができてる` -> `変換が出来てる`
- `へんかんをしてる` -> `変換をしてる`
- `いってる` -> `行ってる`
- `かってる` -> `買ってる`
- `たべてる` -> `食べてる`
- `ねてる` -> `寝てる`
- `みてる` -> `見てる`
- `きてる` -> `来てる`
- `おわらない` -> `終わらない`
- `たべない` -> `食べない`
- `いきます` -> `行きます`

`FluencyJapaneseEngine.kt` was compiled with kotlinc 1.9.0 against small Android/JSON stubs for syntax and JVM behavior testing. The actual production source file was used for the test.

## Static checks
- all `*.sh`: `bash -n`
- AndroidManifest/XML: XML parser
- fixed applicationId/versionCode/versionName assertions
- no stale v2.35.1 active build references except historical notes
- Japanese layout/input files were not modified for this fix

## Limitation
The current container does not include the Android SDK/Gradle toolchain, so a full Android `assembleDebug` cannot be honestly claimed here. The Termux OneTap script performs the real Gradle build and APK verification on-device.
