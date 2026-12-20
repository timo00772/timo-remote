package com.timo.remote

import java.io.BufferedOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors

/**
 * Persistent LAN-only Telnet client (TCP_NODELAY) for Icone Iron Pro (Hi3798MV200).
 * Uses live-verified /dev/input/event0 ("Hi keyboard") EV_KEY scancodes with real
 * DOWN (1) -> duration -> UP (0) timing because the kernel does not emit value=2 repeats.
 */
class TelnetClient(private val host: String = "192.168.1.15", private val port: Int = 23) {

    private val executor = Executors.newSingleThreadExecutor()
    @Volatile private var socket: Socket? = null
    @Volatile private var out: BufferedOutputStream? = null

    private fun isLocalIp(ip: String): Boolean {
        return ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")
    }

    private fun ensureConnected(): Boolean {
        if (!isLocalIp(host)) return false
        val s = socket
        if (s != null && s.isConnected && !s.isClosed) return true
        return try {
            val ns = Socket()
            ns.tcpNoDelay = true
            ns.connect(InetSocketAddress(host, port), 1800)
            ns.soTimeout = 1500
            val o = BufferedOutputStream(ns.getOutputStream())
            socket = ns
            out = o
            try {
                val inp: InputStream = ns.getInputStream()
                Thread.sleep(120)
                val avail = inp.available()
                if (avail > 0) inp.skip(avail.toLong())
            } catch (_: Exception) {}
            true
        } catch (_: Exception) {
            closeQuietly()
            false
        }
    }

    fun sendRaw(cmd: String) {
        executor.execute {
            if (!ensureConnected()) return@execute
            try {
                val bytes = (cmd.trim() + "\n").toByteArray(Charsets.UTF_8)
                out?.write(bytes)
                out?.flush()
            } catch (_: Exception) {
                closeQuietly()
                if (ensureConnected()) {
                    try {
                        val bytes = (cmd.trim() + "\n").toByteArray(Charsets.UTF_8)
                        out?.write(bytes)
                        out?.flush()
                    } catch (_: Exception) {
                        closeQuietly()
                    }
                }
            }
        }
    }

    fun sendKeyEvent(code: Int, down: Boolean) {
        val v = if (down) 1 else 0
        sendRaw("sendevent /dev/input/event0 1 $code $v; sendevent /dev/input/event0 0 0 0")
    }

    fun sendTap(code: Int, holdMs: Long = 210L) {
        executor.execute {
            if (!ensureConnected()) return@execute
            try {
                val downCmd = "sendevent /dev/input/event0 1 $code 1; sendevent /dev/input/event0 0 0 0\n"
                val upCmd = "sendevent /dev/input/event0 1 $code 0; sendevent /dev/input/event0 0 0 0\n"
                out?.write(downCmd.toByteArray(Charsets.UTF_8))
                out?.flush()
                Thread.sleep(holdMs)
                out?.write(upCmd.toByteArray(Charsets.UTF_8))
                out?.flush()
            } catch (_: Exception) {
                closeQuietly()
            }
        }
    }

    fun sendChannelNumber(digits: String) {
        executor.execute {
            if (!ensureConnected()) return@execute
            try {
                for (ch in digits) {
                    val code = KEY_CODES[ch.toString()] ?: continue
                    val downCmd = "sendevent /dev/input/event0 1 $code 1; sendevent /dev/input/event0 0 0 0\n"
                    val upCmd = "sendevent /dev/input/event0 1 $code 0; sendevent /dev/input/event0 0 0 0\n"
                    out?.write(downCmd.toByteArray(Charsets.UTF_8))
                    out?.flush()
                    Thread.sleep(160)
                    out?.write(upCmd.toByteArray(Charsets.UTF_8))
                    out?.flush()
                    Thread.sleep(140)
                }
            } catch (_: Exception) {
                closeQuietly()
            }
        }
    }

    /**
     * Independent in-app launcher unlock over Telnet (triggered by long-pressing TV button).
     */
    fun unlockLauncher() {
        val cmd = "am start -a android.intent.action.MAIN -c android.intent.category.HOME; " +
                  "settings put secure enabled_accessibility_services ''; " +
                  "input keyevent 3"
        sendRaw(cmd)
    }

