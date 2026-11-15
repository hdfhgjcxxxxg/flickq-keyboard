#!/data/data/com.termux/files/usr/bin/bash
set -Eeuo pipefail

APP_NAME="FlickQ Keyboard 2.46.0"
PACKAGE_NAME="com.flickq.keyboard.v2192"
IME_ID="com.flickq.keyboard.v2192/com.flickq.keyboard.FlickQImeService"
PROJECT_DIR="$(cd "$(dirname "$0")" && pwd)"
SDK_ROOT="${ANDROID_SDK_ROOT:-$HOME/android-sdk}"
TOOL_ROOT="$HOME/.flickq-tools"
GRADLE_VERSION="8.9"
GRADLE_HOME="$TOOL_ROOT/gradle-$GRADLE_VERSION"
CMDLINE_REV="15859902"
CMDLINE_ZIP="commandlinetools-linux-${CMDLINE_REV}_latest.zip"
CMDLINE_URL="https://dl.google.com/android/repository/${CMDLINE_ZIP}"
CMDLINE_SHA256="4e4c464f145a7512b57d088ac6c278c03c9eea610886b35a5e0804e74eedf583"
DOWNLOAD_DIR="/storage/emulated/0/Download"
TERMUX_DOWNLOAD_LINK="$HOME/storage/downloads"
LOG_FILE="$HOME/FlickQ-build.log"
APK_NAME="FlickQKeyboard-v2.46.0.apk"
VERIFY_FILE="$HOME/FlickQ-apk-verify.txt"

exec > >(tee "$LOG_FILE") 2>&1

step() { printf '\n\033[1;36m[%s]\033[0m %s\n' "$1" "$2"; }
ok()   { printf '\033[1;32m✓ %s\033[0m\n' "$1"; }
warn() { printf '\033[1;33m! %s\033[0m\n' "$1"; }

copy_error_log() {
  if [[ -d "$DOWNLOAD_DIR" && -w "$DOWNLOAD_DIR" ]]; then
    cp -f "$LOG_FILE" "$DOWNLOAD_DIR/FlickQ-build-error.txt" 2>/dev/null || true
    [[ -f "$VERIFY_FILE" ]] && cp -f "$VERIFY_FILE" "$DOWNLOAD_DIR/FlickQ-apk-verify.txt" 2>/dev/null || true
  fi
}

on_error() {
  local line="$1"
  printf '\n\033[1;31mBUILD / APK CHECK FAILED\033[0m (line %s)\n' "$line"
  copy_error_log
  echo "ログ: $LOG_FILE"
  [[ -f "$DOWNLOAD_DIR/FlickQ-build-error.txt" ]] && echo "Download: $DOWNLOAD_DIR/FlickQ-build-error.txt"
  [[ -f "$DOWNLOAD_DIR/FlickQ-apk-verify.txt" ]] && echo "検証結果: $DOWNLOAD_DIR/FlickQ-apk-verify.txt"
  echo
  echo "---- エラー原因の抜粋 ----"
  grep -E '(^e: | error: |^error: |FAILURE:|What went wrong:|Caused by:)' "$LOG_FILE" 2>/dev/null | tail -n 40 || true
  echo "--------------------------"
  echo "壊れたAPKはインストーラーへ渡しません。"
}
trap 'on_error $LINENO' ERR

if [[ "${PREFIX:-}" != "/data/data/com.termux/files/usr" ]]; then
  echo "[ERROR] Termuxアプリ内で実行してください。"
  exit 1
fi

printf '\n========================================\n'
printf '  FlickQ Keyboard — ONE TAP BUILDER v2.44.1 CONVERSION ACCURACY 2 + LANDSCAPE\n'
printf '========================================\n'
printf 'Android 16対応。APKは /storage/emulated/0/Download へ直接保存し、保存後にサイズとSHA-256を再確認します。\n'

