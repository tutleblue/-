package sim.room

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import sim.sync.FS

/*
 * 가상 방: 스피커에서 나온 소리가 공기를 지나고 벽에 부딪혀 마이크나 귀에 닿기까지. 소리 크기의 단위는 Pa다.
 * 직육면체 방의 거울 음원법(Allen & Berkley 1979)을 쓴다. 가구, 사람 몸, 공기의 고음 흡수, 머리의 그림자는 넣지 않았다.
 */

class P3(val x: Double, val y: Double, val z: Double) {
    operator fun minus(o: P3) = P3(x - o.x, y - o.y, z - o.z)
    val length get() = sqrt(x * x + y * y + z * z)
    fun unit() = length.let { P3(x / it, y / it, z / it) }
}

/** @param absorbLow, absorbHigh 벽이 한 번 부딪힐 때 삼키는 소리 에너지 비율 (저음, 4kHz) */
class Room(val label: String, val size: P3, val absorbLow: Double, val absorbHigh: Double, tempC: Double = 20.0) {
    /** 소리 속도 (m/s) */
    val c = 331.3 * sqrt(1 + tempC / 273.15)
    private val bounce = sqrt(1 - absorbLow)
    /** 벽에 부딪힐 때마다 고음이 더 깎이는 정도 (1차 저역통과 계수) */
    private val pole: Double = run {
        val ratio = if (absorbHigh <= absorbLow) 1.0 else sqrt((1 - absorbHigh) / (1 - absorbLow))
        val w = cos(2 * PI * 4_000 / FS)
        var lo = 0.0; var hi = 0.99
        repeat(50) {
            val p = (lo + hi) / 2
            if ((1 - p) / sqrt(1 - 2 * p * w + p * p) > ratio) lo = p else hi = p
        }
        if (ratio == 1.0) 0.0 else lo
    }

    /**
     * [from]에서 딱 소리를 냈을 때 [to]에 닿는 소리. 1m에서의 크기를 1로 본다.
     * @param axis 스피커가 향한 쪽 (뒤로는 8dB 작게 난다). null이면 사방으로 똑같이
     * @param directLossDb 곧장 오는 길이 가려져 줄어드는 크기
     */
    fun impulse(from: P3, axis: P3?, to: P3, seconds: Double, directLossDb: Double = 0.0): DoubleArray {
        val n = (seconds * FS).toInt()
        val maxD = seconds * c
        val byOrder = HashMap<Int, DoubleArray>()
        fun span(len: Double) = ceil(maxD / (2 * len)).toInt() + 1
        for (mx in -span(size.x)..span(size.x)) for (ux in 0..1) {
            val dx = to.x - ((1 - 2 * ux) * from.x + 2 * mx * size.x)
            if (abs(dx) > maxD) continue
            for (my in -span(size.y)..span(size.y)) for (uy in 0..1) {
                val dy = to.y - ((1 - 2 * uy) * from.y + 2 * my * size.y)
                if (dx * dx + dy * dy > maxD * maxD) continue
                for (mz in -span(size.z)..span(size.z)) for (uz in 0..1) {
                    val dz = to.z - ((1 - 2 * uz) * from.z + 2 * mz * size.z)
                    val d = sqrt(dx * dx + dy * dy + dz * dz)
                    if (d >= maxD) continue
                    val order = abs(mx - ux) + abs(mx) + abs(my - uy) + abs(my) + abs(mz - uz) + abs(mz)
                    var gain = 1 / d.coerceAtLeast(0.03)
                    if (axis != null) {
                        val cosine = (dx * axis.x * (1 - 2 * ux) + dy * axis.y * (1 - 2 * uy) + dz * axis.z * (1 - 2 * uz)) / d.coerceAtLeast(1e-6)
                        gain *= 0.4 + 0.6 * (1 + cosine) / 2
                    }
                    if (order == 0) gain *= 10.0.pow(-directLossDb / 20)
                    addAt(byOrder.getOrPut(order) { DoubleArray(n) }, d / c * FS, gain)
                }
            }
        }
        // 많이 부딪힌 것부터 벽 필터를 겹쳐 간다: 결국 k번 부딪힌 소리는 필터를 k번 지난다
        val out = DoubleArray(n)
        for (order in byOrder.keys.max() downTo 0) {
            byOrder[order]?.let { t -> for (i in 0 until n) out[i] += t[i] }
            if (order > 0) {
                var y = 0.0
                for (i in 0 until n) { y = bounce * (1 - pole) * out[i] + pole * y; out[i] = y }
            }
        }
        return out
    }

