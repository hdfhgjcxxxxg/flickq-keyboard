# FlickQ Keyboard — Termux One Tap v2.38.2

Downloadフォルダへ `FlickQ-OneTap-Termux-v2.38.2.sh` を置き、Termuxで次の1行だけ実行します。

```bash
bash ~/storage/downloads/FlickQ-OneTap-Termux-v2.38.2.sh
```

OneTapは必要なJava / Gradle / Android SDKを準備し、固定版NAIST-JDICから大規模かな漢字辞書を生成し、2.1T-token日本語LMを準備した後、Termux native aapt2で `assembleDebug` を実行します。初回ビルドは辞書約7MBとニューラルモデル約153MBの取得が必要です。

出力:

- `~/storage/downloads/FlickQKeyboard-v2.38.2.apk`
- `~/storage/downloads/FlickQ-apk-verify.txt`
- 失敗時: `~/storage/downloads/FlickQ-build-error.txt`

`applicationId` は `com.flickq.keyboard.v2192` 固定、`versionCode` は66です。既存版と同じ署名鍵を使う場合は `adb install -r` で上書き更新できます。
