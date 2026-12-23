package sim.room

import app.audiobridge.audio.SyncChirp
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.system.exitProcess
import sim.sync.Clk
import sim.sync.Comp
import sim.sync.Config
import sim.sync.FRAME
import sim.sync.FS
import sim.sync.HOME
import sim.sync.RECEIVERS
import sim.sync.Result
import sim.sync.Sched
import sim.sync.SrcTs
import sim.sync.Switch
import sim.sync.US_PER_SAMPLE
import sim.sync.f1
import sim.sync.f2
import sim.sync.simulate

/*
 * 방 안에서 실제로 일어날 일을 흉내 낸다. 기기·시계·Wi-Fi는 sim/sync(앱의 실제 코드)를 그대로 쓰고, 그 뒤에 Room.kt의 방을 붙인다.
 *  --check       방 계산이 공식과 맞는지
 *  --scene=0,1   "스피커 소리 맞추기"를 여러 장소에서
 *  --listen=폴더  소파에 앉은 사람에게 들리는 소리(WAV)와 room.json
 */

private var failed = 0
private fun check(name: String, ok: Boolean) {
    println("[${if (ok) "OK  " else "FAIL"}] $name")
    if (!ok) failed++
}

// ───────────────────────── 1. 방 계산 검증 ─────────────────────────

private fun checkPhysics() {
    println("[방 계산이 공식과 맞는지]")
    check("20도에서 소리 속도 343m/s", abs(Room("", P3(5.0, 4.0, 2.5), 0.2, 0.2).c - 343.2) < 0.3)
    check("0도에서 331m/s", abs(Room("", P3(5.0, 4.0, 2.5), 0.2, 0.2, tempC = 0.0).c - 331.3) < 0.1)

    val open = Room("벽 없음", P3(20.0, 20.0, 20.0), 1.0, 1.0)
    val mic = P3(10.0, 10.0, 10.0)
    fun straight(d: Double) = open.impulse(P3(10.0 + d, 10.0, 10.0), null, mic, 0.05)
    // 크기와 울림은 폰 스피커가 내는 대역에서 잰다. 딱 소리(모든 높이)로 재면 쓰지도 않는 최저음과 최고음이 값을 바꾼다
    val tone = DoubleArray(FS / 5) { SyncChirp.value((it - 1_000) * US_PER_SAMPLE) }
    fun loudness(d: Double) = 10 * log10(convolve(tone, straight(d)).sumOf { it * it })
    val drop = loudness(1.0) - loudness(2.0)
    check("거리가 두 배면 6dB 작아진다 (${f2(drop)}dB)", abs(drop - 6.02) < 0.1)

    // 앱의 시험음 검출기로 거리를 되재 본다
    val template = SyncChirp.template(FS)
    val worst = listOf(0.1, 0.5, 1.234, 3.7, 8.0).maxOf { d ->
        val heard = convolve(tone, straight(d))
        val at = SyncChirp.find(FloatArray(heard.size) { heard[it].toFloat() }, template, 0, heard.size) ?: Double.NaN
        abs((at - 1_000) / FS * open.c - d) * 1000
    }
    check("시험음으로 잰 거리와 실제 거리의 차이 최대 ${f2(worst)}mm", worst < 2)

    // 마루 반사: 손으로 계산한 길이와 비교. 벽과 천장은 멀어서 더 늦게 온다
    val hall = Room("큰 홀", P3(20.0, 20.0, 10.0), 0.3, 0.3)
    val h = hall.impulse(P3(9.0, 10.0, 1.0), null, P3(11.0, 10.0, 1.0), 0.05)
    val floorPath = sqrt(2.0 * 2.0 + 2.0 * 2.0)
    val from = ((2.0 / hall.c) * FS).toInt() + 20
    val peak = (from until h.size).maxBy { abs(h[it]) }
    check("바닥에 튕긴 소리의 도착 (${f2(peak * 1000.0 / FS)}ms, 계산 ${f2(floorPath / hall.c * 1000)}ms)", abs(peak * 1000.0 / FS - floorPath / hall.c * 1000) < 0.05)

    val plain = Room("검증용", P3(5.3, 4.1, 2.6), 0.2, 0.2)
    val rt = measuredReverbSeconds(Biquad.highPass(1_000.0).run(plain.impulse(P3(1.2, 0.9, 1.1), null, P3(3.9, 2.8, 1.5), 0.6)))
    check("울림이 사라지는 시간 ${f2(rt)}초 (Eyring 공식 ${f2(plain.eyringSeconds())}초)", abs(rt / plain.eyringSeconds() - 1) < 0.3)
}

