#!/usr/bin/env bash
# 모든 Gradle 실행의 단일 진입점: JDK·SDK 경로를 잡고, 동시에 여러 빌드가 돌지 않게 한다.
set -euo pipefail
cd "$(dirname "$0")/.."
export MISE_TRUSTED_CONFIG_PATHS="$PWD"
JAVA_HOME="$(mise where java)"; export JAVA_HOME
export ANDROID_HOME="$HOME/Android/Sdk" ANDROID_SDK_ROOT="$HOME/Android/Sdk"
exec 9>"${XDG_RUNTIME_DIR:-/tmp}/v50s-gradle.lock"
flock 9
if [ -x ./gradlew ]; then
  ./gradlew --console=plain "$@" 9>&-
else
  JAVA_HOME="$JAVA_HOME" mise exec -- gradle --console=plain "$@" 9>&-
fi
