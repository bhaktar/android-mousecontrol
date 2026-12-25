package de.robin.wlantouchpad

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface

data class Pc(val name: String, val ip: String)

/** Sucht per Broadcast nach PCs, auf denen die Windows-App läuft. */
object Discovery {
    private const val SEARCH_MS = 2_000L

    /** [onDone] wird im UI-Thread aufgerufen. */
    fun search(context: Context, onDone: (List<Pc>) -> Unit) {
        val app = context.applicationContext
        Thread({
            val found = LinkedHashMap<String, Pc>()
            val wifi = app.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val lock = wifi?.createMulticastLock("wlan-touchpad")
            try {
                lock?.acquire()
                DatagramSocket().use { collect(it, found) }
            } catch (_: IOException) {
                // Kein Netzwerk: leere Liste
            } catch (_: RuntimeException) {
            } finally {
                if (lock?.isHeld == true) lock.release()
            }
            Handler(Looper.getMainLooper()).post { onDone(found.values.toList()) }
        }, "touchpad-search").start()
    }

    private fun collect(socket: DatagramSocket, found: MutableMap<String, Pc>) {
        socket.broadcast = true
        val request = "WTPD1?".toByteArray(Charsets.US_ASCII)
        val targets = broadcastAddresses()
        val start = System.nanoTime()
        var sent = 0
        while (true) {
            val elapsed = (System.nanoTime() - start) / 1_000_000
            if (elapsed >= SEARCH_MS) return
            if (sent == 0 || (sent == 1 && elapsed >= 700)) {
                sent++
                for (target in targets) {
                    try {
                        socket.send(DatagramPacket(request, request.size, target, Protocol.PORT))
                    } catch (_: IOException) {
                        // Diese Schnittstelle erlaubt keinen Broadcast
                    }
                }
            }
            val packet = DatagramPacket(ByteArray(512), 512)
            socket.soTimeout = 200
            try {
                socket.receive(packet)
            } catch (_: IOException) {
                continue
            }
            val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
            val ip = packet.address.hostAddress ?: continue
            if (text.startsWith("WTPD1!")) found[ip] = Pc(text.substring(6).ifBlank { ip }, ip)
        }
    }

    private fun broadcastAddresses(): Set<InetAddress> {
        val result = linkedSetOf(InetAddress.getByName("255.255.255.255"))
        for (network in NetworkInterface.getNetworkInterfaces() ?: return result) {
            if (!network.isUp || network.isLoopback) continue
            network.interfaceAddresses.mapNotNullTo(result) { it.broadcast }
        }
        return result
    }
}