// ───────────────────────── 2. 여러 장소에서 소리 맞추기 ─────────────────────────

/** 스피커 한 대: 자리, 향한 쪽, 곧장 오는 길이 가려진 정도 */
private class Spot(val at: P3, val axis: P3, val directLossDb: Double = 0.0, val muted: Boolean = false)

private class Scene(
    val label: String, val room: Room, val noiseDb: Double, val clatter: Boolean = false,
    /** 이 앱이 안내하는 사용법이라 반드시 잘 되어야 한다 */
    val mustWork: Boolean = false,
    /** 마이크 자리에서 도착 시각을 잘못 찾은 몫의 한계 (ms). 매번 들어야 한다 */
    val findingLimitMs: Double? = null,
    /** 한 대가 꺼져 있어 매번 '못 들음'이 나와야 한다 */
    val mustRefuse: Boolean = false,
    val place: (Random, P3, Int) -> Spot,
)

private val LIVING = Room("거실", P3(5.0, 4.0, 2.5), 0.15, 0.30)
private val BATH = Room("타일 욕실", P3(2.3, 1.7, 2.3), 0.03, 0.05)
private val CAFE = Room("카페", P3(9.0, 7.0, 3.2), 0.10, 0.20)

/** 소스 폰 둘레에 놓는다 (같은 높이). 폰은 천장 쪽 아무 데나 조금 기울어 있다 */
private fun around(rng: Random, mic: P3, i: Int, near: Double, far: Double, lossDb: Double = 0.0): Spot {
    val angle = 2 * PI * (i + rng.nextDouble(-0.3, 0.3)) / RECEIVERS.size
    val d = rng.nextDouble(near, far)
    val at = P3(mic.x + d * kotlin.math.cos(angle), mic.y + d * sin(angle), mic.z)
    return Spot(at, P3(rng.nextDouble(-0.5, 0.5), rng.nextDouble(-0.5, 0.5), 1.0).unit(), lossDb)
}

private fun anywhere(rng: Random, room: Room) =
    P3(rng.nextDouble(0.3, room.size.x - 0.3), rng.nextDouble(0.3, room.size.y - 0.3), rng.nextDouble(0.5, 1.5))

private val SCENES = listOf(
    Scene("안내대로 폰 둘레 5~20cm에 모음 · 조용한 거실", LIVING, 35.0, mustWork = true) { r, m, i -> around(r, m, i, 0.05, 0.20) },
    Scene("같은 방법 · TV 켜 둔 거실 (55dB)", LIVING, 55.0, mustWork = true) { r, m, i -> around(r, m, i, 0.05, 0.20) },
    Scene("같은 방법 · 시끄러운 카페 (70dB, 그릇 소리)", CAFE, 70.0, clatter = true, mustWork = true) { r, m, i -> around(r, m, i, 0.05, 0.20) },
    Scene("같은 방법 · 울리는 타일 욕실", BATH, 40.0, findingLimitMs = 1.0) { r, m, i -> around(r, m, i, 0.05, 0.20) },
    Scene("한 대가 책에 가려짐 (30~60cm) · 조용한 거실", LIVING, 35.0, findingLimitMs = 2.0, place = ::oneHidden),
    Scene("모으지 않고 방 여기저기 둔 채 누름 · 조용한 거실", LIVING, 35.0, findingLimitMs = 2.0, place = ::scattered),
    Scene("한 대가 꺼져 있음 · 시끄러운 카페 (70dB, 그릇 소리)", CAFE, 70.0, clatter = true, mustRefuse = true, place = ::oneMuted),
    Scene("한 대가 꺼져 있음 · 조용한 거실", LIVING, 35.0, mustRefuse = true, place = ::oneMuted),
    Scene("30~60cm로 조금 멀리 모음, 가린 것 없음 · 조용한 거실", LIVING, 35.0, findingLimitMs = 1.0) { r, m, i -> around(r, m, i, 0.30, 0.60) },
    Scene("한 대가 더 심하게 가려짐 (20dB, 30~60cm) · 조용한 거실", LIVING, 35.0, place = ::oneDeeplyHidden),
)