    fun checkStandby(onResult: (String) -> Unit) {
        executor.execute {
            try {
                if (!ensureConnected()) {
                    onResult("DISCONNECTED")
                    return@execute
                }
                val inp = socket?.getInputStream() ?: return@execute
                while (inp.available() > 0) inp.skip(inp.available().toLong())
                out?.write("grep -m1 RunStatus /proc/msp/hdmi0\n".toByteArray())
                out?.flush()
                Thread.sleep(160)
                val buf = ByteArray(512)
                val n = if (inp.available() > 0) inp.read(buf) else 0
                val text = if (n > 0) String(buf, 0, n) else ""
                when {
                    text.contains("OPEN STOP") -> onResult("OFF")
                    text.contains("START") -> onResult("ON")
                    else -> onResult("ON")
                }
            } catch (_: Exception) {
                onResult("DISCONNECTED")
            }
        }
    }

    fun closeQuietly() {
        try { out?.close() } catch (_: Exception) {}
        try { socket?.close() } catch (_: Exception) {}
        out = null
        socket = null
    }

    companion object {
        // 100% live-verified Linux input keycodes from Icone Iron Pro (/dev/input/event0)
        val KEY_CODES = mapOf(
            "POWER"       to 116, // KEY_POWER
            "0"           to 11,  // KEY_0
            "1"           to 2,   // KEY_1
            "2"           to 3,   // KEY_2
            "3"           to 4,   // KEY_3
            "4"           to 5,   // KEY_4
            "5"           to 6,   // KEY_5
            "6"           to 7,   // KEY_6
            "7"           to 8,   // KEY_7
            "8"           to 9,   // KEY_8
            "9"           to 10,  // KEY_9
            "VOD"         to 187, // KEY_F17
            "IP/SAT"      to 188, // KEY_F18
            "INFO"        to 358, // KEY_INFO (short=info, hold=signal)
            "RECALL"      to 752, // 0x02f0 (1 press=~14 last ch, 2 presses=toggle last 2)
            "MENU"        to 139, // KEY_MENU
            "RECENT_APPS" to 184, // KEY_F14 (MENU long-press -> background apps)
            "EXIT"        to 1,   // KEY_ESC (verified real EXIT)
            "UP"          to 103, // KEY_UP
            "DOWN"        to 108, // KEY_DOWN
            "LEFT"        to 105, // KEY_LEFT
            "RIGHT"       to 106, // KEY_RIGHT
            "OK"          to 28,  // KEY_ENTER
            "FAVORITE"    to 364, // KEY_FAVORITES
            "EPG"         to 362, // KEY_PROGRAM
            "PLAYLIST"    to 366, // KEY_PVR
            "VOL_UP"      to 115, // KEY_VOLUMEUP
            "VOL_DOWN"    to 114, // KEY_VOLUMEDOWN
            "MUTE"        to 113, // KEY_MUTE
            "CH_UP"       to 402, // KEY_CHANNELUP
            "CH_DOWN"     to 403, // KEY_CHANNELDOWN
            "RED"         to 59,  // KEY_F1
            "GREEN"       to 60,  // KEY_F2
            "YELLOW"      to 61,  // KEY_F3
            "BLUE"        to 62,  // KEY_F4 (hold=installed plugins)
            "CURSOR"      to 481, // KEY_FN_S (live-verified mouse cursor)
            "PIP"         to 68,  // KEY_F10 (live-verified PIP)
            "SUBTITLE"    to 66,  // KEY_F8 (live-verified SUBTITLE)
            "TELETEXT"    to 67,  // KEY_F9 (live-verified TELETEXT)
            "V.FORMAT"    to 63,  // KEY_F5
            "RESOLUTION"  to 479, // KEY_FN_2
            "RADIO/TV"    to 377, // KEY_TV
            "SLEEP"       to 64,  // KEY_F6
            "REW"         to 168, // KEY_REWIND
            "PLAY"        to 207, // KEY_PLAY
            "PAUSE"       to 164, // KEY_PLAYPAUSE
            "FWD"         to 159, // KEY_FORWARD
            "PREV"        to 165, // KEY_PREVIOUSSONG
            "STOP"        to 128, // KEY_STOP
            "REC"         to 167, // KEY_RECORD
            "NEXT"        to 163  // KEY_NEXTSONG
        )
    }
}
