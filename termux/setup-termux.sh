#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
SDK_ROOT="${ANDROID_SDK_ROOT:-$HOME/android-sdk}"
TOOL_ROOT="$HOME/.flickq-tools"
GRADLE_VERSION="8.9"
GRADLE_HOME="$TOOL_ROOT/gradle-$GRADLE_VERSION"
CMDLINE_REV="15859902"
CMDLINE_ZIP="commandlinetools-linux-${CMDLINE_REV}_latest.zip"
CMDLINE_URL="https://dl.google.com/android/repository/${CMDLINE_ZIP}"

if [[ "${PREFIX:-}" != "/data/data/com.termux/files/usr"* ]]; then
  echo "[ERROR] Termux上で実行してください。"
  exit 1
fi

echo "== FlickQ Keyboard / Termux setup =="
echo "Project: $PROJECT_DIR"
echo "SDK:     $SDK_ROOT"

echo "[1/6] 必要パッケージをインストール"
pkg update -y
pkg install -y openjdk-21 git curl wget unzip aapt2 android-tools
# apksigner is useful for verification but is not available on every Termux mirror.
if ! command -v apksigner >/dev/null 2>&1; then
  pkg install -y apksigner >/dev/null 2>&1 || true
fi

export JAVA_HOME="$PREFIX/lib/jvm/java-21-openjdk"
export PATH="$JAVA_HOME/bin:$PATH"
mkdir -p "$TOOL_ROOT"

if [[ ! -x "$GRADLE_HOME/bin/gradle" ]]; then
  echo "[2/6] Gradle $GRADLE_VERSION を取得"
  GZIP="$TOOL_ROOT/gradle-${GRADLE_VERSION}-bin.zip"
  curl -fL --retry 3 "https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip" -o "$GZIP"
  rm -rf "$GRADLE_HOME"
  unzip -q "$GZIP" -d "$TOOL_ROOT"
  rm -f "$GZIP"
else
  echo "[2/6] Gradle $GRADLE_VERSION は導入済み"
fi

mkdir -p "$SDK_ROOT/cmdline-tools"
if [[ ! -x "$SDK_ROOT/cmdline-tools/latest/bin/sdkmanager" ]]; then
  echo "[3/6] Android Command-line Toolsを取得"
  TMP="$HOME/.cache/flickq-termux"
  rm -rf "$TMP"
  mkdir -p "$TMP/unpack"
  curl -fL --retry 3 "$CMDLINE_URL" -o "$TMP/$CMDLINE_ZIP"
  unzip -q "$TMP/$CMDLINE_ZIP" -d "$TMP/unpack"
  rm -rf "$SDK_ROOT/cmdline-tools/latest"
  mkdir -p "$SDK_ROOT/cmdline-tools/latest"
  cp -a "$TMP/unpack/cmdline-tools/." "$SDK_ROOT/cmdline-tools/latest/"
else
  echo "[3/6] Android Command-line Toolsは導入済み"
fi

export ANDROID_HOME="$SDK_ROOT"
export ANDROID_SDK_ROOT="$SDK_ROOT"
export PATH="$GRADLE_HOME/bin:$SDK_ROOT/cmdline-tools/latest/bin:$PATH"

echo "[4/6] Android SDK Platform 34を導入"
yes | sdkmanager --licenses >/dev/null || true
sdkmanager "platforms;android-34"

echo "[5/6] Gradle/SDK設定"
printf 'sdk.dir=%s\n' "$SDK_ROOT" > "$PROJECT_DIR/local.properties"
mkdir -p "$HOME/.gradle"
GLOBAL_GP="$HOME/.gradle/gradle.properties"
touch "$GLOBAL_GP"
if grep -q '^android\.aapt2FromMavenOverride=' "$GLOBAL_GP"; then
  sed -i "s#^android\.aapt2FromMavenOverride=.*#android.aapt2FromMavenOverride=$PREFIX/bin/aapt2#" "$GLOBAL_GP"
else
  printf '\n# FlickQ/Termux: native ARM64 aapt2\nandroid.aapt2FromMavenOverride=%s/bin/aapt2\n' "$PREFIX" >> "$GLOBAL_GP"
fi

ENV_FILE="$HOME/.flickq-termux-env"
cat > "$ENV_FILE" <<ENV
export JAVA_HOME="$PREFIX/lib/jvm/java-21-openjdk"
export ANDROID_HOME="$SDK_ROOT"
export ANDROID_SDK_ROOT="$SDK_ROOT"
export FLICKQ_GRADLE_HOME="$GRADLE_HOME"
export PATH="\$FLICKQ_GRADLE_HOME/bin:\$JAVA_HOME/bin:\$ANDROID_SDK_ROOT/cmdline-tools/latest/bin:\$PATH"
ENV

echo "[6/6] 完了"
echo
printf '%s\n' "次は:" \
  "  cd '$PROJECT_DIR'" \
  "  bash termux/build-termux.sh"
