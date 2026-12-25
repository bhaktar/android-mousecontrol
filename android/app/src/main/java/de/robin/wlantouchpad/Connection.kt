package de.robin.wlantouchpad

import android.os.Handler
import android.os.Looper
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.security.SecureRandom

enum class ConnState { DISCONNECTED, CONNECTING, CONNECTED, UNREACHABLE, WRONG_CODE, BLOCKED, LOST }

/** Verbindung zum PC. Alle Methoden im UI-Thread aufrufen; dort kommt auch [listener] an. */
class Connection(private val listener: (ConnState, String) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private var session: Session? = null
    private var host = ""
    private var code = ""
    private val reconnect = Runnable { open() }

    fun connect(host: String, code: String) {
        this.host = host
        this.code = code
        open()
    }

    fun disconnect() {
        close()
        listener(ConnState.DISCONNECTED, host)
    }

    fun move(dx: Int, dy: Int) { session?.enqueue(MOVE, dx, dy) }
    fun button(button: Int, down: Boolean) { session?.enqueue(BUTTON, button, if (down) 1 else 0) }
    fun scroll(v: Int, h: Int) { session?.enqueue(SCROLL, v, h) }
    fun volume(action: Int) { session?.enqueue(VOLUME, action, 0) }

    private fun open() {
        close()
        listener(ConnState.CONNECTING, host)
        session = Session(host, code).also { it.start() }
    }

    private fun close() {
        main.removeCallbacks(reconnect)
        session?.stop()
        session = null
    }

    private fun report(from: Session, state: ConnState) {
        main.post {
            if (from !== session) return@post // Meldung einer alten Verbindung
            if (state != ConnState.CONNECTED) {
                close()
                when (state) {
                    ConnState.LOST, ConnState.UNREACHABLE -> main.postDelayed(reconnect, 2_000)
                    ConnState.BLOCKED -> main.postDelayed(reconnect, 15_000)
                    else -> Unit
                }
            }
            listener(state, from.host)
        }
    }

    private class Command(val type: Int, var a: Int, var b: Int)

    private inner class Session(val host: String, private val code: String) {
        private val socket = Socket()
        private val lock = Object()
        private val queue = ArrayDeque<Command>() // durch lock geschützt, ebenso ready und stopping
        private var ready = false
        private var stopping = false

        fun start() {
            Thread({ run() }, "touchpad-net").start()
        }

        /** Sendet noch Wartendes (z. B. "Taste loslassen") und schließt dann. */
        fun stop() {
            val flush = synchronized(lock) {
                stopping = true
                lock.notifyAll()
                ready
            }
            if (flush) main.postDelayed({ closeSocket() }, 1_000) else closeSocket()
        }

        fun enqueue(type: Int, a: Int, b: Int) = synchronized(lock) {
            if (!ready || stopping) return@synchronized
            val last = queue.lastOrNull()
            // Bewegungen zusammenfassen, damit bei schlechtem WLAN kein Rückstau entsteht.
            if (last != null && last.type == type && (type == MOVE || type == SCROLL)) {
                last.a += a
                last.b += b
            } else {
                queue.addLast(Command(type, a, b))
            }
            lock.notifyAll()
        }

        private fun closeSocket() {
            try { socket.close() } catch (_: IOException) { }
        }

        private fun run() {
            var result = ConnState.UNREACHABLE
            try {
                val key = Protocol.deriveKey(code)
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(host, Protocol.PORT), 4_000)
                socket.soTimeout = 6_000
                val input = DataInputStream(socket.getInputStream())

                // Schließt der PC schon vor der Antwort, hat er diese Adresse vorübergehend gesperrt.
                result = ConnState.BLOCKED
                val serverNonce = ByteArray(Protocol.NONCE_SIZE).also { input.readFully(it) }
                val clientNonce = ByteArray(Protocol.NONCE_SIZE).also { SecureRandom().nextBytes(it) }
                socket.getOutputStream().write(Protocol.clientHello(key, serverNonce, clientNonce))
                val accepted = input.readByte().toInt() == 1
                val answer = ByteArray(32)
                if (accepted) input.readFully(answer)
                if (!accepted || !Protocol.verifyServer(key, serverNonce, clientNonce, answer)) {
                    result = ConnState.WRONG_CODE
                    return
                }

                result = ConnState.LOST
                val encoder = FrameEncoder(Protocol.sessionKey(key, serverNonce, clientNonce))
                synchronized(lock) { ready = true }
                Thread({ sendLoop(encoder) }, "touchpad-send").start()
                report(this, ConnState.CONNECTED)
                while (input.read() >= 0) { /* Ping-Antworten; bleiben sie aus, greift soTimeout */ }
            } catch (e: IOException) {
                val refused = e is EOFException || e is SocketException
                if (result == ConnState.BLOCKED && !refused) result = ConnState.UNREACHABLE
            } catch (e: RuntimeException) {
                // z. B. ungültige Adresse oder fehlende Netzwerkberechtigung
                if (result == ConnState.BLOCKED) result = ConnState.UNREACHABLE
            } finally {
                closeSocket()
                synchronized(lock) {
                    stopping = true
                    queue.clear()
                    lock.notifyAll()
                }
                report(this, result)
            }
        }

        private fun sendLoop(encoder: FrameEncoder) {
            try {
                val output = socket.getOutputStream()
                var nextPing = 0L
                while (true) {
                    var command: Command? = null
                    synchronized(lock) {
                        while (queue.isEmpty() && !stopping) {
                            val wait = nextPing - System.nanoTime() / 1_000_000
                            if (wait <= 0) break
                            lock.wait(wait)
                        }
                        command = queue.removeFirstOrNull()
                        if (command == null && stopping) return
                    }
                    // Pings auch bei Dauerbewegung, sonst bliebe die Antwort des PCs aus.
                    val now = System.nanoTime() / 1_000_000
                    if (now >= nextPing) {
                        output.write(encoder.encode(PING, 0, 0))
                        nextPing = now + 2_000
                    }
                    command?.let { write(output, encoder, it) }
                }
            } catch (_: IOException) {
                // run() meldet den Abbruch
            } finally {
                closeSocket()
            }
        }

        private fun write(output: java.io.OutputStream, encoder: FrameEncoder, command: Command) {
            var a = command.a
            var b = command.b
            do {
                val partA = a.coerceIn(-32_000, 32_000)
                val partB = b.coerceIn(-32_000, 32_000)
                output.write(encoder.encode(command.type, partA, partB))
                a -= partA
                b -= partB
            } while (a != 0 || b != 0)
        }
    }

    private companion object {
        const val MOVE = 1
        const val BUTTON = 2
        const val SCROLL = 3
        const val VOLUME = 4
        const val PING = 5
    }
}
