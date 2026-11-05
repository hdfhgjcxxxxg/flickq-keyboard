#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
SDK_ROOT="${ANDROID_SDK_ROOT:-$HOME/android-sdk}"
GRADLE_HOME="${FLICKQ_GRADLE_HOME:-$HOME/.flickq-tools/gradle-8.9}"

export JAVA_HOME="${JAVA_HOME:-$PREFIX/lib/jvm/java-21-openjdk}"
export ANDROID_HOME="$SDK_ROOT"
export ANDROID_SDK_ROOT="$SDK_ROOT"
export PATH="$GRADLE_HOME/bin:$JAVA_HOME/bin:$SDK_ROOT/cmdline-tools/latest/bin:$PATH"

if [[ ! -x "$GRADLE_HOME/bin/gradle" ]]; then
  echo "[ERROR] FlickQ用Gradleがありません。"
  echo "先に: bash termux/setup-termux.sh"
  exit 1
fi
if [[ ! -f "$SDK_ROOT/platforms/android-34/android.jar" ]]; then
  echo "[ERROR] Android SDK Platform 34がありません。"
  echo "先に: bash termux/setup-termux.sh"
  exit 1
fi
if [[ ! -x "$PREFIX/bin/aapt2" ]]; then
  echo "[ERROR] Termux版aapt2がありません。"
  echo "pkg install aapt2 を実行してください。"
  exit 1
fi

printf 'sdk.dir=%s\n' "$SDK_ROOT" > "$PROJECT_DIR/local.properties"
cd "$PROJECT_DIR"

echo "== Pretrained Japanese LLM =="
bash "$PROJECT_DIR/tools/prepare_pretrained_lm.sh"

echo "== Debug APK build =="
"$GRADLE_HOME/bin/gradle" --no-daemon --stacktrace \
  -Pandroid.aapt2FromMavenOverride="$PREFIX/bin/aapt2" \
  assembleDebug

APK="$PROJECT_DIR/app/build/outputs/apk/debug/app-debug.apk"
if [[ ! -f "$APK" ]]; then
  echo "[ERROR] APKが見つかりません: $APK"
  exit 1
fi

OUT="$HOME/FlickQKeyboard-debug.apk"
cp -f "$APK" "$OUT"

echo
echo "BUILD SUCCESS"
echo "APK: $OUT"

DOWNLOAD_DIR="/storage/emulated/0/Download"
if [[ -d "$DOWNLOAD_DIR" && -w "$DOWNLOAD_DIR" ]]; then
  cp -f "$APK" "$DOWNLOAD_DIR/FlickQKeyboard-debug.apk"
  echo "Download: $DOWNLOAD_DIR/FlickQKeyboard-debug.apk"
else
  echo "Downloadフォルダにもコピーしたい場合は一度だけ: termux-setup-storage"
fi
