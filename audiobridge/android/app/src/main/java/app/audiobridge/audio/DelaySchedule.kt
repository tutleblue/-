package app.audiobridge.audio

/**
 * 공통 지연이 언제부터 얼마인지 (순수 Kotlin, 가상 시뮬 공용).
 *
 * 소스는 "소스 시각 [change]의 atUs에 녹음된 소리부터 이 지연을 쓰라"고 [LEAD_US]만큼 앞서 알린다. 스피커마다 메시지를
 * 받는 때는 달라도 같은 소리에서 함께 바꾸므로 바꾸는 동안에도 서로 어긋나지 않는다.
 */
class DelaySchedule(ms: Int) {
    private class Change(val atUs: Long, val ms: Int)

    @Volatile private var changes = listOf(Change(Long.MIN_VALUE, ms))

    /** @param atUs null이면 바로 (적용 시각을 보내지 않는 옛 소스, 재생 시작) */
    @Synchronized
    fun change(ms: Int, atUs: Long?) {
        val at = atUs ?: Long.MIN_VALUE
        changes = changes.filter { it.atUs < at }.takeLast(MAX_PENDING - 1) + Change(at, ms)
    }

    /** 소스 시각 [sourceUs]에 녹음된 소리에 쓸 공통 지연 (ms) */
    fun at(sourceUs: Long): Int = changes.let { c -> (c.lastOrNull { it.atUs <= sourceUs } ?: c.first()).ms }

    companion object {
        /** 바꾸기 전에 미리 알리는 시간. 시험음([SyncCalibration.LEAD_US])보다 길면 안 된다 — 시험음 도중에 바뀐다. */
        const val LEAD_US = 400_000L
        private const val MAX_PENDING = 16
    }
}

/** 지연이 바뀌어 소리가 끊기는 자리의 앞뒤 [FADE_MS]를 줄였다 키워 '딱' 소리를 막는다 (16bit LE PCM). */
class SwitchFader(private val channels: Int, sampleRate: Int) {
    private val length = sampleRate * FADE_MS / 1000
    private var inLeft = 0

    /** 다음에 쓰는 소리부터 서서히 키운다 */
    fun startIn() {
        inLeft = length
    }

    /** @param fadeOut 이 조각 바로 뒤에서 지연이 바뀐다 */
    fun apply(pcm: ByteArray, bytes: Int, fadeOut: Boolean) {
        if (!fadeOut && inLeft == 0) return
        val n = bytes / (2 * channels)
        for (j in 0 until n) {
            var gain = 1f
            if (inLeft > 0) gain = 1f - inLeft-- / length.toFloat()
            val left = n - 1 - j
            if (fadeOut && left < length) gain *= left / length.toFloat()
            if (gain == 1f) continue
            for (c in 0 until channels) {
                val i = (j * channels + c) * 2
                val v = (((pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)) * gain).toInt()
                pcm[i] = v.toByte()
                pcm[i + 1] = (v shr 8).toByte()
            }
        }
    }

    private companion object {
        const val FADE_MS = 3
    }
}
