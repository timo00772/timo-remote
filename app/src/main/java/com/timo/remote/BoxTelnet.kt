package com.timo.remote

import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class BoxTelnet {

    companion object {
        const val TELNET_PORT = 23
        private const val CONNECT_TIMEOUT_MS = 3500
        private const val READ_TIMEOUT_MS = 1800

        // Verified Linux evdev keycodes for Icone Iron Pro ("Hi keyboard")
        val EVDEV_KEYS = mapOf(
            "STB POWER" to 116,
            "POWER" to 116,
            "TV" to 377,
            "MUTE" to 113,
            "RADIO/TV" to 377,
            "0" to 11, "1" to 2, "2" to 3, "3" to 4, "4" to 5,
            "5" to 6, "6" to 7, "7" to 8, "8" to 9, "9" to 10,
            "UP" to 103, "DOWN" to 108, "LEFT" to 105, "RIGHT" to 106,
            "OK" to 28, "ENTER" to 28,
            "MENU" to 139, "EXIT" to 158, "BACK" to 158, "HOME" to 102,
            "VOL +" to 115, "VOL −" to 114, "VOL -" to 114,
            "CH +" to 402, "CH −" to 403, "CH -" to 403,
            "INFO" to 358, "EPG" to 362, "PLAYLIST" to 364, "FAV" to 364,
            "AUDIO" to 392, "IP/SAT" to 187,
            "RED" to 59, "GREEN" to 60, "YELLOW" to 61, "BLUE" to 62,
            "V.FMT" to 63, "SLEEP" to 64, "SUBT" to 66, "TTXT" to 67,
            "PIP" to 68, "SWAP" to 87, "LIST" to 88,
            "PLAY" to 207, "PAUSE" to 119, "STOP" to 128, "REC" to 167,
            "REW" to 168, "FWD" to 208, "PREV" to 165, "NEXT" to 163
        )

        // Fallback Android input keyevent codes
        val ANDROID_KEYEVENTS = mapOf(
            "SOURCE" to 178,
            "RECALL" to 229,
            "IP/SAT" to 131,
            "STB POWER" to 26,
            "POWER" to 26,
            "HOME" to 3,
            "EXIT" to 4,
            "MENU" to 82,
            "OK" to 23,
            "UP" to 19,
            "DOWN" to 20,
            "LEFT" to 21,
            "RIGHT" to 22,
            "VOL +" to 24,
            "VOL −" to 25,
            "VOL -" to 25,
            "CH +" to 166,
            "CH −" to 167,
            "CH -" to 167,
            "MUTE" to 164,
            "0" to 7, "1" to 8, "2" to 9, "3" to 10, "4" to 11,
            "5" to 12, "6" to 13, "7" to 14, "8" to 15, "9" to 16
        )

        /** Restrict Telnet connections strictly to private LAN IPv4 addresses. */
        fun isPrivateLanIp(raw: String): Boolean {
            val ip = raw.trim()
            val match = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$").matchEntire(ip)
                ?: return false
            val octets = match.groupValues.drop(1).map { it.toIntOrNull() ?: return false }
            if (octets.any { it < 0 || it > 255 }) return false
            return when {
                octets[0] == 192 && octets[1] == 168 -> true
                octets[0] == 10 -> true
                octets[0] == 172 && octets[1] in 16..31 -> true
                else -> false
            }
        }
    }

    @Volatile var host: String = ""
    @Volatile var username: String = ""
    @Volatile var password: String = ""
    @Volatile private var inputDevice: String? = null
    @Volatile private var detectedOnce: Boolean = false

    private var socket: Socket? = null
    private var input: BufferedInputStream? = null
    private var output: OutputStream? = null
    private val ioLock = Any()

    private val queue = LinkedBlockingQueue<() -> Unit>()
    private val worker = Thread {
        while (true) {
            try {
                val task = queue.poll(30, TimeUnit.SECONDS)
                task?.invoke()
            } catch (_: Throwable) {
            }
        }
    }.apply {
        isDaemon = true
        name = "TimoRemote-TelnetWorker"
        start()
    }

    fun configure(ip: String, user: String = "", pass: String = "") {
        synchronized(ioLock) {
            if (host != ip.trim() || username != user || password != pass) {
                closeLocked()
                inputDevice = null
                detectedOnce = false
            }
            host = ip.trim()
            username = user
            password = pass
        }
    }

    fun enqueue(block: () -> Unit) {
        queue.offer(block)
    }

    fun sendButton(label: String, onDone: ((Boolean) -> Unit)? = null) {
        enqueue {
            val ok = sendButtonSync(label)
            onDone?.invoke(ok)
        }
    }

    fun sendButtonSync(label: String): Boolean {
        val key = label.trim().uppercase()
        synchronized(ioLock) {
            if (!ensureConnectedLocked()) return false
            if (!detectedOnce) detectInputDeviceLocked()

            val dev = inputDevice
            val evCode = EVDEV_KEYS[key]
            return if (dev != null && evCode != null) {
                val cmd = "sendevent $dev 1 $evCode 1; sendevent $dev 0 0 0; sendevent $dev 1 $evCode 0; sendevent $dev 0 0 0"
                writeLineLocked(cmd)
            } else {
                val aCode = ANDROID_KEYEVENTS[key] ?: return false
                writeLineLocked("input keyevent $aCode")
            }
        }
    }

    /** Paced Android input keyevent dialing prevents digit bounce on multi-digit channels. */
    fun dialChannel(num: String, onDone: ((Boolean) -> Unit)? = null) {
        val digits = num.filter { it.isDigit() }
        if (digits.isEmpty()) {
            onDone?.invoke(false)
            return
        }
        enqueue {
            val ok = synchronized(ioLock) {
                if (!ensureConnectedLocked()) return@synchronized false
                val cmds = digits.map { d -> "input keyevent ${7 + (d - '0')}" }
                val joined = cmds.joinToString("; sleep 0.14; ")
                writeLineLocked(joined)
            }
            onDone?.invoke(ok)
        }
    }

    /** Silent launcher fix triggered only by long-pressing OK (550ms). */
    fun fixLauncher(onDone: ((Boolean) -> Unit)? = null) {
        enqueue {
            val ok = synchronized(ioLock) {
                if (!ensureConnectedLocked()) return@synchronized false
                val cmd = "am start -n com.fortis.launcher/.MainActivity 2>/dev/null || " +
                    "monkey -p com.fortis.launcher -c android.intent.category.LAUNCHER 1 2>/dev/null || " +
                    "input keyevent 3"
                writeLineLocked(cmd)
            }
            onDone?.invoke(ok)
        }
    }

    /** Reads /proc/msp/hdmi0 RunStatus -> "on", "off", or "unknown". */
    fun checkPowerStatus(): String {
        synchronized(ioLock) {
            if (!isPrivateLanIp(host)) return "unknown"
            if (!ensureConnectedLocked()) return "unknown"
            val out = runCommandLocked("grep -m1 RunStatus /proc/msp/hdmi0 2>/dev/null || echo NO_HDMI_PROC", 900)
            return when {
                out.contains("OPEN STOP", ignoreCase = true) -> "off"
                out.contains("START", ignoreCase = true) -> "on"
                else -> "unknown"
            }
        }
    }

    fun runCommand(cmd: String, waitMs: Long = 1500): String {
        synchronized(ioLock) {
            if (!ensureConnectedLocked()) return ""
            return runCommandLocked(cmd, waitMs)
        }
    }

    fun close() {
        synchronized(ioLock) {
            closeLocked()
        }
    }

    private fun closeLocked() {
        try { socket?.close() } catch (_: Throwable) {}
        socket = null
        input = null
        output = null
    }

    private fun ensureConnectedLocked(): Boolean {
        if (!isPrivateLanIp(host)) return false
        val s = socket
        if (s != null && s.isConnected && !s.isClosed) return true
        closeLocked()
        return try {
            val sock = Socket()
            sock.tcpNoDelay = true
            sock.soTimeout = READ_TIMEOUT_MS
            sock.connect(InetSocketAddress(InetAddress.getByName(host), TELNET_PORT), CONNECT_TIMEOUT_MS)
            val bis = BufferedInputStream(sock.getInputStream())
            val out = sock.getOutputStream()
            socket = sock
            input = bis
            output = out

            val banner = readAvailableLocked(bis, out, 900)
            if (banner.contains("login:", ignoreCase = true)) {
                val u = if (username.isNotBlank()) username else "root"
                out.write("$u\r\n".toByteArray(Charsets.UTF_8))
                out.flush()
                val afterUser = readAvailableLocked(bis, out, 700)
                if (afterUser.contains("Password:", ignoreCase = true) || password.isNotBlank()) {
                    out.write("$password\r\n".toByteArray(Charsets.UTF_8))
                    out.flush()
                    readAvailableLocked(bis, out, 700)
                }
            }
            true
        } catch (_: Throwable) {
            closeLocked()
            false
        }
    }

    private fun detectInputDeviceLocked() {
        detectedOnce = true
        val out = runCommandLocked("getevent -p 2>/dev/null | grep -E 'add device|name:'", 1000)
        var currentDev: String? = null
        for (line in out.lines()) {
            val devMatch = Regex("(/dev/input/event\\d+)").find(line)
            if (devMatch != null) {
                currentDev = devMatch.groupValues[1]
            } else if (line.contains("Hi keyboard", ignoreCase = true) && currentDev != null) {
                inputDevice = currentDev
                break
            }
        }
    }

    private fun writeLineLocked(cmd: String): Boolean {
        val out = output ?: return false
        return try {
            out.write("$cmd\r\n".toByteArray(Charsets.UTF_8))
            out.flush()
            true
        } catch (_: Throwable) {
            closeLocked()
            false
        }
    }

    private fun runCommandLocked(cmd: String, waitMs: Long): String {
        val bis = input ?: return ""
        val out = output ?: return ""
        val marker = "__TIMO_END_${System.nanoTime() and 0xFFFFF}__"
        return try {
            drainLocked(bis, out)
            out.write("($cmd); echo $marker\r\n".toByteArray(Charsets.UTF_8))
            out.flush()
            val sb = StringBuilder()
            val deadline = System.currentTimeMillis() + waitMs
            val buf = ByteArray(2048)
            while (System.currentTimeMillis() < deadline) {
                if (bis.available() > 0) {
                    val n = bis.read(buf)
                    if (n <= 0) break
                    val chunk = stripTelnetIac(buf, n, out)
                    sb.append(chunk)
                    if (sb.contains(marker)) break
                } else {
                    Thread.sleep(25)
                }
            }
            sb.toString()
                .replace(Regex("echo\\s+$marker"), "")
                .substringBefore(marker)
                .trim()
        } catch (_: Throwable) {
            closeLocked()
            ""
        }
    }

    private fun drainLocked(bis: BufferedInputStream, out: OutputStream) {
        val buf = ByteArray(1024)
        while (bis.available() > 0) {
            val n = bis.read(buf)
            if (n <= 0) break
            stripTelnetIac(buf, n, out)
        }
    }

    private fun readAvailableLocked(bis: BufferedInputStream, out: OutputStream, waitMs: Long): String {
        val sb = StringBuilder()
        val deadline = System.currentTimeMillis() + waitMs
        val buf = ByteArray(1024)
        while (System.currentTimeMillis() < deadline) {
            if (bis.available() > 0) {
                val n = bis.read(buf)
                if (n <= 0) break
                sb.append(stripTelnetIac(buf, n, out))
            } else {
                Thread.sleep(30)
            }
        }
        return sb.toString()
    }

    /** Minimal Telnet IAC negotiation handler (refuses options cleanly). */
    private fun stripTelnetIac(data: ByteArray, len: Int, out: OutputStream): String {
        val clean = ByteArray(len)
        var outLen = 0
        var i = 0
        while (i < len) {
            val b = data[i].toInt() and 0xFF
            if (b == 255 && i + 2 < len) {
                val cmd = data[i + 1].toInt() and 0xFF
                val opt = data[i + 2].toInt() and 0xFF
                try {
                    when (cmd) {
                        251, 252 -> out.write(byteArrayOf(255.toByte(), 254.toByte(), opt.toByte())) // WILL/WONT -> DONT
                        253, 254 -> out.write(byteArrayOf(255.toByte(), 252.toByte(), opt.toByte())) // DO/DONT -> WONT
                    }
                    out.flush()
                } catch (_: Throwable) {}
                i += 3
            } else {
                clean[outLen++] = data[i]
                i++
            }
        }
        return String(clean, 0, outLen, Charsets.UTF_8)
    }
}
