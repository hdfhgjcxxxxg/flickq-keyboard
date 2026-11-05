# FlickQ Keyboard — TermuxだけでAPKを作る

この版は Android Studio / PC 不要です。

## 対応
- Termux: F-Droid版またはGitHub版推奨
- Android 11以降 / arm64推奨
- compileSdk 34 / targetSdk 34
- Java 17 bytecode（ビルドJDKはTermux OpenJDK 21）
- Gradle 8.9（セットアップ時に自動取得） / Android Gradle Plugin 8.7.3 / Kotlin 2.1.20

## 1. ZIPをDownloadへ保存してTermuxを開く

初回だけ:

```bash
termux-setup-storage
pkg install -y unzip
```

ZIPを展開（ファイル名は実際の名前に合わせる）:

```bash
cd ~
rm -rf FlickQKeyboard
mkdir FlickQKeyboard
unzip ~/storage/downloads/FlickQKeyboard-v2.38.2-HighAccuracy-Japanese-Termux.zip -d FlickQKeyboard
cd FlickQKeyboard
```

※ ZIPの中に `FlickQKeyboard/` フォルダがもう1段ある場合は、その中へ `cd` してください。

## 2. ビルド環境を自動セットアップ

```bash
bash termux/setup-termux.sh
```

Android SDKライセンスが表示された場合は内容を確認して同意してください。

## 3. APKを作る

```bash
bash termux/build-termux.sh
```

成功すると:

- `$HOME/FlickQKeyboard-debug.apk`
- ストレージ権限がある場合: `/storage/emulated/0/Download/FlickQKeyboard-debug.apk`

にAPKが生成されます。

## 4. インストール

```bash
bash termux/install-apk.sh
```

またはAndroidのファイルアプリから Download/FlickQKeyboard-debug.apk をタップします。

## 5. キーボードを有効化

インストール後:

1. FlickQ Keyboardを開く
2. 「キーボード設定を開く」
3. FlickQ KeyboardをON
4. 「入力方法を選択」からFlickQ Keyboardを選択

## 2回目以降

コードを変更した後はこれだけ:

```bash
cd ~/FlickQKeyboard
bash termux/build-termux.sh
```

## よくあるエラー

### `AAPT2 ... cannot execute` / `Daemon startup failed`
このプロジェクトはTermuxのARM版aapt2を指定するようにしてあります。確認:

```bash
which aapt2
```

`/data/data/com.termux/files/usr/bin/aapt2` と出ればOKです。

### `android.jar` がない

```bash
bash termux/setup-termux.sh
```

をもう一度実行してください。

### `Permission denied: ./gradlew`
このTermux版はGradle Wrapperを使いません。`termux/build-termux.sh` が `$HOME/.flickq-tools/gradle-8.9/` のGradleを直接起動するため、共有ストレージのnoexec問題を避けられます。

### メモリ不足
`gradle.properties` の `-Xmx` を小さくするか、他アプリを閉じて再実行してください。

## オンライン機能 / セキュリティ
日本語変換は端末内の `FluencyJapaneseEngine` で処理します。`INTERNET` 権限は英字オンライン候補等の既存オンライン機能のために残っています。パスワード等のセンシティブ欄ではオンライン候補と学習を停止します。認証コードは変換・学習・オンライン候補へ渡しません。