    /** 소리가 60dB 줄어드는 시간 (Eyring 공식) */
    fun eyringSeconds(): Double {
        val volume = size.x * size.y * size.z
        val surface = 2 * (size.x * size.y + size.y * size.z + size.z * size.x)
        return 24 * ln(10.0) / c * volume / (-surface * ln(1 - absorbLow))
    }
}

/** 샘플 사이의 위치 [pos]에 크기 [gain]인 점을 찍는다 (창을 씌운 sinc) */
private fun addAt(out: DoubleArray, pos: Double, gain: Double) {
    val base = floor(pos).toInt()
    val frac = pos - base
    val s = sin(PI * frac) / PI
    for (k in -7..8) {
        val i = base + k
        if (i !in out.indices) continue
        val x = k - frac
        val sinc = if (abs(x) < 1e-9) 1.0 else (if (k % 2 == 0) -s else s) / x
        val window = cos(PI * x / 17).let { it * it }
        out[i] += gain * sinc * window
    }
}

// ───────────────────────── 휴대폰 스피커와 마이크 ─────────────────────────

private class Biquad(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) {
    private val b = doubleArrayOf(b0 / a0, b1 / a0, b2 / a0)
    private val a = doubleArrayOf(a1 / a0, a2 / a0)
    fun run(x: DoubleArray): DoubleArray {
        var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
        return DoubleArray(x.size) { i ->
            val y = b[0] * x[i] + b[1] * x1 + b[2] * x2 - a[0] * y1 - a[1] * y2
            x2 = x1; x1 = x[i]; y2 = y1; y1 = y; y
        }
    }

    companion object {
        fun highPass(f: Double, q: Double = 0.707): Biquad {
            val w = 2 * PI * f / FS; val al = sin(w) / (2 * q); val cw = cos(w)
            return Biquad((1 + cw) / 2, -(1 + cw), (1 + cw) / 2, 1 + al, -2 * cw, 1 - al)
        }
        fun lowPass(f: Double, q: Double = 0.707): Biquad {
            val w = 2 * PI * f / FS; val al = sin(w) / (2 * q); val cw = cos(w)
            return Biquad((1 - cw) / 2, 1 - cw, (1 - cw) / 2, 1 + al, -2 * cw, 1 - al)
        }
        fun peak(f: Double, db: Double, q: Double): Biquad {
            val w = 2 * PI * f / FS; val al = sin(w) / (2 * q); val cw = cos(w); val g = 10.0.pow(db / 40)
            return Biquad(1 + al * g, -2 * cw, 1 - al * g, 1 + al / g, -2 * cw, 1 - al / g)
        }
    }
}

fun splToPa(db: Double) = 20e-6 * 10.0.pow(db / 20)

/** 손바닥만 한 스피커: 저음이 거의 없고 2.5~4kHz가 튄다. 기기마다 음색과 크기가 다르다. */
class PhoneSpeaker(rng: Random) {
    private val chain = listOf(
        Biquad.highPass(rng.nextDouble(500.0, 900.0)),
        Biquad.peak(rng.nextDouble(2_500.0, 4_000.0), rng.nextDouble(3.0, 8.0), rng.nextDouble(1.0, 3.0)),
        Biquad.lowPass(rng.nextDouble(7_000.0, 14_000.0)),
    )
    /** 최대 크기의 순음을 낼 때 1m 앞의 크기 (dB SPL) — 음량을 중간 이상으로 둔 폰 */
    val loudness = rng.nextDouble(64.0, 76.0)

    /** 디지털 신호(-1..1) → 1m 앞의 소리 (Pa) */
    fun play(x: DoubleArray): DoubleArray {
        val g = splToPa(loudness) * sqrt(2.0)
        val y = chain.fold(x) { s, f -> f.run(s) }
        return DoubleArray(y.size) { y[it] * g }
    }
}

