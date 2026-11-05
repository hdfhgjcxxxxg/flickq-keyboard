# FlickQ Keyboard v2.32.3 — bug check

Base: `FlickQKeyboard-v2.32.2-EnglishOnlySmartEnter-Termux.zip`

Identity/update:
- applicationId: `com.flickq.keyboard.v2192` (unchanged)
- versionCode: 55 (v2.32.2 was 54)
- versionName: 2.32.3

## Fixed in this pass

1. OTP field false positives
   - phone input: hard deny
   - ordinary number/password: no empty-field fallback
   - broad `verify` / `verification` / `passcode` / generic `security code`: not sufficient
   - explicit OTP wording or mirrored `smsOTPCode`, `emailOTPCode`, `2faAppOTPCode`-style hints required
2. Local Japanese full-conversion backlog
   - previous Future canceled
   - canceled queued work purged
   - queue capacity limited to one with discard-oldest policy
   - expensive typo/phrase loops cooperatively stop on thread interruption
   - generation guard retained before UI update
3. English smart Enter
   - SEARCH / GO / SEND / DONE / NEXT / PREVIOUS
   - custom `actionId` via `performEditorAction(actionId)`
   - custom `actionLabel` display
   - `IME_FLAG_NO_ENTER_ACTION` and multiline => normal newline
   - Japanese action path kept separate with legacy behavior
4. Notification-listener settings state
   - MainActivity re-reads state in `onResume()` and rebuilds only when it changed
5. Extra build/update issues found during re-check
   - `termux/install-apk.sh` corrected to the fixed applicationId/component
   - installer default APK lookup corrected for v2.32.3/debug outputs
   - Termux native `android-tools` used for adb; Google x86 platform-tools no longer requested by setup helper
   - `apksigner` is optional in helper setup, matching OneTap behavior
   - stale Termux docs corrected

## Checks executed in this environment

PASS:
- all resource XML + AndroidManifest XML parse
- manifest contains IME service + notification-listener service and required bind permissions
- Gradle identity invariant (`applicationId`, versionCode 55)
- all Termux `.sh` files pass `bash -n`
- pure Kotlin layout files compile with `kotlinc`
- layout assertions: Japanese numeric row, あ↑う, か↑く, さ↑す, わ←を, や↑ゆ, や↓よ, no や up-left hint, 小↑dakuten, 小→handakuten, Backspace←delete-all, English q-p↑1-0, English action key, symbols and emoji
- OTP notification extraction cases: 4–8 digits, 123 456 / 123-456 normalization, noisy email rejection, year rejection
- OTP field classifier cases: phone hard deny, ordinary number/password deny, `Verify password` deny, generic credit-card `Security code` deny, explicit verification/one-time/AndroidX OTP hints allow
- candidate expand icon is bold V vector, rotates 180° while expanded, resets when candidates empty
- haptic setting remains 1–100 with default 35 and amplitude/duration fallback
- Japanese layouts, FlickKeyView hit detection, candidate UI, English predictor, Prefs, and user dictionary are byte-for-byte unchanged from v2.32.2
- changed Kotlin files were passed through Kotlin compiler parsing; no parser/syntax diagnostics were detected before expected unresolved Android-SDK references
- update scripts use `adb install -r` and fixed package/component IDs

Not runnable in this container:
- Full Android Gradle build / APK generation: this execution environment does not contain Gradle 8.9 or Android SDK 34, and outbound DNS/download access from the container is unavailable. Therefore this report does **not** claim a successful Gradle/APK build here.
- Physical-device runtime tests (IME focus changes, actual notification permission round-trip, rotation, app-specific EditorInfo behavior) require Android/Termux or an emulator.

The OneTap package is designed to fetch the required Gradle/SDK inside Termux and run `assembleDebug`, then validate the APK ZIP entries, package name, optional signature, SHA-256, and copy result before install.
