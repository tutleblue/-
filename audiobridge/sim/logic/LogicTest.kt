package sim.logic

import app.audiobridge.audio.CalibrationBook
import app.audiobridge.audio.DelayCoordinator
import app.audiobridge.audio.OffsetGate
import app.audiobridge.audio.PlaybackClock
import app.audiobridge.net.Pairing
import app.audiobridge.net.ReconnectPolicy
import app.audiobridge.net.ReconnectPolicy.Next
import app.audiobridge.net.Refusal
import app.audiobridge.net.ResumeMemory
import app.audiobridge.net.SpeakerRoute
import app.audiobridge.net.SpeakerRoutes
import app.audiobridge.net.TcpAudioPipe
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.exitProcess

// 연결 관리·보정·시계 변환 판단의 시험. 앱의 실제 소스를 그대로 컴파일한다. 실행: bash audiobridge/sim/logic/run.sh

private var failed = 0
private fun check(name: String, ok: Boolean) {
    println("[${if (ok) "OK  " else "FAIL"}] $name")
    if (!ok) failed++
}

private fun await(what: () -> Boolean): Boolean {
    repeat(300) {
        if (what()) return true
        Thread.sleep(10)
    }
    return false
}

fun main() {
    clock()
    routes()
    reconnect()
    pairing()
    calibration()
    delays()
    tcpPipe()
    println(if (failed == 0) "전체 통과" else "실패 ${failed}개")
    exitProcess(if (failed == 0) 0 else 1)
}

private fun clock() {
    println("[재생 시각 변환]")
    val slept = 3 * 3600 * 1_000_000L
    val mono = 5_000_000_000L
    val boot = mono + slept
    // 10ms 전에 4,800번째 샘플이 나왔고, 지금까지 7,200개를 썼다 → 다음 샘플은 40ms 뒤
    val at = PlaybackClock.fromTimestamp(4800, mono - 10_000, 7200, 48000, mono, boot)
    check("3시간 잠든 폰에서도 다음 샘플은 40ms 뒤", at == boot + 40_000)
    check("1초 넘게 오래된 값은 버린다", PlaybackClock.fromTimestamp(4800, mono - 1_500_000, 7200, 48000, mono, boot) == null)
    check("쓴 것보다 많이 재생했다는 값은 버린다", PlaybackClock.fromTimestamp(9000, mono, 7200, 48000, mono, boot) == null)
    check("헤드 위치만으로 계산", PlaybackClock.fromHead(4800, 7200, 48000, boot) == boot + 50_000)

    val gate = OffsetGate(1_000_000)
    check("동기 전에는 기다린다", gate.resolve(null, 100, 1_000) == null && gate.resolve(null, 100, 900_000) == null)
    check("동기가 맞으면 바로 그 값", gate.resolve(777, 100, 900_001) == 777L)
    val old = gate.resolve(null, 100, 1_001_000)
    check("1초가 지나면 도착 기준, 그 뒤로 고정", old == 1_000_900L && gate.resolve(null, 5_000, 2_000_000) == old)
}