step "1/11" "AndroidのDownloadフォルダへの書き込みを確認"
# Android 16 / Nothing OS では termux-setup-storage が権限UI待ちで止まることがある。
# OneTap自体を ~/storage/downloads から実行できている場合は、既存リンクを最優先で使う。
if [[ -d "$TERMUX_DOWNLOAD_LINK" && -w "$TERMUX_DOWNLOAD_LINK" ]]; then
  DOWNLOAD_DIR="$TERMUX_DOWNLOAD_LINK"
  ok "TermuxのDownloadリンクを使用: $DOWNLOAD_DIR"
elif [[ -d "$DOWNLOAD_DIR" && -w "$DOWNLOAD_DIR" ]]; then
  ok "実Downloadフォルダへ直接保存可能: $DOWNLOAD_DIR"
else
  warn "Downloadへの書き込み権限をまだ確認できません。最大5秒だけストレージ設定を試します。"
  if command -v timeout >/dev/null 2>&1; then
    timeout 5s termux-setup-storage >/dev/null 2>&1 || true
  else
    termux-setup-storage >/dev/null 2>&1 &
    STORAGE_PID=$!
    sleep 3
    kill "$STORAGE_PID" >/dev/null 2>&1 || true
    wait "$STORAGE_PID" >/dev/null 2>&1 || true
  fi
  sleep 1

  if [[ -d "$TERMUX_DOWNLOAD_LINK" && -w "$TERMUX_DOWNLOAD_LINK" ]]; then
    DOWNLOAD_DIR="$TERMUX_DOWNLOAD_LINK"
    ok "TermuxのDownloadリンクを使用: $DOWNLOAD_DIR"
  elif [[ -d "/storage/emulated/0/Download" && -w "/storage/emulated/0/Download" ]]; then
    DOWNLOAD_DIR="/storage/emulated/0/Download"
    ok "実Downloadフォルダへ直接保存可能: $DOWNLOAD_DIR"
  else
    DOWNLOAD_DIR="$HOME"
    warn "外部Downloadへ書けないため、今回はTermuxホームへ保存します。"
    warn "Android設定 > アプリ > Termux > 権限 でファイル/写真へのアクセスを許可してください。"
  fi
fi

step "2/11" "Termuxの必要パッケージを導入"
pkg update -y
# v1.2で失敗した zipalign は要求しない。AGPのdebug signingを使う。
pkg install -y openjdk-21 curl wget unzip zip git python aapt2 android-tools
# apksignerは検証専用。ミラーに無ければビルド自体は継続する。
if ! command -v apksigner >/dev/null 2>&1; then
  pkg install -y apksigner >/dev/null 2>&1 || true
fi
export JAVA_HOME="$PREFIX/lib/jvm/java-21-openjdk"
export PATH="$JAVA_HOME/bin:$PATH"
for c in java keytool aapt2 adb unzip sha256sum; do
  command -v "$c" >/dev/null 2>&1 || { echo "[ERROR] $c が見つかりません"; exit 1; }
done
if command -v apksigner >/dev/null 2>&1; then
  ok "Java / aapt2 / adb / apksigner を準備"
else
  warn "apksignerはこのミラーにありません。署名検証だけ省略し、Gradleの署名済みAPKを使います。"
fi

mkdir -p "$TOOL_ROOT" "$HOME/.cache/flickq-auto"

step "3/11" "Gradle $GRADLE_VERSION を確認"
if [[ ! -x "$GRADLE_HOME/bin/gradle" ]]; then
  GZIP="$HOME/.cache/flickq-auto/gradle-${GRADLE_VERSION}-bin.zip"
  curl -fL --retry 3 --retry-delay 2 \
    "https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip" -o "$GZIP"
  rm -rf "$GRADLE_HOME"
  unzip -q "$GZIP" -d "$TOOL_ROOT"
fi
ok "Gradle $GRADLE_VERSION"