private fun oneHidden(rng: Random, mic: P3, i: Int) = around(rng, mic, i, 0.30, 0.60, if (i == 0) 15.0 else 0.0)

private fun oneDeeplyHidden(rng: Random, mic: P3, i: Int) = around(rng, mic, i, 0.30, 0.60, if (i == 0) 20.0 else 0.0)

private fun oneMuted(rng: Random, mic: P3, i: Int) = around(rng, mic, i, 0.05, 0.20).let { if (i == 0) Spot(it.at, it.axis, muted = true) else it }

private fun scattered(rng: Random, mic: P3, i: Int) =
    generateSequence { anywhere(rng, LIVING) }.first { (it - mic).length > 1.0 }.let { Spot(it, (mic - it).unit()) }

/** 소스 폰 마이크의 녹음. 시각은 소스 시계(µs) */
private fun record(scene: Scene, mic: P3, spots: List<Spot>, tones: List<List<Double>>, startUs: Double, n: Int, rng: Random): FloatArray {
    val ear = ambient(n, scene.noiseDb, scene.clatter, rng)
    val micRate = 1 + rng.nextDouble(-40e-6, 40e-6) // 마이크 칩의 속도 오차
    for ((i, spot) in spots.withIndex()) {
        if (spot.muted) continue
        val x = DoubleArray(n)
        for (t in tones[i]) {
            if (t.isNaN()) continue
            val from = ((t - startUs) / US_PER_SAMPLE).toInt().coerceAtLeast(0)
            for (j in from until minOf(n, from + template.size + 3)) x[j] += SyncChirp.value(startUs + j * US_PER_SAMPLE / micRate - t)
        }
        val heard = convolve(PhoneSpeaker(rng).play(x), scene.room.impulse(spot.at, spot.axis, mic, 0.35, spot.directLossDb))
        for (j in 0 until n) ear[j] += heard[j]
    }
    return phoneMic(ear)
}

private val template = SyncChirp.template(FS)
private const val TRIALS = 16

private fun runScene(scene: Scene, id: Int) {
    val errors = ArrayList<Double>(); val airOnly = ArrayList<Double>(); val finding = ArrayList<Double>()
    var notHeard = 0
    for (seed in 1..TRIALS) {
        val rng = Random(seed * 1_000 + id)
        val mic = P3(rng.nextDouble(0.7, scene.room.size.x - 0.7), rng.nextDouble(0.7, scene.room.size.y - 0.7), 0.75)
        val spots = RECEIVERS.indices.map { scene.place(rng, mic, it) }
        val r = simulate(Config(HOME, 300, SrcTs.HW, Sched.SAMPLE, Comp.MEASURED, 24, seed = seed,
            mic = { tones, start, n -> record(scene, mic, spots, tones, start, n, rng) }))
        if (!r.calibrated) { notHeard++; continue }
        errors += (r.alignUs.max() - r.alignUs.min()) / 1000
        val airUs = spots.map { (it.at - mic).length / scene.room.c * 1e6 }
        airOnly += (airUs.max() - airUs.min()) / 1000
        // 마이크 자리에서는 거리까지 합쳐 모두 같은 때 닿아야 한다. 거기서 벗어난 만큼이 도착 시각을 잘못 찾은 몫이다
        finding += r.alignUs.zip(airUs) { a, d -> a + d }.let { (it.max() - it.min()) / 1000 }
    }
    errors.sort(); airOnly.sort(); finding.sort()
    fun mid(a: List<Double>) = if (a.isEmpty()) Double.NaN else a[a.size / 2]
    val worst = errors.lastOrNull() ?: Double.NaN
    val before = RECEIVERS.maxOf { it.dspUs } - RECEIVERS.minOf { it.dspUs }
    println("${scene.label}\n    못 들음 $notHeard/${TRIALS}번 · 맞춘 뒤 남은 어긋남 중앙값 ${f2(mid(errors))}ms, 가장 나쁨 ${f2(worst)}ms " +
        "(맞추기 전 ${f1(before / 1000)}ms, 거리 차이 중앙값 ${f2(mid(airOnly))}ms, 도착 시각을 잘못 찾은 몫 중앙값 ${f2(mid(finding))}ms / 가장 나쁨 ${f2(finding.lastOrNull() ?: Double.NaN)}ms)")
    println("@@scene {\"label\":\"${scene.label}\",\"trials\":$TRIALS,\"notHeard\":$notHeard,\"median\":${num(mid(errors))},\"worst\":${num(worst)},\"air\":${num(mid(airOnly))},\"finding\":${num(mid(finding))},\"findingWorst\":${num(finding.lastOrNull() ?: Double.NaN)}}")
    if (scene.mustWork) check("안내대로 하면 매번 듣고 1ms 안으로 맞춘다", notHeard == 0 && worst <= 1.0)
    scene.findingLimitMs?.let { check("매번 듣고, 도착 시각을 ${f1(it)}ms 안으로 찾는다", notHeard == 0 && finding.last() <= it) }
    if (scene.mustRefuse) check("꺼진 스피커를 들었다고 착각하지 않는다", notHeard == TRIALS)
}