/** 안드로이드 호환성 규격의 마이크 감도: 90dB SPL이 16비트 RMS 2500. 넘치면 잘리고 16비트로 끊긴다. */
fun phoneMic(pa: DoubleArray): FloatArray {
    val scale = 2_500.0 / splToPa(90.0)
    return FloatArray(pa.size) { (Math.round(pa[it] * scale).coerceIn(-32_768L, 32_767L) / 32_768.0).toFloat() }
}

/** 생활 소음: 저음이 많은 잡음(핑크). [clatter]면 그릇 부딪히는 소리가 1초에 두 번쯤 섞인다. */
fun ambient(n: Int, db: Double, clatter: Boolean, rng: Random): DoubleArray {
    var a = 0.0; var b = 0.0; var c = 0.0
    val out = DoubleArray(n) {
        val w = rng.nextDouble(-1.0, 1.0)
        a = 0.99765 * a + w * 0.0990460; b = 0.96300 * b + w * 0.2965164; c = 0.57000 * c + w * 1.0526913
        a + b + c + w * 0.1848
    }
    val scale = splToPa(db) / sqrt(out.sumOf { it * it } / n)
    for (i in 0 until n) out[i] *= scale
    if (clatter) repeat(2 * n / FS) {
        val at = rng.nextInt(n); val f = rng.nextDouble(2_000.0, 5_000.0)
        val decay = rng.nextDouble(0.01, 0.03) * FS; val peak = splToPa(rng.nextDouble(72.0, 84.0)) * sqrt(2.0)
        for (i in at until minOf(n, at + (decay * 7).toInt())) out[i] += peak * Math.exp(-(i - at) / decay) * sin(2 * PI * f * (i - at) / FS)
    }
    return out
}

// ───────────────────────── 합성곱 ─────────────────────────

private fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
    val n = re.size
    var j = 0
    for (i in 1 until n) {
        var bit = n shr 1
        while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
        j = j xor bit
        if (i < j) { val r = re[i]; re[i] = re[j]; re[j] = r; val m = im[i]; im[i] = im[j]; im[j] = m }
    }
    val sign = if (inverse) 1 else -1
    val cs = DoubleArray(n / 2) { cos(2 * PI * it / n) }
    val sn = DoubleArray(n / 2) { sign * sin(2 * PI * it / n) }
    var len = 2
    while (len <= n) {
        val half = len / 2; val step = n / len
        for (i in 0 until n step len) for (k in 0 until half) {
            val wr = cs[k * step]; val wi = sn[k * step]
            val p = i + k; val q = p + half
            val tr = re[q] * wr - im[q] * wi; val ti = re[q] * wi + im[q] * wr
            re[q] = re[p] - tr; im[q] = im[p] - ti; re[p] += tr; im[p] += ti
        }
        len = len shl 1
    }
    if (inverse) for (i in 0 until n) { re[i] /= n; im[i] /= n }
}

/** 방의 울림 [h]를 소리 [x]에 입힌다. 길이는 [x]와 같다. */
fun convolve(x: DoubleArray, h: DoubleArray): DoubleArray {
    var n = 1
    while (n < x.size + h.size) n = n shl 1
    val xr = x.copyOf(n); val xi = DoubleArray(n); val hr = h.copyOf(n); val hi = DoubleArray(n)
    fft(xr, xi, false); fft(hr, hi, false)
    for (i in 0 until n) { val r = xr[i] * hr[i] - xi[i] * hi[i]; xi[i] = xr[i] * hi[i] + xi[i] * hr[i]; xr[i] = r }
    fft(xr, xi, true)
    return xr.copyOf(x.size)
}

/** 울림이 60dB 줄어드는 시간: -5~-25dB 구간의 기울기에서 (Schroeder) */
fun measuredReverbSeconds(h: DoubleArray): Double {
    val left = DoubleArray(h.size)
    var sum = 0.0
    for (i in h.indices.reversed()) { sum += h[i] * h[i]; left[i] = sum }
    fun cross(db: Double) = left.indexOfFirst { 10 * log10(it / left[0]) <= db }.toDouble() / FS
    return (cross(-25.0) - cross(-5.0)) * 3
}