step "4/11" "Android SDK Command-line Toolsを確認"
mkdir -p "$SDK_ROOT/cmdline-tools"
if [[ ! -x "$SDK_ROOT/cmdline-tools/latest/bin/sdkmanager" ]]; then
  TMP="$HOME/.cache/flickq-auto/cmdline"
  rm -rf "$TMP"
  mkdir -p "$TMP/unpack"
  ZIPFILE="$TMP/$CMDLINE_ZIP"
  curl -fL --retry 3 --retry-delay 2 "$CMDLINE_URL" -o "$ZIPFILE"
  GOT_SHA="$(sha256sum "$ZIPFILE" | awk '{print $1}')"
  if [[ "$GOT_SHA" != "$CMDLINE_SHA256" ]]; then
    echo "[ERROR] Android SDK ToolsのSHA-256が一致しません。"
    echo "expected: $CMDLINE_SHA256"
    echo "actual:   $GOT_SHA"
    exit 1
  fi
  unzip -q "$ZIPFILE" -d "$TMP/unpack"
  rm -rf "$SDK_ROOT/cmdline-tools/latest"
  mkdir -p "$SDK_ROOT/cmdline-tools/latest"
  cp -a "$TMP/unpack/cmdline-tools/." "$SDK_ROOT/cmdline-tools/latest/"
fi
ok "Android Command-line Tools"

export ANDROID_HOME="$SDK_ROOT"
export ANDROID_SDK_ROOT="$SDK_ROOT"
export PATH="$GRADLE_HOME/bin:$JAVA_HOME/bin:$SDK_ROOT/cmdline-tools/latest/bin:$PATH"

step "5/11" "Android SDK 34とTermux native aapt2を準備"
yes | sdkmanager --licenses >/dev/null 2>&1 || true
sdkmanager "platforms;android-34" "build-tools;34.0.0" >/dev/null
[[ -f "$SDK_ROOT/platforms/android-34/android.jar" ]]
printf 'sdk.dir=%s\n' "$SDK_ROOT" > "$PROJECT_DIR/local.properties"
mkdir -p "$HOME/.gradle"
GP="$HOME/.gradle/gradle.properties"
touch "$GP"
if grep -q '^android\.aapt2FromMavenOverride=' "$GP"; then
  sed -i "s#^android.aapt2FromMavenOverride=.*#android.aapt2FromMavenOverride=$PREFIX/bin/aapt2#" "$GP"
else
  printf '\n# FlickQ Termux native ARM aapt2\nandroid.aapt2FromMavenOverride=%s/bin/aapt2\n' "$PREFIX" >> "$GP"
fi
ok "SDK Platform 34 + Build Tools metadata + native aapt2"

step "6/11" "Gradle/Kotlin DSL設定を事前検証"
cd "$PROJECT_DIR"
"$GRADLE_HOME/bin/gradle" --no-daemon --console=plain --stacktrace \
  -Pandroid.aapt2FromMavenOverride="$PREFIX/bin/aapt2" \
  help >/dev/null
ok "build.gradle.kts / plugins / dependency metadata の設定読み込みOK"

step "7/11" "長い単語対応の大規模かな漢字辞書を準備"
bash "$PROJECT_DIR/tools/prepare_large_dictionary.sh"
LARGE_DICTIONARY="$PROJECT_DIR/app/src/main/assets/jp_naist_dictionary.tsv"
[[ -s "$LARGE_DICTIONARY" ]] || { echo "[ERROR] large Japanese dictionary is missing"; exit 1; }
ok "NAIST-JDIC由来の大規模オフライン辞書"

step "8/11" "2.1T-token事前学習済み日本語LLMを準備"
bash "$PROJECT_DIR/tools/prepare_pretrained_lm.sh"
MODEL_ASSET="$PROJECT_DIR/app/src/main/assets/neural/llm-jp-3-150m-instruct3-int8.onnx"
TOKENIZER_ASSET="$PROJECT_DIR/app/src/main/assets/neural/tokenizer.json"
[[ -s "$MODEL_ASSET" ]] || { echo "[ERROR] pretrained ONNX model is missing"; exit 1; }
[[ -s "$TOKENIZER_ASSET" ]] || { echo "[ERROR] pretrained tokenizer is missing"; exit 1; }
ok "LLM-jp 3 150M INT8 + tokenizer（完全オフライン推論用）"

step "9/11" "署名済みDebug APKをGradleで生成"
cd "$PROJECT_DIR"
if [[ -s "$PROJECT_DIR/signing/flickq.keystore" && -s "$PROJECT_DIR/keystore.properties" ]]; then
  ok "統一署名キーを使用します（CI・配布版と同じ署名で上書き更新できます）"