private fun routes() {
    println("[스피커별 전송 방식]")
    val a = SpeakerRoute(1, "10.0.0.2")
    val b = SpeakerRoute(2, "10.0.0.3")
    check("한 대면 TCP로 시작", SpeakerRoutes.toStart(listOf(a), true) == listOf(a) && a.tcp)
    check("응답 전에는 보낼 곳이 없다", SpeakerRoutes.tcpTarget(listOf(a)) == null)
    a.onOk(-1, 48553)
    check("TCP 목적지", SpeakerRoutes.tcpTarget(listOf(a))?.addr?.port == 48553 && SpeakerRoutes.udpTargets(listOf(a)).isEmpty())
    check("이미 시작한 스피커에는 다시 요청하지 않는다", SpeakerRoutes.toStart(listOf(a), true).isEmpty())

    a.channel = 1
    a.gain = 40
    check("두 대가 되면 첫 스피커도 UDP로 다시 시작", SpeakerRoutes.toStart(listOf(a, b), true) == listOf(a, b) && !a.tcp && !b.tcp)
    check("바꾸기 전 요청의 늦은 TCP 응답은 무시", !a.onOk(-1, 48553) && !a.ready)
    a.onOk(48553, -1)
    b.onOk(48553, -1)
    val t = SpeakerRoutes.udpTargets(listOf(a, b))
    check("두 대 모두 UDP 목적지, 좌우 설정 유지", t.size == 2 && t[0].channel == 1 && SpeakerRoutes.tcpTarget(listOf(a, b)) == null)

    a.stop() // 연결 끊김
    check("한 대가 끊겨도 다른 스피커는 그대로", SpeakerRoutes.udpTargets(listOf(a, b)).map { it.addr.hostString } == listOf("10.0.0.3"))
    check("끊겨도 볼륨·좌우 설정이 남는다", a.gain == 40 && a.channel == 1)
    check("남은 한 대를 TCP로 되돌리지 않는다 (소리가 끊기므로)", SpeakerRoutes.toStart(listOf(b), true).isEmpty())
    check("다시 붙으면 그 스피커만 UDP로 시작", SpeakerRoutes.toStart(listOf(a, b), true) == listOf(a) && !a.tcp)
    check("멈춘 뒤 온 응답은 무시", run { a.stop(); !a.onOk(48553, -1) })
}

private fun reconnect() {
    println("[재연결]")
    check("끊기면 다시 연결", ReconnectPolicy.next(null, true, 1, true) == Next.RETRY)
    check("처음 연결에 실패해도 다시 시도 (Wi-Fi Direct 직후)", ReconnectPolicy.next(null, false, 1, false) == Next.RETRY)
    check("5번까지", ReconnectPolicy.next(null, true, 5, false) == Next.RETRY && ReconnectPolicy.next(null, true, 6, false) == Next.END)
    check("다른 스피커가 있으면 그 스피커만 뺀다", ReconnectPolicy.next(null, true, 6, true) == Next.DROP)
    check("PC가 거절하면 다시 묻지 않는다", ReconnectPolicy.next(Refusal.DENIED, true, 1, false) == Next.END)
    check("처음부터 사용 중이면 그만", ReconnectPolicy.next(Refusal.BUSY, false, 1, false) == Next.END)
    check("재연결 중 사용 중이면 옛 연결이 정리되기를 기다린다", ReconnectPolicy.next(Refusal.BUSY, true, 1, false) == Next.RETRY)

    val m = ResumeMemory(60_000)
    m.remember("phone-1", "me", 0)
    check("다른 기기는 되살리지 않는다", !m.take("phone-2", 1_000))
    m.remember("phone-1", "me", 0)
    check("같은 기기가 곧 돌아오면 한 번만 되살린다", m.take("phone-1", 30_000) && !m.take("phone-1", 30_001))
    m.remember("phone-1", "me", 0)
    check("1분이 지나면 다시 고른다", !m.take("phone-1", 61_000))
    m.remember("phone-1", "peer", 0)
    check("이 기기 소리를 보내는 선택은 되살리지 않는다", !m.take("phone-1", 1_000))
    m.remember(null, "me", 0)
    check("식별자가 없는 옛 앱은 되살리지 않는다", !m.take(null, 1_000))
}

private fun pairing() {
    println("[PC 연결 허용]")
    check("윈도우와 같은 HMAC 값", Pairing.proof("0123456789abcdef", "nonce-1") == "aec9dd9b32e650dcb3b13b97830239db0ab0eedd3fd3ad9b3a676e5526ab9b35")
}

