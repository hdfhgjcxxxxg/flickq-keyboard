#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail
APK="${1:-}"
if [[ -z "$APK" ]]; then
  for CANDIDATE in \
    "$HOME/storage/downloads/FlickQKeyboard-v2.40.2.apk" \
    "/storage/emulated/0/Download/FlickQKeyboard-v2.40.2.apk" \
    "$HOME/FlickQKeyboard-v2.40.2.apk" \
    "$HOME/storage/downloads/FlickQKeyboard-debug.apk" \
    "/storage/emulated/0/Download/FlickQKeyboard-debug.apk" \
    "$HOME/FlickQKeyboard-debug.apk"; do
    if [[ -f "$CANDIDATE" ]]; then
      APK="$CANDIDATE"
      break
    fi
  done
fi
if [[ -z "$APK" || ! -f "$APK" ]]; then
  echo "APKがありません。先にAUTO.shまたはtermux/build-termux.shでビルドしてください。"
  exit 1
fi
IME_ID="com.flickq.keyboard.v2192/com.flickq.keyboard.FlickQImeService"
PACKAGE_NAME="com.flickq.keyboard.v2192"
if command -v adb >/dev/null 2>&1; then
  TARGET="$(adb devices 2>/dev/null | awk 'NR>1 && $2=="device" {print $1; exit}')"
  if [[ -n "$TARGET" ]]; then
    adb -s "$TARGET" install -r "$APK"
    adb -s "$TARGET" shell ime enable "$IME_ID" >/dev/null 2>&1 || true
    adb -s "$TARGET" shell ime set "$IME_ID" >/dev/null 2>&1 || true
    adb -s "$TARGET" shell am start -n "$PACKAGE_NAME/com.flickq.keyboard.MainActivity" >/dev/null 2>&1 || true
    exit 0
  fi
fi
USER_ID="${TERMUX__USER_ID:-0}"
case "$USER_ID" in ''|*[!0-9]*) USER_ID=0;; esac
URI='content://com.android.externalstorage.documents/document/primary%3ADownload'
for PKG in com.google.android.documentsui com.android.documentsui; do
  if pm path "$PKG" >/dev/null 2>&1; then
    am start --user "$USER_ID" -p "$PKG" -a android.intent.action.VIEW -d "$URI" -t 'vnd.android.document/directory' >/dev/null 2>&1 && {
      echo "Downloadsを開きました。$(basename "$APK")をタップしてください。"
      exit 0
    }
  fi
done
am start --user "$USER_ID" -a android.intent.action.GET_CONTENT -c android.intent.category.OPENABLE -t 'application/vnd.android.package-archive' >/dev/null 2>&1 || true
echo "ファイル選択画面で$(basename "$APK")を選んでください。"
