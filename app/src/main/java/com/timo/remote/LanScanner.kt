package com.timo.remote

import android.content.Context
import android.net.wifi.WifiManager
import java.io.BufferedInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class DiscoveredBox(val ip: String, val name: String)

object LanScanner {

    fun getLocalSubnetPrefix(context: Context): String? {
        return try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val ipInt = wm.connectionInfo?.ipAddress ?: return null
            if (ipInt == 0) return null
            val b0 = ipInt and 0xFF
            val b1 = (ipInt shr 8) and 0xFF
            val b2 = (ipInt shr 16) and 0xFF
            val prefix = "$b0.$b1.$b2"
            if (BoxTelnet.isPrivateLanIp("$prefix.1")) prefix else null
        } catch (_: Throwable) {
            null
        }
    }

    fun scan(context: Context): List<DiscoveredBox> {
        val prefix = getLocalSubnetPrefix(context) ?: "192.168.1"
        val found = ConcurrentLinkedQueue<DiscoveredBox>()
        val pool = Executors.newFixedThreadPool(32)

        for (host in 1..254) {
            val ip = "$prefix.$host"
            if (!BoxTelnet.isPrivateLanIp(ip)) continue
            pool.execute {
                val box = probeTelnet(ip)
                if (box != null) found.add(box)
            }
        }
        pool.shutdown()
        try {
            pool.awaitTermination(8, TimeUnit.SECONDS)
        } catch (_: Throwable) {
            pool.shutdownNow()
        }
        return found.sortedBy { it.ip }
    }

    private fun probeTelnet(ip: String): DiscoveredBox? {
        var sock: Socket? = null
        return try {
            sock = Socket()
            sock.connect(InetSocketAddress(ip, BoxTelnet.TELNET_PORT), 280)
            sock.soTimeout = 450
            val bis = BufferedInputStream(sock.getInputStream())
            val out = sock.getOutputStream()
            val buf = ByteArray(512)
            val sb = StringBuilder()
            val end = System.currentTimeMillis() + 450
            while (System.currentTimeMillis() < end) {
                if (bis.available() > 0) {
                    val n = bis.read(buf)
                    if (n > 0) sb.append(String(buf, 0, n, Charsets.ISO_8859_1))
                } else {
                    Thread.sleep(25)
                }
            }
            val banner = sb.toString()
            out.write("getprop ro.product.model 2>/dev/null\r\n".toByteArray())
            out.flush()
            Thread.sleep(160)
            while (bis.available() > 0) {
                val n = bis.read(buf)
                if (n > 0) sb.append(String(buf, 0, n, Charsets.ISO_8859_1))
            }
            val all = sb.toString()
            val label = when {
                all.contains("IRON", ignoreCase = true) -> "Icone Iron Pro"
                all.contains("WEGOO", ignoreCase = true) -> "Icone Wegoo"
                all.contains("Hi3798", ignoreCase = true) -> "Icone Hi3798"
                banner.contains("Icone", ignoreCase = true) -> "Icone Receiver"
                else -> "Receiver ($ip)"
            }
            DiscoveredBox(ip, label)
        } catch (_: Throwable) {
            null
        } finally {
            try { sock?.close() } catch (_: Throwable) {}
        }
    }
}
