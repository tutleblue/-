package app.audiobridge.net

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** PC 연결 허용 확인 (PROTOCOL.md §2.1) — windows/Pairing.cs와 같은 값을 낸다. */
object Pairing {
    /** HMAC-SHA256(토큰, 질문값)의 소문자 16진수. 토큰 자체는 다시 보내지 않는다. */
    fun proof(token: String, nonce: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(token.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(nonce.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    /** 이 폰의 식별자와, PC마다 받아 둔 토큰 */
    interface Identity {
        val deviceId: String
        fun tokenFor(pcId: String): String?
        fun saveToken(pcId: String, token: String)
    }
}