private fun num(x: Double) = if (x.isNaN()) "null" else "%.3f".format(java.util.Locale.ROOT, x)

// ───────────────────────── 3. 소파에서 듣기 ─────────────────────────

private val HOME_SPOTS = listOf(P3(0.4, 0.4, 0.9), P3(4.6, 0.4, 0.9), P3(2.5, 3.7, 1.2))
private val SOFA = P3(2.2, 2.6, 1.1)
private const val FROM_S = 24
private const val LISTEN_S = 10

/** 저음이 없는 폰 스피커로도 어긋남이 잘 들리는 곡: 0.5초마다 '딱' 소리와 짧은 멜로디 */
private fun music(): DoubleArray {
    val x = DoubleArray(LISTEN_S * FS)
    val notes = listOf(523.25, 659.25, 783.99, 1046.5, 783.99, 659.25, 587.33, 698.46, 880.0, 1174.66, 880.0, 698.46)
    fun hit(at: Double, seconds: Double, amp: Double, decay: Double, freqs: List<Double>) {
        val s = (at * FS).toInt()
        for (i in s until minOf(x.size, s + (seconds * FS).toInt())) {
            val t = (i - s).toDouble() / FS
            x[i] += amp * exp(-t / decay) * freqs.withIndex().sumOf { (h, f) -> sin(2 * PI * f * t) / (h + 1) }
        }
    }
    var beat = 0
    while (beat * 0.5 < LISTEN_S) {
        hit(beat * 0.5, 0.05, 0.35, 0.006, listOf(1_800.0, 2_700.0))
        val note = notes[beat % notes.size]
        hit(beat * 0.5 + 0.25, 0.4, 0.18, 0.12, listOf(note, 2 * note, 3 * note))
        beat++
    }
    return x
}

/** 프레임마다 실제로 소리 난 시각([emission], µs)대로 스피커의 소리를 다시 짜 맞춘다 */
private fun played(emission: DoubleArray, song: DoubleArray, originUs: Double, n: Int, fade: Boolean): DoubleArray {
    val out = DoubleArray(n)
    val k0 = FROM_S * FS / FRAME
    val fadeLen = FS * 3 / 1000
    var end = 0; var lastK = -1; var fadeInFrom = -1
    for (k in k0 until minOf(emission.size, k0 + song.size / FRAME)) {
        val e = emission[k]
        if (e.isNaN()) continue
        val start = (e - originUs) / US_PER_SAMPLE
        val from = maxOf(ceil(start).toInt(), end, 0)
        // 잃어버린 프레임은 자리만 비므로 빼고, 지연이 바뀌어 어긋난 자리만 앱처럼 줄였다 키운다
        val jumped = lastK >= 0 && abs(start - end - (k - lastK - 1) * FRAME) > 24
        if (fade && jumped) {
            for (i in 0 until minOf(fadeLen, end)) out[end - 1 - i] *= i / fadeLen.toDouble()
            fadeInFrom = from
        }
        for (i in from until minOf(n, ceil(start + FRAME).toInt())) {
            val p = (k - k0) * FRAME + (i - start)
            val a = floor(p).toInt()
            if (a < 0 || a + 1 >= song.size) continue
            var v = song[a] + (song[a + 1] - song[a]) * (p - a)
            if (fadeInFrom >= 0 && i - fadeInFrom < fadeLen) v *= (i - fadeInFrom) / fadeLen.toDouble()
            out[i] = v
            end = i + 1
        }
        lastK = k
    }
    return out
}

