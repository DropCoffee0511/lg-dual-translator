#!/usr/bin/env bash
# sudo 없이 사용자 영역에 JDK 17 + Gradle(래퍼 생성용) + Android SDK 설치
set -euo pipefail
cd "$(dirname "$0")/.."
SDK="$HOME/Android/Sdk"
CMDLINE_ZIP_URL="https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip"

echo "[1/4] JDK 17 + Gradle 8.7 (mise, 프로젝트 mise.toml 기준)"
mise trust -q . || true
mise install

echo "[2/4] Android cmdline-tools → $SDK/cmdline-tools/latest"
if [ ! -x "$SDK/cmdline-tools/latest/bin/sdkmanager" ]; then
  tmp="$(mktemp -d)"
  curl -fsSL "$CMDLINE_ZIP_URL" -o "$tmp/clt.zip"
  unzip -q "$tmp/clt.zip" -d "$tmp"
  mkdir -p "$SDK/cmdline-tools"
  rm -rf "$SDK/cmdline-tools/latest"
  mv "$tmp/cmdline-tools" "$SDK/cmdline-tools/latest"
  rm -rf "$tmp"
fi

echo "[3/4] SDK 패키지 + 라이선스"
export JAVA_HOME="$(mise where java)"
SM="$SDK/cmdline-tools/latest/bin/sdkmanager"
yes | "$SM" --sdk_root="$SDK" --licenses >/dev/null || true
"$SM" --sdk_root="$SDK" "platform-tools" "platforms;android-34" "build-tools;34.0.0" "ndk;26.1.10909125"

echo "[4/4] 점검"
"$JAVA_HOME/bin/java" -version 2>&1 | head -1
"$SDK/platform-tools/adb" version | head -1
ls "$SDK/platforms" "$SDK/build-tools"
echo "SETUP_ENV_OK"
