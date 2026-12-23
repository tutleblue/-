package app.audiobridge.net

import java.net.InetSocketAddress

// 스피커 연결을 관리하는 판단만 모은 파일 (순수 Kotlin — sim/logic 시험이 그대로 쓴다). 실제 소켓·화면은 BridgeEngine.

/** 송신 목적지. [channel] 0=양쪽(원본), 1=왼쪽만(모노), 2=오른쪽만(모노) — 스테레오 페어용 */
data class SendTarget(val addr: InetSocketAddress, val channel: Int = 0)

/** 스피커 하나로 가는 소리 길. 볼륨과 좌우 설정은 연결이 끊겨도 남는다. */
class SpeakerRoute(val id: Int, val host: String) {
    @Volatile var channel = 0 // 0=양쪽 1=왼쪽 2=오른쪽
    @Volatile var gain = 100
    /** 재생을 시작하라고 요청해 두었다 */
    @Volatile var requested = false
    /** 이 스피커에 요청한 전송 방식 (스피커마다 다를 수 있다) */
    @Volatile var tcp = false
    /** 스피커가 알려 준 수신 포트. 아직 모르면 -1 */
    @Volatile var port = -1

    val ready: Boolean get() = port > 0

    /** 스피커의 modeB ok. 요청한 방식과 다른 (바꾸기 전 요청의) 늦은 응답이면 false. */
    fun onOk(udpPort: Int, tcpPort: Int): Boolean {
        val p = if (tcp) tcpPort else udpPort
        if (!requested || p !in 1..65535) return false
        port = p
        return true
    }

    fun stop() {
        requested = false
        tcp = false
        port = -1
    }
}

object SpeakerRoutes {
    /**
     * 받을 준비가 된 스피커들([ready]) 중 시작 요청을 새로 보내야 하는 것들을 고르고 전송 방식을 정한다.
     * TCP(안정)는 한 대일 때만 쓴다. 두 대가 되면 TCP로 받던 스피커도 UDP로 바꾸도록 다시 요청한다.
     */
    fun toStart(ready: List<SpeakerRoute>, preferTcp: Boolean): List<SpeakerRoute> {
        val tcp = preferTcp && ready.size == 1
        val starts = ready.filter { !it.requested || (it.tcp && !tcp) }
        starts.forEach {
            it.requested = true
            it.tcp = tcp
            it.port = -1
        }
        return starts
    }

    fun udpTargets(routes: List<SpeakerRoute>): List<SendTarget> =
        routes.filter { it.ready && !it.tcp }.map { SendTarget(InetSocketAddress(it.host, it.port), it.channel) }

    fun tcpTarget(routes: List<SpeakerRoute>): SendTarget? =
        routes.firstOrNull { it.ready && it.tcp }?.let { SendTarget(InetSocketAddress(it.host, it.port), it.channel) }
}

/** 상대가 연결을 거절한 이유 */
enum class Refusal {
    /** 다른 기기와 연결 중 */
    BUSY,
    /** PC 사용자가 허용하지 않음 */
    DENIED,
}

/** 스피커 하나의 연결이 끊겼을 때 무엇을 할지. 다른 스피커와 소리 담기는 건드리지 않는다. */
object ReconnectPolicy {
    const val MAX_ATTEMPTS = 5
    const val RETRY_DELAY_MS = 3000L

    enum class Next {
        /** 설정을 그대로 두고 잠시 뒤 다시 연결 */
        RETRY,
        /** 이 스피커만 뺀다 */
        DROP,
        /** 남은 스피커가 없다 — 전체 종료 */
        END,
    }

    /** @param failures 마지막으로 연결된 뒤 연달아 실패한 횟수 (이번 포함) */
    fun next(refusal: Refusal?, everConnected: Boolean, failures: Int, othersLeft: Boolean): Next {
        val retry = failures <= MAX_ATTEMPTS && when (refusal) {
            null -> true
            // 재연결 중이면 상대에 옛 연결이 잠깐 남아 있을 수 있다
            Refusal.BUSY -> everConnected
            Refusal.DENIED -> false
        }
        return if (retry) Next.RETRY else if (othersLeft) Next.DROP else Next.END
    }
}

/**
 * 스피커 쪽: 뜻하지 않게 끊긴 소스가 곧 다시 붙으면 "이 기기에서 재생" 선택을 되살린다.
 * 사용자가 이미 허락한 재생만 되살리고, 이 기기 소리를 보내는 쪽은 다시 고르게 한다.
 */
class ResumeMemory(private val windowMs: Long = 60_000L) {
    private var deviceId: String? = null
    private var atMs = 0L

    fun remember(deviceId: String?, output: String?, nowMs: Long) {
        this.deviceId = if (output == "me") deviceId else null
        atMs = nowMs
    }

    fun forget() {
        deviceId = null
    }

    /** 되살려도 되면 true (한 번만) */
    fun take(deviceId: String?, nowMs: Long): Boolean {
        val ok = deviceId != null && deviceId == this.deviceId && nowMs - atMs <= windowMs
        forget()
        return ok
    }
}
