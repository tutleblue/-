package app.audiobridge.audio

/**
 * 스피커 소리 맞추기 보정값을 출력 장치마다 따로 기억한다 (순수 Kotlin — sim/logic 시험이 그대로 쓴다).
 * 내부 처리 지연은 폰 스피커·유선·블루투스마다 달라서, 다른 장치에서 잰 값을 쓰면 오히려 어긋난다.
 */
class CalibrationBook(
    private val load: (device: String) -> Long?,
    private val save: (device: String, us: Long) -> Unit,
    private val maxUs: Long,
) {
    @Volatile var device = SPEAKER
        private set
    @Volatile var currentUs = valueOf(SPEAKER) ?: 0L
        private set

    /** 소리가 나오는 장치가 바뀌었다. @return 맞춰 둔 장치에서 아직 안 맞춘 장치로 옮겨서 다시 재야 하면 true */
    fun switchTo(newDevice: String): Boolean {
        if (newDevice == device) return false
        val hadValue = valueOf(device) != null
        val stored = valueOf(newDevice)
        device = newDevice
        currentUs = stored ?: 0L
        return hadValue && stored == null
    }

    fun set(us: Long) {
        currentUs = us.coerceIn(0L, maxUs)
        save(device, currentUs)
    }

    private fun valueOf(key: String): Long? = load(key)?.coerceIn(0L, maxUs)

    companion object {
        const val SPEAKER = "speaker"
    }
}
