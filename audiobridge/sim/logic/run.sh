#!/usr/bin/env bash
# 연결 관리·보정·시계 변환 판단의 시험: 앱의 실제 Kotlin 소스를 그대로 컴파일해 돌린다.
# 필요: JDK 17+. 앱과 같은 Kotlin 2.0.21을 ~/.cache에 내려받아 쓴다(KOTLINC로 직접 지정 가능).
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
APP="$HERE/../../android/app/src/main/java/app/audiobridge"
OUT="${TMPDIR:-/tmp}/audiobridge-logic-test"
KVER=2.0.21

KOTLINC="${KOTLINC:-}"   # PATH의 kotlinc는 버전이 달라 결과가 흔들릴 수 있어 쓰지 않는다
if [ -z "$KOTLINC" ]; then
  CACHE="$HOME/.cache/audiobridge-kotlinc-$KVER"
  if [ ! -x "$CACHE/kotlinc/bin/kotlinc" ]; then
    mkdir -p "$CACHE"
    curl -fsSL -o "$CACHE/k.zip" "https://github.com/JetBrains/kotlin/releases/download/v$KVER/kotlin-compiler-$KVER.zip"
    unzip -q -o "$CACHE/k.zip" -d "$CACHE" && rm "$CACHE/k.zip"
  fi
  KOTLINC="$CACHE/kotlinc/bin/kotlinc"
fi
KHOME="$(cd "$(dirname "$KOTLINC")/.." && pwd)"

rm -rf "$OUT" && mkdir -p "$OUT"
"$KOTLINC" -nowarn -d "$OUT" \
  "$APP/net/Protocol.kt" "$APP/net/LinkPolicy.kt" "$APP/net/TcpAudioPipe.kt" "$APP/net/Pairing.kt" \
  "$APP/audio/PlaybackClock.kt" "$APP/audio/CalibrationBook.kt" "$APP/audio/DelayAdvisor.kt" \
  "$APP/audio/DelaySchedule.kt" "$APP/audio/PlayoutScheduler.kt" "$APP/audio/SyncChirp.kt" "$HERE/LogicTest.kt" 2>&1 \
  | grep -v '^warning: unable to find kotlin-stdlib' || true
java -Dstdout.encoding=UTF-8 -Dfile.encoding=UTF-8 -cp "$OUT:$KHOME/lib/kotlin-stdlib.jar" sim.logic.LogicTestKt
