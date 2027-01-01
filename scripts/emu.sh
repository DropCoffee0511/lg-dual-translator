#!/usr/bin/env bash
# Android 12 에뮬레이터 + 가상 보조 디스플레이(듀얼 스크린 모사)
# 사용법: emu.sh start | dual | stop
set -euo pipefail
cd "$(dirname "$0")/.."
export MISE_TRUSTED_CONFIG_PATHS="$PWD"
JAVA_HOME="$(mise where java)"; export JAVA_HOME
export ANDROID_HOME="$HOME/Android/Sdk" ANDROID_SDK_ROOT="$HOME/Android/Sdk"
# avdmanager는 XDG 경로를, emulator는 ~/.android를 쓰므로 한 곳으로 고정한다.
export ANDROID_AVD_HOME="$HOME/.config/.android/avd"
ADB="$ANDROID_HOME/platform-tools/adb"
SERIAL=emulator-5580
AVD=v50s_api31
case "${1:-}" in
  start)
    if ! "$ANDROID_HOME/emulator/emulator" -list-avds | grep -qx "$AVD"; then
      echo no | "$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager" create avd -n "$AVD" \
        -k "system-images;android-31;default;x86_64" -d pixel_4
    fi
    nohup "$ANDROID_HOME/emulator/emulator" -avd "$AVD" -port 5580 -no-window -no-audio \
      -no-boot-anim -no-snapshot -memory 2048 -cores 2 -gpu swiftshader_indirect \
      >"${XDG_RUNTIME_DIR:-/tmp}/v50s-emu.log" 2>&1 &
    for _ in $(seq 1 120); do
      [ "$("$ADB" -s $SERIAL shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && { echo EMU_BOOTED; exit 0; }
      sleep 2
    done
    echo EMU_BOOT_TIMEOUT; exit 1 ;;
  dual)
    # overlay_display_devices는 메인 화면 위의 창으로 그려져 캡처에 섞이므로 에뮬레이터 자체 보조 디스플레이를 쓴다.
    "$ADB" -s $SERIAL emu multidisplay add 1 1080 2280 440 0
    sleep 4
    "$ADB" -s $SERIAL shell dumpsys display | grep -oE '"[^"]*", displayId [0-9]+' | sort -u ;;
  stop) "$ADB" -s $SERIAL emu kill ;;
  *) echo "usage: $0 start|dual|stop"; exit 2 ;;
esac
