#!/usr/bin/env bash
# 가상 방 시뮬레이션: sim/sync의 기기·시계·Wi-Fi(앱의 실제 코드)에 방·스피커·마이크를 붙여 돌린다.
# 사용: run.sh [결과 폴더]   — 숫자는 화면과 report.txt에, 들리는 소리(WAV)와 room.json은 결과 폴더에 남는다. 필요: JDK 17+
set -euo pipefail
RESULT="$(mkdir -p "${1:-room-result}" && cd "${1:-room-result}" && pwd)"
HERE="$(cd "$(dirname "$0")" && pwd)"
SYNC="$HERE/../sync"
APP="$HERE/../../android/app/src/main/java/app/audiobridge"
OUT="${TMPDIR:-/tmp}/audiobridge-room-sim"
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
javac -nowarn -d "$OUT/stubs" $(find "$SYNC/android-stubs" -name '*.java')
"$KOTLINC" -nowarn -cp "$OUT/stubs" -d "$OUT/app" \
  "$APP/net/Protocol.kt" "$APP/net/ClockSync.kt" "$APP/audio/JitterBuffer.kt" \
  "$APP/audio/PlayoutScheduler.kt" "$APP/audio/PlaybackClock.kt" "$APP/audio/DelaySchedule.kt" "$APP/audio/CaptureTimeline.kt" "$APP/audio/DelayAdvisor.kt" "$APP/audio/SyncChirp.kt" "$SYNC/baseline/ClockSyncV28.kt" "$SYNC/baseline/ClockSyncV210.kt" "$SYNC/SyncSim.kt" "$HERE/Room.kt" "$HERE/RoomSim.kt" 2>&1 \
  | grep -v '^warning: unable to find kotlin-stdlib' || true
sim() { java -Dstdout.encoding=UTF-8 -Dfile.encoding=UTF-8 -cp "$OUT/stubs:$OUT/app:$KHOME/lib/kotlin-stdlib.jar" sim.room.RoomSimKt "$@"; }

sim --check | tee "$RESULT/report.txt"   # 방 계산이 틀리면 나머지는 뜻이 없으니 여기서 멈춘다
# 장소들은 서로 무관해서 동시에 돌린다
jobs=(--scene=0,1,2 --scene=3,4 --scene=5,6 --scene=7,8 --scene=9 "--listen=$RESULT")
pids=()
for i in "${!jobs[@]}"; do sim "${jobs[$i]}" > "$OUT/$i.log" 2>&1 & pids+=($!); done
failed=0
for i in "${!jobs[@]}"; do wait "${pids[$i]}" || failed=1; cat "$OUT/$i.log" | tee -a "$RESULT/report.txt"; done
exit $failed
