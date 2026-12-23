#!/usr/bin/env bash
# 동기 재생 가상 시뮬레이션: 실제 ClockSync·JitterBuffer·Protocol·PlayoutScheduler·CaptureTimeline을
# 가상 기기·가상 Wi-Fi 위에서 돌린다. 인자 --quick 이면 짧게(CI용).
# 필요: JDK 17+. 앱과 같은 Kotlin 2.0.21을 ~/.cache에 내려받아 쓴다(KOTLINC로 직접 지정 가능).
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
APP="$HERE/../../android/app/src/main/java/app/audiobridge"
OUT="${TMPDIR:-/tmp}/audiobridge-sync-sim"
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

rm -rf "$OUT" && mkdir -p "$OUT/stubs" "$OUT/app"
javac -nowarn -d "$OUT/stubs" $(find "$HERE/android-stubs" -name '*.java')
"$KOTLINC" -nowarn -cp "$OUT/stubs" -d "$OUT/app" \
  "$APP/net/Protocol.kt" "$APP/net/ClockSync.kt" "$APP/audio/JitterBuffer.kt" \
  "$APP/audio/PlayoutScheduler.kt" "$APP/audio/PlaybackClock.kt" "$APP/audio/DelaySchedule.kt" "$APP/audio/CaptureTimeline.kt" "$APP/audio/DelayAdvisor.kt" "$APP/audio/SyncChirp.kt" "$HERE/baseline/ClockSyncV28.kt" "$HERE/baseline/ClockSyncV210.kt" "$HERE/SyncSim.kt" 2>&1 \
  | grep -v '^warning: unable to find kotlin-stdlib' || true
sim() { java -Dstdout.encoding=UTF-8 -Dfile.encoding=UTF-8 -cp "$OUT/stubs:$OUT/app:$KHOME/lib/kotlin-stdlib.jar" sim.sync.SyncSimKt "$@"; }

# 네트워크별 시계 동기 비교와 지연 바꾸기 비교는 서로 무관해서 본 시뮬레이션과 동시에 돌린다.
pids=()
for part in good home busy switch; do
  sim "--compare=$part" > "$OUT/compare-$part.log" 2>&1 &
  pids+=($!)
done
failed=0
sim "$@" || failed=1
for pid in "${pids[@]}"; do wait "$pid" || failed=1; done
cat "$OUT"/compare-*.log
exit $failed
