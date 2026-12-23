package sim.logic

import app.audiobridge.audio.CalibrationBook
import app.audiobridge.audio.DelayCoordinator
import app.audiobridge.audio.DelaySchedule
import app.audiobridge.audio.OffsetGate
import app.audiobridge.audio.PlaybackClock
import app.audiobridge.audio.PlayoutScheduler
import app.audiobridge.audio.SwitchFader
import app.audiobridge.audio.SyncCalibration
import app.audiobridge.audio.SyncChirp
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
    hearing()
    reference()
    delays()
    delaySwitch()
    tcpPipe()
    println(if (failed == 0) "전체 통과" else "실패 ${failed}개")
    exitProcess(if (failed == 0) 0 else 1)
}

/** sim/pairing/Program.cs의 "지연 바꾸기"와 같은 시험 — 두 판이 같은 결과를 내야 한다 */
private fun delaySwitch() {
    println("[지연 바꾸기]")
    val s = DelaySchedule(200)
    s.change(210, 1_000_000)
    check("정한 시각 전 소리는 옛 지연, 그 시각부터 새 지연", s.at(999_999) == 200 && s.at(1_000_000) == 210)
    s.change(230, 2_000_000)
    check("이어진 변경도 차례로", s.at(999_999) == 200 && s.at(1_999_999) == 210 && s.at(2_000_000) == 230)
    s.change(180, 1_500_000)
    check("더 이른 시각의 새 지시가 뒤의 옛 지시를 없앤다", s.at(1_499_999) == 210 && s.at(9_000_000) == 180)
    s.change(150, null)
    check("시각이 없으면 바로 (옛 소스)", s.at(0) == 150 && s.at(9_000_000) == 150)
    repeat(100) { s.change(300 + it, 10_000_000L + it) }
    check("변경이 많이 쌓여도 마지막 값이 맞다", s.at(20_000_000) == 399)
    check("시험음보다 먼저 적용된다", DelaySchedule.LEAD_US <= SyncCalibration.LEAD_US)

    fun locked() = PlayoutScheduler(48000, 240).also { it.decide(0, 240) }
    fun run(p: PlayoutScheduler, errUs: Long) = generateSequence { p.decide(errUs, 240) }.takeWhile { it.kind != PlayoutScheduler.Kind.PLAY }
        .take(100).map { it.kind to it.samples }.toList()
    val silence = PlayoutScheduler.Kind.SILENCE; val skip = PlayoutScheduler.Kind.SKIP
    check("10ms 늦추면 잡음과 상관없이 정확히 480샘플 무음",
        listOf(-9_500L, -10_000L, -10_500L).all { e -> locked().let { it.step(10_000); it.decide(e, 240).samples + it.decide(e + 5_000, 240).samples == 480 && it.decide(0, 240).kind == PlayoutScheduler.Kind.PLAY } })
    check("7ms 당기면 정확히 336샘플 건너뜀", locked().let { it.step(-7_000); run(it, 0) } == listOf(skip to 240, skip to 96))
    check("늦췄다 바로 당기면 서로 지운다", locked().let { it.step(10_000); it.step(-10_000); run(it, 0) }.isEmpty())
    check("맞추기 전에는 맞추면서 반영한다", PlayoutScheduler(48000, 240).let { it.step(10_000); it.decide(-2_000, 240).let { d -> d.kind == silence && d.samples == 96 } })

    fun pcm(n: Int) = ByteArray(n * 4) { if (it % 2 == 0) 0x10 else 0x27 } // 10,000
    fun at(b: ByteArray, j: Int) = (b[j * 4].toInt() and 0xFF) or (b[j * 4 + 1].toInt() shl 8)
    val fader = SwitchFader(2, 48000)
    val out = pcm(240).also { fader.apply(it, it.size, fadeOut = true) }
    check("끊기기 전 3ms를 줄여 0으로 끝낸다", at(out, 95) == 10_000 && at(out, 168) in 4_800..5_200 && at(out, 239) == 0)
    fader.startIn()
    val a = pcm(100).also { fader.apply(it, it.size, fadeOut = false) }; val b = pcm(100).also { fader.apply(it, it.size, fadeOut = false) }
    check("끊긴 뒤 3ms는 조각이 나뉘어도 이어서 키운다", at(a, 0) == 0 && at(a, 72) in 4_800..5_200 && at(b, 0) in 6_800..7_100 && at(b, 50) == 10_000)
    val plain = pcm(240).also { fader.apply(it, it.size, fadeOut = false) }
    check("평소에는 건드리지 않는다", plain.contentEquals(pcm(240)))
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

private fun hearing() {
    println("[시험음 찾기]")
    val fs = 48_000
    val template = SyncChirp.template(fs)
    // 시험음(시작 샘플, 크기)들과 잡음을 섞은 0.5초 녹음. 휴대폰처럼 16비트로 끊는다
    fun recording(seed: Int, noise: Double, vararg tones: Pair<Double, Double>): FloatArray {
        val rng = kotlin.random.Random(seed)
        return FloatArray(fs / 2) { i ->
            val v = tones.sumOf { (at, gain) -> gain * SyncChirp.value((i - at) * 1e6 / fs) } + rng.nextDouble(-1.0, 1.0) * noise
            (Math.round(v * 32_768) / 32_768.0).toFloat()
        }
    }
    fun find(x: FloatArray) = SyncChirp.find(x, template, 0, x.size)
    fun near(at: Double?, want: Double, samples: Double) = at != null && kotlin.math.abs(at - want) <= samples
    check("보통 크기를 0.02ms 안으로 찾는다", (1..5).all { near(find(recording(it, 0.002, 9_000.4 to 0.3)), 9_000.4, 1.0) })
    check("시험음의 0.3%로 작아도 또렷하면 찾는다", (1..5).all { near(find(recording(it, 0.0003, 9_000.0 to 0.003)), 9_000.0, 3.0) })
    check("5ms 뒤에 튕긴 소리가 두 배 커도 먼저 온 것을 고른다", (1..5).all { near(find(recording(it, 0.002, 9_000.0 to 0.1, 9_240.0 to 0.2)), 9_000.0, 2.0) })
    check("먼저 온 소리가 튕긴 소리의 15%뿐이어도 먼저 온 것을 고른다", (1..5).all { near(find(recording(it, 0.002, 9_000.0 to 0.03, 9_240.0 to 0.2)), 9_000.0, 3.0) })
    check("잡음뿐이면 못 들은 것이다", (1..20).all { find(recording(it, 0.05)) == null })
    check("소리 없는 녹음도 못 들은 것이다", find(FloatArray(fs / 2)) == null)

    check("스피커마다 다섯 번 낸다", SyncCalibration.ROUNDS == 5)
    val at = List(5) { SyncCalibration.toneAtUs(0, 1, 0, it) }
    // 회차마다 예약보다 200ms 뒤에서 [offMs]만큼 더 벗어나 들린 녹음. null이면 그 회차는 소리가 없다
    fun late(vararg offMs: Double?): Double? {
        val x = FloatArray(fs * 7 / 2)
        for ((r, off) in offMs.withIndex()) if (off != null) {
            val from = (at[r] / 1e6 + 0.2 + off / 1000) * fs
            for (i in from.toInt() until from.toInt() + template.size) x[i] += (0.2 * SyncChirp.value((i - from) * 1e6 / fs)).toFloat()
        }
        val rng = kotlin.random.Random(1)
        for (i in x.indices) x[i] += (rng.nextDouble(-1.0, 1.0) * 0.001).toFloat()
        return SyncCalibration.measureLateUs(x, 0.0, fs, at, 200_000.0, template)
    }
    check("다섯 번이 비슷하면 가운데 값", near(late(1.0, 1.4, 1.2, 1.3, 1.1), 201_200.0, 50.0))
    check("두 번 엉뚱하게 들려도 나머지 셋을 따른다", late(1.0, 90.0, 1.2, -70.0, 1.1).let { it != null && it in 200_900.0..201_300.0 })
    check("두 번 안 들려도 나머지 셋을 따른다", late(1.0, null, 1.2, null, 1.1).let { it != null && it in 200_900.0..201_300.0 })
    check("두 번만 맞으면 우연일 수 있으니 못 들은 것이다", late(1.0, 1.1, -80.0, 40.0, 90.0) == null)
    check("세 번이 1ms 안에 모이지 않으면 못 들은 것이다", late(1.0, 2.2, 3.4, -80.0, 90.0) == null)
    check("제각각이면 못 들은 것이다", late(-80.0, -30.0, 10.0, 50.0, 90.0) == null)
    check("두 번만 들리면 못 들은 것이다", late(null, 1.0, null, 1.1, null) == null)
}

/** 논문용 파이썬 구현이 앱과 같은 답을 내는지 맞춰 보는 값. 난수 대신 선형 합동식을 써서 어느 언어에서든 같은 녹음이 나온다 */
private fun reference() {
    val fs = 48_000
    val template = SyncChirp.template(fs)
    var x = 20_261_223L
    fun uniform(): Double { x = (x * 1_103_515_245L + 12_345L) and 0x7fffffffL; return x / 2_147_483_648.0 }
    val found = List(40) {
        val at = 3_000 + uniform() * 15_000
        val direct = 0.002 + uniform() * 0.1; val echo = uniform() * 0.4; val gap = uniform() * 1_300; val noise = uniform() * uniform() * 0.3
        val rec = FloatArray(26_400) { i ->
            (direct * SyncChirp.value((i - at) * 1e6 / fs) + echo * SyncChirp.value((i - at - gap) * 1e6 / fs) + (uniform() * 2 - 1) * noise).toFloat()
        }
        SyncChirp.find(rec, template, 0, rec.size)
    }
    println("@@find " + found.joinToString(",") { if (it == null) "null" else "%.4f".format(java.util.Locale.ROOT, it) })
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
