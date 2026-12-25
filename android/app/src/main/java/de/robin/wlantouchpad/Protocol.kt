package de.robin.wlantouchpad

import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Kryptografie und Nachrichtenformat, siehe docs/PROTOCOL.md. */
object Protocol {
    const val PORT = 47800
    const val NONCE_SIZE = 16
    const val CODE_LENGTH = 8
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    private var cachedCode = ""
    private var cachedKey = ByteArray(0)

    fun normalizeCode(raw: String): String = raw.uppercase().filter { it in ALPHABET }

    /** Rechenintensiv: nicht im UI-Thread aufrufen. */
    @Synchronized
    fun deriveKey(code: String): ByteArray {
        if (code != cachedCode) {
            val spec = PBEKeySpec(code.toCharArray(), "WlanTouchpad-v1".toByteArray(Charsets.US_ASCII), 100_000, 256)
            cachedKey = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            cachedCode = code
        }
        return cachedKey
    }

    fun clientHello(key: ByteArray, serverNonce: ByteArray, clientNonce: ByteArray): ByteArray =
        "WTP1".toByteArray(Charsets.US_ASCII) + clientNonce + mac(key, "client", serverNonce, clientNonce)

    fun verifyServer(key: ByteArray, serverNonce: ByteArray, clientNonce: ByteArray, answer: ByteArray): Boolean =
        MessageDigest.isEqual(mac(key, "server", serverNonce, clientNonce), answer)

    fun sessionKey(key: ByteArray, serverNonce: ByteArray, clientNonce: ByteArray): ByteArray =
        mac(key, "session", serverNonce, clientNonce)

    private fun mac(key: ByteArray, label: String, serverNonce: ByteArray, clientNonce: ByteArray): ByteArray =
        hmac(key).doFinal(label.toByteArray(Charsets.US_ASCII) + serverNonce + clientNonce)

    internal fun hmac(key: ByteArray): Mac =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
}

/** Baut signierte 13-Byte-Nachrichten; nur aus einem Thread benutzen. */
class FrameEncoder(sessionKey: ByteArray) {
    private val hmac = Protocol.hmac(sessionKey)
    private var counter = 0

    fun encode(type: Int, a: Int, b: Int): ByteArray {
        val body = ByteBuffer.allocate(5).put(type.toByte()).putShort(a.toShort()).putShort(b.toShort()).array()
        hmac.update(ByteBuffer.allocate(4).putInt(counter++).array())
        return body + hmac.doFinal(body).copyOf(8)
    }
}