else
  echo "[WARN] 統一署名キー（signing/flickq.keystore）がありません。この端末のデバッグ署名で署名されるため、CI・配布版APKとは相互に上書きできません"
fi
rm -rf app/build
"$GRADLE_HOME/bin/gradle" --no-daemon --console=plain --stacktrace \
  -Pandroid.aapt2FromMavenOverride="$PREFIX/bin/aapt2" \
  assembleDebug
BUILT_APK="$PROJECT_DIR/app/build/outputs/apk/debug/app-debug.apk"
[[ -s "$BUILT_APK" ]] || { echo "[ERROR] app-debug.apk が生成されませんでした"; exit 1; }
unzip -t "$BUILT_APK" >/dev/null
ok "Gradle署名済みAPK生成・ZIP整合性OK"

step "10/11" "APKを検証してDownloadへ保存"
: > "$VERIFY_FILE"
{
  echo "=== FlickQ APK Verification v2.44.1 ==="
  date
  echo
  echo "[1] ZIP test"
  unzip -t "$BUILT_APK"
  echo
  echo "[2] Required entries"
  unzip -l "$BUILT_APK" | grep -E 'AndroidManifest.xml|classes.dex|resources.arsc'
  echo
  echo "[3] Package/manifest badging"
  aapt2 dump badging "$BUILT_APK"
  echo
  echo "[4] APK signature"
  if command -v apksigner >/dev/null 2>&1; then
    apksigner verify --verbose --print-certs "$BUILT_APK"
  else
    echo "SKIPPED: apksigner is unavailable on the selected Termux mirror."
    echo "The APK is the unmodified Gradle debug artifact, which AGP signs during assembleDebug."
  fi
  echo
  echo "[5] SHA-256"
  sha256sum "$BUILT_APK"
} | tee "$VERIFY_FILE"

grep -q 'AndroidManifest.xml' "$VERIFY_FILE"
grep -q 'classes.dex' "$VERIFY_FILE"
grep -q 'resources.arsc' "$VERIFY_FILE"
grep -q "package: name='$PACKAGE_NAME'" "$VERIFY_FILE"

cp -f "$BUILT_APK" "$HOME/$APK_NAME"
chmod 0644 "$HOME/$APK_NAME" 2>/dev/null || true
OUT_APK="$HOME/$APK_NAME"
if [[ -d "$DOWNLOAD_DIR" && -w "$DOWNLOAD_DIR" ]]; then
  rm -f "$DOWNLOAD_DIR/$APK_NAME"
  cp -f "$BUILT_APK" "$DOWNLOAD_DIR/$APK_NAME"
  chmod 0644 "$DOWNLOAD_DIR/$APK_NAME" 2>/dev/null || true
  cp -f "$VERIFY_FILE" "$DOWNLOAD_DIR/FlickQ-apk-verify.txt"
  OUT_APK="$DOWNLOAD_DIR/$APK_NAME"
fi
sync 2>/dev/null || true
[[ -s "$OUT_APK" ]] || { echo "[ERROR] 保存先APKが存在しないか0バイトです: $OUT_APK"; exit 1; }
BUILT_SHA="$(sha256sum "$BUILT_APK" | awk '{print $1}')"
APK_SHA="$(sha256sum "$OUT_APK" | awk '{print $1}')"
[[ "$BUILT_SHA" == "$APK_SHA" ]] || { echo "[ERROR] コピー後APKのSHA-256が一致しません"; exit 1; }
rm -f "$DOWNLOAD_DIR/FlickQ-build-error.txt" 2>/dev/null || true
{
  echo "$APK_NAME saved successfully"
  echo "path=$OUT_APK"
  echo "size=$(stat -c %s "$OUT_APK" 2>/dev/null || wc -c < "$OUT_APK")"
  echo "sha256=$APK_SHA"
} > "$HOME/FlickQ-APK-SAVED.txt"
if [[ -d "$DOWNLOAD_DIR" && -w "$DOWNLOAD_DIR" ]]; then
  cp -f "$HOME/FlickQ-APK-SAVED.txt" "$DOWNLOAD_DIR/FlickQ-APK-SAVED.txt" 2>/dev/null || true
