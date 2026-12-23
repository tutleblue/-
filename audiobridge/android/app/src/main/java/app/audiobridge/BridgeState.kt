package app.audiobridge

import app.audiobridge.audio.CaptureSource
import app.audiobridge.net.Peer
import app.audiobridge.net.Protocol
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

enum class ConnState { DISCONNECTED, CONNECTING, CONNECTED }

/** Wi-Fi Direct로 발견된 기기. [address]는 P2P용 MAC 주소(연결 대상 식별자). */
data class P2pDevice(val name: String, val address: String)

/** [channel] 0=양쪽, 1=왼쪽, 2=오른쪽 · [gain] 0~100 */
data class SpeakerInfo(
    val id: Int,
    val name: String,
    val kind: String,
    val active: Boolean,
    /** 지금 연결돼 있다 (false면 다시 연결하는 중) */
    val up: Boolean = true,
    val channel: Int = 0,
    val gain: Int = 100,
)

/** UI와 엔진이 공유하는 관찰 가능 상태. */
object BridgeState {
    // 연결
    val conn = MutableStateFlow(ConnState.DISCONNECTED)
    /** 연결 중 화면에 보일 안내 (PC의 허용을 기다리는 중 등) */
    val connectNote = MutableStateFlow<String?>(null)
    val peerName = MutableStateFlow<String?>(null)
    val peerHost = MutableStateFlow<String?>(null)
    /** 연결된 상대 종류: "pc" 또는 "phone" */
    val peerKind = MutableStateFlow("pc")
    /** true면 상대가 나에게 접속해 온 세션(내가 서버) */
    val isServerSession = MutableStateFlow(false)

    // 내 기기
    val myName = MutableStateFlow("")

    // 역할: 소리가 나오는 곳. "me"=이 기기, "peer"=상대 기기, null=미선택
    val myOutput = MutableStateFlow<String?>(null)
    val peerOutput = MutableStateFlow<String?>(null)

    // 스트림 상태
    val listening = MutableStateFlow(false)   // 이 기기에서 재생 중
    val sending = MutableStateFlow(false)     // 이 기기 소리를 보내는 중
    val sendPending = MutableStateFlow(false) // 보내기 준비(권한 등) 중
    val level = MutableStateFlow(0f)

    // 설정
    val bSource = MutableStateFlow(CaptureSource.MIC)
    /** 공통 지연을 자동으로 정한다 (기본). 끄면 [bufferMs](사용자가 고른 값)를 쓴다 */
    val autoDelay = MutableStateFlow(true)
    /** 사용자가 고른 공통 지연 (수동 모드) */
    val bufferMs = MutableStateFlow(Protocol.DEFAULT_PLAYOUT_DELAY_MS)
    /** 지금 실제로 쓰고 있는 공통 지연 (자동이면 측정으로 바뀐다) */
    val activeDelayMs = MutableStateFlow(Protocol.AUTO_START_DELAY_MS)
    val transportTcp = MutableStateFlow(false)
    val modeAPort = MutableStateFlow(Protocol.DEFAULT_MODE_A_PORT)

    // 다대일 스피커 (내가 소스일 때 연결된 스피커들)
    val speakers = MutableStateFlow<List<SpeakerInfo>>(emptyList())
    // 공통 재생 시각보다 이 기기만 더 늦추는 보정 (ms, 0..300)
    val extraDelayMs = MutableStateFlow(0)
    /** 스피커 소리 맞추기(음향 보정)로 정해진 이 기기의 추가 지연 (µs) — 스피커 내부 처리 지연 차이를 메운다 */
    val calibrationUs = MutableStateFlow(0L)
    /** 소리가 나오는 장치 이름 — 보정값은 장치마다 따로 기억한다 */
    val outputLabel = MutableStateFlow<String?>(null)
    /** 소리가 흐르는 동안 화면을 켜 둔다 (꺼지면 Wi-Fi 절전과 화면 공유 중단이 생긴다) */
    val keepScreenOn = MutableStateFlow(true)
    /** 스피커 소리 맞추기 진행 중 */
    val calibrationRunning = MutableStateFlow(false)

    // 검색
    val discovering = MutableStateFlow(false)
    val peers = MutableStateFlow<List<Peer>>(emptyList())

    // Wi-Fi Direct (공유기 없이 폰끼리 직접 연결). 연결이 맺어지면 기존 소켓 로직 그대로 사용.
    val p2pSupported = MutableStateFlow(true)
    val p2pDiscovering = MutableStateFlow(false)
    val p2pPeers = MutableStateFlow<List<P2pDevice>>(emptyList())
    /** null=미사용, "connecting", "connected"(그룹 형성) */
    val p2pStatus = MutableStateFlow<String?>(null)

    // 알림·업데이트
    val toast = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val update = MutableStateFlow<UpdateInfo?>(null)
    val updateProgress = MutableStateFlow<Float?>(null)

    /** 엔진이 "보내기 준비(권한·화면녹화 동의)"를 UI에 요청할 때 발행 */
    val sendSetup = MutableSharedFlow<Unit>(extraBufferCapacity = 2)
    /** 스피커 소리 맞추기에 마이크 권한이 필요할 때 UI가 권한 창을 연다. */
    val calibrationPermissionRequest = MutableSharedFlow<Unit>(extraBufferCapacity = 2)

    fun notify(msg: String) {
        toast.tryEmit(msg)
    }
}
