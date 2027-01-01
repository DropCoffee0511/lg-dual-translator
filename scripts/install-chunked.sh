#!/usr/bin/env bash
# USB 링크가 큰 전송에서 끊기는 기기에 APK를 1MB씩 보내고, 해시가 같을 때만 설치한다.
# 실패하면 다시 실행한다. 이미 보낸 조각은 해시로 확인해 건너뛴다.
# 사용법: install-chunked.sh <시리얼> <apk>
set -euo pipefail
ADB="$HOME/Android/Sdk/platform-tools/adb"; S="$1"; APK="$2"
W="$(mktemp -d)"; trap 'rm -rf "$W"' EXIT
D=/data/local/tmp/dt_parts
sum() { cut -d' ' -f1; }
ready() {
  for _ in $(seq 1 40); do
    "$ADB" devices | grep -qP "^$S\s+device$" && return 0
    "$ADB" -s "$S" reconnect >/dev/null 2>&1 || true; sleep 3
  done
  echo "기기 연결 안 됨"; exit 1
}
split -b 1M -d -a 3 "$APK" "$W/p."
ready; "$ADB" -s "$S" shell "mkdir -p $D"
for f in "$W"/p.*; do
  b="$(basename "$f")"; want="$(sha256sum <"$f" | sum)"; sent=
  for _ in $(seq 1 12); do
    ready
    got="$(timeout 10 "$ADB" -s "$S" shell "sha256sum $D/$b" 2>/dev/null | sum || true)"
    [ "$got" = "$want" ] && { sent=1; break; }
    timeout 20 "$ADB" -s "$S" push "$f" "$D/$b" >/dev/null 2>&1 || true
    got="$(timeout 10 "$ADB" -s "$S" shell "sha256sum $D/$b" 2>/dev/null | sum || true)"
    [ "$got" = "$want" ] && { sent=1; break; }
  done
  [ -n "$sent" ] || { echo "전송 실패: $b"; exit 1; }
done
ready
# 지난 APK가 더 컸다면 남은 조각이 섞이지 않게 이번 조각만 이름으로 합친다.
parts="$(cd "$W" && echo p.*)"
got="$("$ADB" -s "$S" shell "cd $D && cat $parts > $D/app.apk && sha256sum $D/app.apk" | sum)"
[ "$got" = "$(sha256sum <"$APK" | sum)" ] || { echo "해시 불일치"; exit 1; }
"$ADB" -s "$S" shell "pm install -r $D/app.apk"
"$ADB" -s "$S" shell "rm -rf $D"