private fun writeWav(file: File, left: DoubleArray, right: DoubleArray, gain: Double) {
    val data = java.nio.ByteBuffer.allocate(44 + left.size * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    data.put("RIFF".toByteArray()).putInt(36 + left.size * 4).put("WAVEfmt ".toByteArray()).putInt(16)
        .putShort(1).putShort(2).putInt(FS).putInt(FS * 4).putShort(4).putShort(16).put("data".toByteArray()).putInt(left.size * 4)
    for (i in left.indices) for (v in doubleArrayOf(left[i], right[i]))
        data.putShort((v * gain * 32_767).toInt().coerceIn(-32_768, 32_767).toShort())
    file.writeBytes(data.array())
}

private fun listen(dir: File) {
    dir.mkdirs()
    println("[소파에서 듣기] ${LIVING.label} ${LIVING.size.x}×${LIVING.size.y}m, 스피커 세 대")
    val near = SCENES[0]
    fun run(comp: Comp = Comp.NONE, old: Boolean = false, switch: Switch = Switch.NEW, script: List<Pair<Double, Int>> = emptyList(), atSofa: Boolean = false): Result {
        val rng = Random(42)
        // 스피커를 소스 폰 옆에 모으거나, 스피커는 제자리에 두고 소스 폰을 듣는 자리에 놓는다
        val mic = if (atSofa) SOFA else P3(2.5, 2.0, 0.75)
        val spots = RECEIVERS.indices.map { if (atSofa) Spot(HOME_SPOTS[it], (P3(2.5, 2.0, 1.0) - HOME_SPOTS[it]).unit()) else near.place(rng, mic, it) }
        return simulate(Config(HOME, 300, SrcTs.HW, Sched.SAMPLE, comp, FROM_S + LISTEN_S + 6, seed = 7, switch = switch, delayScript = script,
            mixedClocks = old, gate = !old, clk = if (old) Clk.V210 else Clk.NEW,
            mic = { tones, start, n -> record(near, mic, spots, tones, start, n, rng) }))
    }
    val script = listOf(FROM_S + 2.0 to 310, FROM_S + 4.5 to 340, FROM_S + 7.0 to 300)
    val cases = listOf(
        Triple("old-slept", "v2.10.25, 몇 시간 켜 둔 폰", run(old = true)),
        Triple("before", "v2.11, 소리 맞추기 전", run()),
        Triple("after", "v2.11, 소리 맞춘 뒤", run(Comp.MEASURED)),
        Triple("after-sofa", "v2.11, 소스 폰을 소파에 두고 맞춘 뒤", run(Comp.MEASURED, atSofa = true)),
        Triple("switch-old", "지연이 세 번 바뀜, 옛 방식", run(Comp.EXACT, switch = Switch.OLD, script = script)),
        Triple("switch-new", "지연이 세 번 바뀜, 지금 방식", run(Comp.EXACT, script = script)),
    )
    val song = music()
    val n = (LISTEN_S + 1) * FS
    val rng = Random(5)
    val speakers = HOME_SPOTS.map { PhoneSpeaker(rng) }
    val ears = listOf(-0.09, 0.09).map { P3(SOFA.x + it, SOFA.y, SOFA.z) }
    val center = P3(2.5, 2.0, 1.0)
    val echo = HOME_SPOTS.map { s -> ears.map { LIVING.impulse(s, (center - s).unit(), it, 0.5) } }
    val k0 = FROM_S * FS / FRAME; val k1 = k0 + LISTEN_S * FS / FRAME
    val rendered = ArrayList<List<DoubleArray>>()
    val json = ArrayList<String>()
    for ((file, label, r) in cases) {
        val origin = r.emission.mapNotNull { e -> (k0 until k0 + 200).map { e[it] }.filter { !it.isNaN() }.minOrNull() }.min()
        val out = ears.map { DoubleArray(n) }
        for ((i, e) in r.emission.withIndex()) {
            val direct = speakers[i].play(played(e, song, origin, n, fade = file != "switch-old"))
            for (ear in 0..1) convolve(direct, echo[i][ear]).let { h -> for (j in 0 until n) out[ear][j] += h[j] }
        }
        rendered += out
        // 스피커마다 몇 ms 늦게 소리 내는가 (가장 빠른 스피커 기준). 소리를 거의 못 내면 null
        val lag = r.emission.map { e ->
            (k0 until k1).filter { !e[it].isNaN() }.map { e[it] - it * FRAME * US_PER_SAMPLE }.sorted()
                .let { if (it.size < (k1 - k0) / 2) null else it[it.size / 2] }
        }
        val first = lag.filterNotNull().minOrNull() ?: 0.0
        val ms = lag.map { l -> l?.let { (it - first) / 1000 } }
        println("  $label: " + ms.withIndex().joinToString { (i, l) -> "${RECEIVERS[i].name} ${if (l == null) "소리 없음" else "+${f2(l)}ms"}" })
        json += "{\"file\":\"$file\",\"label\":\"$label\",\"lagMs\":[${ms.joinToString(",") { if (it == null) "null" else num(it) }}]}"
        when (file) {
            "old-slept" -> check("v2.10.25에서 오래 잠든 폰은 소리가 안 난다", ms[0] == null)
            "after-sofa" -> {
                val arrive = ms.filterNotNull().zip(HOME_SPOTS) { l, s -> l + (s - SOFA).length / LIVING.c * 1000 }
                val spread = arrive.max() - arrive.min()
                check("소스 폰을 소파에 두고 맞추면 소파에 1ms 안으로 함께 도착한다 (${f2(spread)}ms)", r.calibrated && arrive.size == 3 && spread <= 1.0)
            }
            "after" -> check("소리를 맞추면 스피커끼리 1ms 안", ms.filterNotNull().let { it.size == 3 && it.max() <= 1.0 })
        }
    }
    val gain = 0.9 / rendered.flatten().maxOf { a -> a.maxOf { abs(it) } }
    for ((i, c) in cases.withIndex()) writeWav(File(dir, "${c.first}.wav"), rendered[i][0], rendered[i][1], gain)
    fun p(v: P3) = "[${v.x},${v.y},${v.z}]"
    File(dir, "room.json").writeText("{\"size\":${p(LIVING.size)},\"c\":${num(LIVING.c)},\"sofa\":${p(SOFA)}," +
        "\"speakers\":[${HOME_SPOTS.joinToString(",") { p(it) }}],\"names\":[${RECEIVERS.joinToString(",") { "\"${it.name}\"" }}],\"cases\":[${json.joinToString(",")}]}")

    // 완벽하게 동시에 울려도 자리마다 거리가 달라 생기는 차이
    println("  맞춘 뒤에도 자리마다 거리 때문에 생기는 도착 차이 (스피커가 정확히 동시에 울린다고 볼 때):")
    val spreads = ArrayList<Double>()
    var x = 0.25
    while (x < LIVING.size.x) { var y = 0.25; while (y < LIVING.size.y) { spreads += arrivalSpreadMs(P3(x, y, 1.1)); y += 0.25 }; x += 0.25 }
    spreads.sort()
    println("    소파 ${f1(arrivalSpreadMs(SOFA))}ms · 방 전체 중앙값 ${f1(spreads[spreads.size / 2])}ms, 최대 ${f1(spreads.last())}ms · 1ms 안인 자리 ${f1(spreads.count { it <= 1 } * 100.0 / spreads.size)}%, 5ms 안 ${f1(spreads.count { it <= 5 } * 100.0 / spreads.size)}%")
}

private fun arrivalSpreadMs(at: P3) = HOME_SPOTS.map { (it - at).length }.let { (it.max() - it.min()) / LIVING.c * 1000 }

fun main(args: Array<String>) {
    for (a in args) when {
        a == "--check" -> checkPhysics()
        a.startsWith("--scene=") -> a.removePrefix("--scene=").split(",").forEach { runScene(SCENES[it.toInt()], it.toInt()) }
        a.startsWith("--listen=") -> listen(File(a.removePrefix("--listen=")))
    }
    if (failed > 0) { println("판정: 실패 ${failed}개"); exitProcess(1) }
}
