package de.robin.wlantouchpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Vergleichswerte stammen aus einer unabhängigen Python-Umsetzung von docs/PROTOCOL.md. */
class ProtocolTest {
    private val serverNonce = ByteArray(16) { it.toByte() }
    private val clientNonce = ByteArray(16) { (it + 16).toByte() }
    private val key = Protocol.deriveKey("ABCD2345")

    private fun hex(data: ByteArray) = data.joinToString("") { "%02x".format(it) }

    @Test fun code() = assertEquals("ABCD2345", Protocol.normalizeCode(" abcd-2345 "))

    @Test fun hello() = assertEquals(
        "57545031101112131415161718191a1b1c1d1e1f9679d86fd1417e0185f3a491c5969be72906181d5f67642ecf9130c7e27a8e13",
        hex(Protocol.clientHello(key, serverNonce, clientNonce)))

    @Test fun serverAnswer() {
        val answer = "f7a506dcdd56c2f66e674f663816bdbcc79d628627930421f85bcbd7b8105043"
            .chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        assertTrue(Protocol.verifyServer(key, serverNonce, clientNonce, answer))
        assertFalse(Protocol.verifyServer(key, serverNonce, clientNonce, ByteArray(32)))
    }

    @Test fun frames() {
        val encoder = FrameEncoder(Protocol.sessionKey(key, serverNonce, clientNonce))
        assertEquals("01fffb012cc6ef7e5fd6d6c90f", hex(encoder.encode(1, -5, 300)))
        assertEquals("0200010001c64cd73923d3b0bb", hex(encoder.encode(2, 1, 1)))
    }
}