private fun calibration() {
    println("[장치별 보정값]")
    val saved = HashMap<String, Long>()
    saved["speaker"] = 12_000
    val book = CalibrationBook({ saved[it] }, { d, us -> saved[d] = us }, 300_000)
    check("폰 스피커 값으로 시작", book.currentUs == 12_000L)
    check("안 맞춘 장치로 바뀌면 0으로 두고 알린다", book.switchTo("bt:버즈") && book.currentUs == 0L)
    check("같은 장치면 다시 알리지 않는다", !book.switchTo("bt:버즈"))
    book.set(5_000)
    check("폰 스피커 값은 그대로", !book.switchTo("speaker") && book.currentUs == 12_000L)
    check("맞춰 둔 장치로 바뀌면 그 값", !book.switchTo("bt:버즈") && book.currentUs == 5_000L)
    book.set(999_999)
    check("상한", book.currentUs == 300_000L)
    val fresh = CalibrationBook({ null }, { _, _ -> }, 300_000)
    check("한 번도 안 맞췄으면 알리지 않는다", !fresh.switchTo("wired"))
}

private fun delays() {
    println("[공통 지연]")
    val c = DelayCoordinator(250)
    c.report(1, 400, 0)
    check("필요 지연이 크면 바로 늘린다", c.currentMs == 400)
    c.remove(1)
    check("뺀 스피커의 값은 잊는다", c.report(2, 100, 1_000) == null && c.report(2, 100, 21_001) == 100)
}

/** 진짜 localhost 소켓으로 TCP 통로를 바꾸고 끊어 본다. */
private fun tcpPipe() {
    println("[TCP 소리 통로]")
    val local = InetAddress.getLoopbackAddress()
    val lost = AtomicInteger()
    val pipe = TcpAudioPipe(500) { lost.incrementAndGet() }
    val data = ByteArray(1000) { 7 }
    pipe.write(data, data.size)
    check("통로가 없으면 버리고 넘어간다", lost.get() == 0)

    ServerSocket(0, 1, local).use { server ->
        pipe.setTarget(InetSocketAddress(local, server.localPort))
        val peer = server.accept()
        val got = AtomicInteger()
        Thread { runCatching { val b = ByteArray(4096); while (true) { val n = peer.getInputStream().read(b); if (n < 0) break; got.addAndGet(n) } } }
            .apply { isDaemon = true }.start()
        check("접속하면 흐른다", await { pipe.write(data, data.size); got.get() >= data.size })

        pipe.setTarget(null)
        check("목적지를 빼면 상대 쪽도 닫힌다", await { runCatching { peer.getInputStream().read() == -1 }.getOrDefault(true) })
        pipe.write(data, data.size)
        check("일부러 뺀 것은 끊김으로 알리지 않는다", lost.get() == 0)
    }

    ServerSocket(0, 1, local).use { server ->
        pipe.setTarget(InetSocketAddress(local, server.localPort))
        val peer = server.accept()
        // 상대가 읽지 않으면 쓰기가 막힌다 — 목적지를 빼면 풀려야 소리 담기가 계속된다
        val wrote = AtomicInteger()
        val writer = Thread { repeat(20_000) { pipe.write(data, data.size); wrote.incrementAndGet() } }.apply { isDaemon = true; start() }
        var last = -1
        await { val now = wrote.get(); val stuck = now > 0 && now == last; last = now; if (!stuck) Thread.sleep(50); stuck }
        val stuckAt = wrote.get()
        pipe.setTarget(null)
        writer.join(3000)
        check("막힌 쓰기가 목적지를 빼면 풀린다 ($stuckAt → ${wrote.get()})", !writer.isAlive && stuckAt < 20_000 && lost.get() == 0)
        peer.close()
    }

    val gone = ServerSocket(0, 1, local).let { val p = it.localPort; it.close(); p }
    pipe.setTarget(InetSocketAddress(local, gone))
    check("접속하지 못하면 한 번 알린다", await { lost.get() == 1 })

    ServerSocket(0, 1, local).use { server ->
        pipe.setTarget(InetSocketAddress(local, server.localPort))
        server.accept().close()
        check("쓰다가 끊기면 알린다", await { pipe.write(data, data.size); lost.get() == 2 })
    }
    pipe.close()
}
