package app.audiobridge.audio

/**
 * "다음에 쓰는 샘플이 스피커에서 나올 시각"을 앱 공통 시계(부팅 후 경과, 절전 시간 포함)로 계산한다 (순수 Kotlin, 가상 시뮬 공용).
 *
 * AudioTrack.getTimestamp의 시각은 System.nanoTime과 같은 시계라서 폰이 잠든 시간이 빠져 있다. 반면 패킷 시각과
 * 시계 동기는 elapsedRealtimeNanos(잠든 시간 포함)를 쓴다. 둘을 그대로 비교하면 잠든 시간만큼 "아직 이르다"고 보고
 * 끝없이 무음만 내보내므로, 재생 시각을 "지금으로부터 얼마 전"으로 바꾼 뒤 공통 시계에 얹는다.
 */
object PlaybackClock {
    /** 이보다 오래된 재생 시각은 믿지 않는다 (경로 변경·정지 뒤에 남은 값) */
    const val MAX_AGE_US = 1_000_000L
    /** 출력 단계가 미리 확정한 미래 시각은 이만큼까지 받아들인다 */
    const val MAX_AHEAD_US = 500_000L

    /**
     * @param tsFrame 재생 시각이 가리키는 프레임 번호, [tsMonoUs] 그 시각(System.nanoTime 시계, µs)
     * @param nowMonoUs 지금(System.nanoTime 시계), [nowBootUs] 지금(elapsedRealtimeNanos 시계)
     * @return 공통 시계의 시각(µs). 재생 시각을 믿을 수 없으면 null → [fromHead]를 쓴다
     */
    fun fromTimestamp(
        tsFrame: Long, tsMonoUs: Long, writtenFrames: Long, sampleRate: Int, nowMonoUs: Long, nowBootUs: Long,
    ): Long? {
        val ageUs = nowMonoUs - tsMonoUs
        if (ageUs > MAX_AGE_US || ageUs < -MAX_AHEAD_US) return null
        if (tsFrame < 0 || tsFrame > writtenFrames) return null
        return nowBootUs - ageUs + (writtenFrames - tsFrame) * 1_000_000L / sampleRate
    }

    /** 재생 시각이 없는 기기: 재생 헤드 위치만으로 추정 */
    fun fromHead(headFrames: Long, writtenFrames: Long, sampleRate: Int, nowBootUs: Long): Long =
        nowBootUs + (writtenFrames - headFrames).coerceAtLeast(0) * 1_000_000L / sampleRate
}

/**
 * 재생을 막 시작해 시계 동기가 아직 안 맞았을 때의 판단 (순수 Kotlin, 가상 시뮬 공용).
 *
 * 동기 전에 "도착한 시각" 기준으로 재생하면 스피커마다 다르게 시작했다가 동기가 맞는 순간 갑자기 건너뛴다.
 * 그래서 최대 [holdUs] 동안은 무음으로 기다리고, 그래도 안 맞으면(시계 동기가 없는 옛 버전) 도착 기준으로 재생한다.
 */
class OffsetGate(private val holdUs: Long = 1_000_000L) {
    private var firstSeenUs = Long.MIN_VALUE
    private var fallback: Long? = null

    /** @return 쓸 오프셋(µs). null이면 아직 무음으로 기다린다 */
    fun resolve(synced: Long?, headTsUs: Long, nowUs: Long): Long? {
        if (synced != null) return synced
        if (firstSeenUs == Long.MIN_VALUE) firstSeenUs = nowUs
        if (nowUs - firstSeenUs < holdUs) return null
        return fallback ?: (nowUs - headTsUs).also { fallback = it }
    }
}
