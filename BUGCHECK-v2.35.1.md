# FlickQ Keyboard v2.35.1 — Build-fix / regression check

## Build identity
- applicationId: `com.flickq.keyboard.v2192` (unchanged)
- versionCode: `59`
- versionName: `2.35.1`
- expected APK: `FlickQKeyboard-v2.35.1.apk`

## Fixed build failure from v2.35.0
The v2.35.0 source still had one stale call in `FlickQImeService.refresh()`:
`requestHighAccuracyJapaneseCandidates(...)`.
The old function had already been replaced by the new local Fluency worker path, so Kotlin
reported `Unresolved reference` during `compileDebugKotlin`.

v2.35.1 changes that final stale call to:
`requestFullLocalJapaneseCandidates(...)`.
A project-wide check confirms there are no remaining references to the removed old function.

## Main-thread conversion regression found during the fix
`safeJapaneseCandidates()` still called the complete high-accuracy lattice synchronously. Since
that helper can be reached from IME key handling/refresh code, it could reintroduce candidate lag.
It now uses `FluencyJapaneseEngine.fastCandidates()` only. Full typo correction and multi-term
search remain on `localConversionExecutor`, where the newest request cancels/replaces stale work.

## Checks performed
- old symbol `requestHighAccuracyJapaneseCandidates`: 0 references
- new `requestFullLocalJapaneseCandidates`: definition + active call sites present
- `applicationId`: unchanged (`com.flickq.keyboard.v2192`)
- versionCode/versionName: 59 / 2.35.1
- all project XML parsed successfully
- all `.sh` files and `gradlew` pass `bash -n`
- Gradle Kotlin DSL brace/basic identity checks pass
- Japanese conversion engine source is unchanged from v2.35.0; only IME integration/build version/docs changed
- OneTap payload is decoded after packaging and compared file-for-file against the source tree

## Full Android Gradle build status
This container does not have a usable Android SDK/Gradle dependency environment, so it cannot
truthfully claim a complete `assembleDebug` here. The actual Termux OneTap performs the Gradle
build on-device and stops with a saved log on any compile/build failure.
