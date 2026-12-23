package app.audiobridge.net

import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread

/**
 * TCP(안정) 방식의 소리 통로 (순수 JVM — sim/logic 시험이 그대로 쓴다).
 * 소리를 담는 동안 목적지를 바꾸거나 끊을 수 있다. 접속은 따로 하므로 담는 스레드를 막지 않는다.
 *
 * @param onLost 접속하지 못했거나 쓰다가 끊겼을 때 (목적지를 바꿔서 끊긴 경우는 제외)
 */
class TcpAudioPipe(private val connectTimeoutMs: Int = 4000, private val onLost: () -> Unit) {
    private val lock = Any()
    private var target: InetSocketAddress? = null
    private var generation = 0
    private var socket: Socket? = null
    @Volatile private var out: OutputStream? = null

    /** 비차단. 쓰는 중이던 옛 통로는 닫혀서 막혀 있던 쓰기도 풀린다. */
    fun setTarget(addr: InetSocketAddress?) {
        synchronized(lock) {
            if (addr == target) return
            target = addr
            val gen = ++generation
            dropLocked()
            if (addr != null) thread(name = "ab-b-tcp") { connect(addr, gen) }
        }
    }

    /** 통로가 아직 없으면 버린다. */
    fun write(data: ByteArray, length: Int) {
        val o = out ?: return
        try {
            o.write(data, 0, length)
        } catch (_: Exception) {
            val lost = synchronized(lock) {
                if (out !== o) false else {
                    target = null
                    generation++
                    dropLocked()
                    true
                }
            }
            if (lost) onLost()
        }
    }

    fun close() = setTarget(null)

    private fun connect(addr: InetSocketAddress, gen: Int) {
        val s = Socket()
        val opened = try {
            s.tcpNoDelay = true
            s.connect(addr, connectTimeoutMs)
            s.getOutputStream()
        } catch (_: Exception) {
            null
        }
        val lost = synchronized(lock) {
            if (gen != generation) {
                runCatching { s.close() }
                false
            } else if (opened == null) {
                runCatching { s.close() }
                target = null
                true
            } else {
                socket = s
                out = opened
                false
            }
        }
        if (lost) onLost()
    }

    private fun dropLocked() {
        val s = socket
        socket = null
        out = null
        // 안드로이드 메인 스레드에서 불려도 되도록 닫기는 따로 한다
        if (s != null) thread(name = "ab-b-tcp-close") { runCatching { s.close() } }
    }
}
