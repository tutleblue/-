package app.audiobridge.net

import android.os.SystemClock
import app.audiobridge.audio.ModeAPlayer
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * 수신(서버) 측 컨트롤 채널 (PROTOCOL.md §2) — 폰이 PC companion처럼 연결을 받는다.
 * 앱이 켜져 있는 동안 상시 대기하며, 프로토콜 처리만 담당하고 정책은 [Callbacks]로 위임한다.
 * 동시에 한 세션만 허용, 사용 중이면 새 접속을 정중히 거절한다.
 * 같은 기기가 다시 붙는 경우(Wi-Fi가 끊겼다 돌아옴)만 옛 연결의 자리를 넘겨받는다.
 */
class ControlServer(
    private val nameProvider: () -> String,
    private val port: Int,
    private val audioPort: Int,
    private val callbacks: Callbacks,
) {
    interface Callbacks {
        /** 이미 다른 연결을 사용 중인가 (신규 접속 거절 기준) */
        fun isBusy(): Boolean
        /** [deviceId] 상대 앱의 식별자 (옛 버전이면 null) */
        fun onPeerConnected(name: String, host: String, deviceId: String?)
        /** [byPeer] 상대가 직접 끊었으면 true, 뜻하지 않게 끊겼으면 false */
        fun onPeerClosed(byPeer: Boolean)
        /** 상대의 역할 선택 원문("self"/"other"/"none") */
        fun onPeerRole(rawOutput: String)
        /** 상대가 "내(서버) 소리를 보내 달라"고 요청 — 응답은 엔진이 sendToPeer로 */
        fun onModeAStart(udpPort: Int, tcp: Boolean)
        fun onModeAStop()
        /** 상대가 보내는 소리를 이 기기에서 재생해도 되는가 (사용자 동의 일치 여부) */
        fun canPlay(): Boolean
        /** 재생을 막 시작하려 한다 — 시계 동기를 새로, 바로 시작해야 한다 */
        fun onPlayStarting()
        fun onPlaying(playing: Boolean)
        fun onLevel(level: Float)
        fun onError(msg: String)
        /** 소리가 나오는 장치가 정해지거나 바뀜 (폰 스피커, 이어폰 등) */
        fun onOutput(key: String, label: String)

        /** 시계 동기 응답 수신 (내가 보낸 질의의 에코) */
        fun onClkReply(t0: Long, t1: Long)
        /**
         * 공통 지연 지시값(ms, 없으면 -1) — modeB start와, 소스가 바꿀 때("delay") 호출됨.
         * [atSourceUs]: 이 소스 시각에 녹음된 소리부터 쓴다. null이면 바로.
         */
        fun onPlayDelay(delayMs: Int, atSourceUs: Long?)
        /** 스피커 소리 맞추기로 소스가 정해 준 이 기기의 음향 보정값 */
        fun onSyncCalibration(us: Long)
        /** 재생 스케줄용 파라미터 제공 */
        fun playbackDelayMs(sourceUs: Long): Int
        fun playbackExtraDelayMs(): Int
        fun playbackCalibrationUs(): Long
        fun playbackOffsetUs(): Long?
    }

    private var serverSocket: ServerSocket? = null
    @Volatile private var running = false
    @Volatile private var session: Session? = null
    private val sessionLock = Any()
    private val greeting = java.util.concurrent.atomic.AtomicInteger()

    fun start(): Boolean {
        val s = try {
            ServerSocket(port)
        } catch (_: Exception) {
            return false
        }
        serverSocket = s
        running = true
        thread(name = "ab-srv-accept") {
            while (running) {
                val client = try {
                    s.accept()
                } catch (_: Exception) {
                    return@thread
                }
                // 받을지는 인사(hello)를 보고 정한다. 인사 없이 붙어만 있는 접속은 몇 개까지만 둔다.
                if (greeting.incrementAndGet() > MAX_GREETING) {
                    greeting.decrementAndGet()
                    runCatching { client.close() }
                    continue
                }
                Session(client).start()
            }
        }
        return true
    }

    fun stop() {
        running = false
        session?.close()
        session = null
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    fun sendToPeer(obj: JSONObject): Boolean = session?.send(obj) ?: false

    fun stopPlaying() {
        session?.stopPlayer()
    }

    fun closeSession() {
        session?.close()
    }

    private companion object {
        const val MAX_GREETING = 8
        const val HELLO_TIMEOUT_MS = 5000
    }

    private inner class Session(private val socket: Socket) {
        private var greeted = false
        @Volatile private var byPeer = false
        @Volatile var deviceId: String? = null
            private set
        @Volatile private var closed = false
        @Volatile private var lastPong = SystemClock.elapsedRealtime()
        @Volatile private var helloDone = false
        @Volatile private var gain = 1f // 원격 볼륨 (소스가 vol 메시지로 지정)
        private var writer: BufferedWriter? = null
        @Volatile private var player: ModeAPlayer? = null

        fun start() {
            thread(name = "ab-srv-read") { readLoop() }
        }

        private fun readLoop() {
            try {
                socket.tcpNoDelay = true
                socket.soTimeout = HELLO_TIMEOUT_MS
                writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                startPing()
                startNeedReports()
                while (!closed) {
                    val line = reader.readLine() ?: break
                    if (line.length > 4096) break
                    val obj = runCatching { JSONObject(line) }.getOrNull() ?: continue
                    if (!helloDone && obj.optString("type") != "hello") {
                        if (obj.optString("type") == "bye") break
                        continue
                    }
                    handle(obj)
                }
            } catch (_: Exception) {
                // 연결 끊김
            }
            endGreeting()
            close()
        }

        private fun endGreeting() {
            if (greeted) return
            greeted = true
            greeting.decrementAndGet()
        }

        /** 이 연결을 쓰기로 한다. 다른 기기가 쓰는 중이면 false. */
        private fun adopt(): Boolean {
            val old = synchronized(sessionLock) {
                val cur = session
                val sameDevice = cur != null && deviceId != null && cur.deviceId == deviceId
                if (!sameDevice && (cur != null || callbacks.isBusy())) return false
                session = this
                cur
            }
            old?.close()
            return true
        }

        private fun handle(m: JSONObject) {
            when (m.optString("type")) {
                "hello" -> {
                    if (m.optInt("version", -1) != Protocol.VERSION) {
                        send(JSONObject().put("type", "error").put("message", "앱 버전이 서로 달라요 — 업데이트해 주세요"))
                        close()
                        return
                    }
                    if (helloDone) return
                    deviceId = m.optString("deviceId").takeIf { it.length in 8..64 }
                    if (!adopt()) {
                        send(
                            JSONObject().put("type", "error").put("code", "busy")
                                .put("message", "상대 기기가 이미 다른 연결을 사용 중이에요")
                        )
                        close()
                        return
                    }
                    endGreeting()
                    socket.soTimeout = 20000
                    send(
                        JSONObject().put("type", "hello").put("name", nameProvider())
                            .put("version", Protocol.VERSION).put("kind", "phone")
                    )
                    helloDone = true
                    callbacks.onPeerConnected(
                        m.optString("name", "기기").take(40),
                        socket.inetAddress.hostAddress ?: "",
                        deviceId,
                    )
                }
                "ping" -> send(JSONObject().put("type", "pong"))
                "pong" -> lastPong = SystemClock.elapsedRealtime()
                "clk" ->
                    if (!m.has("t1")) {
                        send(m.put("t1", SystemClock.elapsedRealtimeNanos() / 1000))
                    } else {
                        callbacks.onClkReply(m.optLong("t0", 0), m.optLong("t1", 0))
                    }
                "bye" -> {
                    byPeer = true
                    close()
                }
                "role" -> callbacks.onPeerRole(m.optString("output", "none"))
                "vol" -> gain = (m.optInt("gain", 100).coerceIn(0, 100)) / 100f
                "modeA" -> when (m.optString("action")) {
                    "start" -> callbacks.onModeAStart(
                        m.optInt("udpPort", Protocol.DEFAULT_MODE_A_PORT),
                        m.optString("transport", "udp") == "tcp",
                    )
                    "stop" -> {
                        send(JSONObject().put("type", "modeA").put("status", "ok"))
                        callbacks.onModeAStop()
                    }
                }
                "modeB" -> handleModeB(m)
                "delay" -> callbacks.onPlayDelay(m.optInt("ms", -1), m.optLong("at", 0L).takeIf { it > 0 })
                "sync" -> handleSync(m)
            }
        }

        private fun handleModeB(m: JSONObject) {
            if (m.optString("action") == "stop") {
                stopPlayer()
                send(JSONObject().put("type", "modeB").put("status", "ok"))
                return
            }
            if (m.optString("action") != "start") return
            if (m.optInt("codec", 0) != Protocol.CODEC_PCM16) {
                send(
                    JSONObject().put("type", "modeB").put("status", "error")
                        .put("message", "지원하지 않는 오디오 형식이에요")
                )
                return
            }
            if (!callbacks.canPlay()) {
                send(
                    JSONObject().put("type", "modeB").put("status", "error")
                        .put("message", "상대 기기에서 아직 '상대 기기'를 선택하지 않았어요")
                )
                return
            }
            val tcp = m.optString("transport", "udp") == "tcp"
            val peerHost = socket.inetAddress.hostAddress ?: return
            callbacks.onPlayDelay(m.optInt("delayMs", -1), null)
            player?.stop()
            callbacks.onPlayStarting()
            val p = ModeAPlayer(
                delayMsProvider = { sourceUs -> callbacks.playbackDelayMs(sourceUs) },
                extraDelayMsProvider = { callbacks.playbackExtraDelayMs() },
                offsetUsProvider = { callbacks.playbackOffsetUs() },
                onStats = { _, level, _ -> callbacks.onLevel(level) },
                onError = { msg -> callbacks.onError(msg) },
                onOutput = { key, label -> callbacks.onOutput(key, label) },
                gainProvider = { gain },
                calibrationUsProvider = { callbacks.playbackCalibrationUs() },
            )
            val ok = if (tcp) p.startTcpServer(audioPort, peerHost) else p.startUdp(audioPort, peerHost)
            if (!ok) {
                send(
                    JSONObject().put("type", "modeB").put("status", "error")
                        .put("message", "소리 받을 통로를 열 수 없어요")
                )
                player = null
                callbacks.onPlaying(false)
                return
            }
            player = p
            send(
                JSONObject().put("type", "modeB").put("status", "ok")
                    .put(if (tcp) "tcpPort" else "udpPort", audioPort)
            )
            callbacks.onPlaying(true)
        }

        /** 스피커 소리 맞추기: 소스가 정한 시각에 시험음을 내고(재생 경로 그대로), 결과 보정값을 받는다 */
        private fun handleSync(m: JSONObject) {
            when (m.optString("action")) {
                "tones" -> {
                    val at = m.optJSONArray("at") ?: return
                    val p = player
                    for (i in 0 until minOf(at.length(), 16)) p?.scheduleSyncTone(at.optLong(i))
                    val cal = callbacks.playbackCalibrationUs()
                    send(
                        JSONObject().put("type", "sync").put("action", "ack").put("id", m.optString("id").take(64))
                            .put("calUs", cal)
                            .put("extraUs", callbacks.playbackExtraDelayMs() * 1000L + cal)
                    )
                }
                "set" -> callbacks.onSyncCalibration(m.optLong("calUs", 0L).coerceIn(0L, Protocol.MAX_CALIBRATION_US))
            }
        }

        fun stopPlayer() {
            val p = player
            player = null
            p?.stop()
            if (p != null) callbacks.onPlaying(false)
        }

        /** 재생 중이면 2초마다 "끊김 없이 쓸 수 있는 최소 공통 지연"을 소스에 보고한다 (자동 공통 지연) */
        private fun startNeedReports() {
            thread(name = "ab-srv-need") {
                while (!closed) {
                    try {
                        Thread.sleep(2000)
                    } catch (_: InterruptedException) {
                        return@thread
                    }
                    player?.needMs()?.let { send(JSONObject().put("type", "need").put("ms", it)) }
                }
            }
        }

        private fun startPing() {
            thread(name = "ab-srv-ping") {
                while (!closed) {
                    try {
                        Thread.sleep(5000)
                    } catch (_: InterruptedException) {
                        return@thread
                    }
                    if (closed) return@thread
                    send(JSONObject().put("type", "ping"))
                    if (SystemClock.elapsedRealtime() - lastPong > 15000) {
                        close()
                        return@thread
                    }
                }
            }
        }

        @Synchronized
        fun send(obj: JSONObject): Boolean {
            if (closed) return false
            return try {
                writer?.let {
                    it.write(obj.toString())
                    it.write("\n")
                    it.flush()
                    true
                } ?: false
            } catch (_: Exception) {
                close()
                false
            }
        }

        fun close() {
            if (closed) return
            closed = true
            stopPlayer()
            runCatching { socket.close() }
            val mine = synchronized(sessionLock) {
                (session === this).also { if (it) session = null }
            }
            if (mine && helloDone) callbacks.onPeerClosed(byPeer)
        }
    }
}