fi
# 一部のファイル管理アプリ向けに保存完了を通知。失敗してもAPK保存には影響しない。
am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d "file://$OUT_APK" >/dev/null 2>&1 || true
ok "APKを保存しました: $OUT_APK"
ls -lh "$OUT_APK" || true
echo "SHA-256: $APK_SHA"

step "11/11" "インストール"
ADB_TARGET="$(adb devices 2>/dev/null | awk 'NR>1 && $2=="device" {print $1; exit}')"
if [[ -n "$ADB_TARGET" ]]; then
  echo "ADB接続を検出: $ADB_TARGET"
  set +e
  ADB_OUT="$(adb -s "$ADB_TARGET" install -r "$OUT_APK" 2>&1)"
  ADB_CODE=$?
  set -e
  echo "$ADB_OUT"
  if [[ $ADB_CODE -eq 0 ]]; then
    adb -s "$ADB_TARGET" shell ime enable "$IME_ID" >/dev/null 2>&1 || true
    adb -s "$ADB_TARGET" shell ime set "$IME_ID" >/dev/null 2>&1 || true
    adb -s "$ADB_TARGET" shell am start -n "$PACKAGE_NAME/com.flickq.keyboard.MainActivity" >/dev/null 2>&1 || true
    ok "ADBでインストール・IME有効化まで完了"
    exit 0
  fi
  echo "$ADB_OUT" > "$HOME/FlickQ-adb-install-error.txt"
  [[ -d "$DOWNLOAD_DIR" && -w "$DOWNLOAD_DIR" ]] && cp -f "$HOME/FlickQ-adb-install-error.txt" "$DOWNLOAD_DIR/FlickQ-adb-install-error.txt" || true
  warn "ADBインストールに失敗したため通常インストーラーへ切り替えます。"
fi

# Android 16では file:// APKを暗黙的なVIEWで開くと、APKインストーラーではなく
# TermuxFileReceiverが選ばれる端末がある。そのためAPK自体をVIEWしない。
SDK_INT="$(getprop ro.build.version.sdk 2>/dev/null || echo 0)"
REAL_APK="$(realpath "$OUT_APK")"
USER_ID="${TERMUX__USER_ID:-0}"
case "$USER_ID" in ''|*[!0-9]*) USER_ID=0;; esac

echo "Android SDK: $SDK_INT"
echo "APK: $REAL_APK"

# Package Installerを直接呼ぶにはcontent:// URIの読み取り権限が必要で、
# Termux 0.118+では allow-external-apps=true が関係する。ここでは安全のため
# その設定を勝手に有効化せず、DownloadsをシステムUIで開く。
open_downloads_ui() {
  local opened=1
  local uri='content://com.android.externalstorage.documents/document/primary%3ADownload'
  local pkg
  for pkg in com.google.android.documentsui com.android.documentsui; do
    if pm path "$pkg" >/dev/null 2>&1; then
      if am start --user "$USER_ID" -p "$pkg" \
        -a android.intent.action.VIEW \
        -d "$uri" \
        -t 'vnd.android.document/directory' >/dev/null 2>&1; then
        opened=0
        break
      fi
    fi
  done
  if [[ $opened -ne 0 ]]; then
    # OEMがDocumentsUIを別名にしている場合の汎用フォールバック。
    am start --user "$USER_ID" \
      -a android.intent.action.GET_CONTENT \
      -c android.intent.category.OPENABLE \
      -t 'application/vnd.android.package-archive' >/dev/null 2>&1 || true
  fi
}

open_downloads_ui
warn "AndroidのDownloads画面を開きました。$APK_NAMEを1回タップしてください。"
printf '\n\033[1;32mALL DONE\033[0m\n'
echo "APK: $REAL_APK"
echo "Downloadsで$APK_NAMEをタップし、インストールを押してください。"
echo "※ TermuxFileReceiverは使いません。"
echo "※ Wireless debugging + ADB接続済みなら次回から自動インストール・IME有効化まで進みます。"

