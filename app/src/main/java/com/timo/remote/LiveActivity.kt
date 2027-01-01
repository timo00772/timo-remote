package com.timo.remote

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.ByteArrayOutputStream
import java.net.BindException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

class LiveActivity : AppCompatActivity(), SurfaceHolder.Callback {

    private lateinit var surfaceView: SurfaceView
    private lateinit var overlay: FrameLayout
    private lateinit var tuningBox: LinearLayout
    private lateinit var telnet: TelnetClient
    private val mainHandler = Handler(Looper.getMainLooper())

    private val running = AtomicBoolean(false)
    private val stopping = AtomicBoolean(false)
    @Volatile private var audioMuted = false
    @Volatile private var overlayAlpha = 0.28f
    @Volatile private var overlayVisible = true
    @Volatile private var videoSurface: Surface? = null
    @Volatile private var remoteId = "TimoRemote_${(System.currentTimeMillis() % 10000)}"
    private var receiverIp = "192.168.1.15"
    private var videoSocket: DatagramSocket? = null
    private var audioSocket: DatagramSocket? = null
    private val glassViews = mutableListOf<View>()

    private val hideRunnable = Runnable { setOverlayVisible(false) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.layoutDirection = android.view.View.LAYOUT_DIRECTION_LTR
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        receiverIp = intent.getStringExtra("receiver_ip") ?: "192.168.1.15"
        telnet = TelnetClient(receiverIp, 23)

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        surfaceView = SurfaceView(this).apply {
            holder.addCallback(this@LiveActivity)
            setOnClickListener {
                if (tuningBox.visibility == View.VISIBLE) {
                    tuningBox.visibility = View.GONE
                    resetHideTimer()
                } else {
                    setOverlayVisible(!overlayVisible)
                }
            }
        }
        root.addView(surfaceView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))

        overlay = buildOverlay()
        root.addView(overlay, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))

        setContentView(root)
        resetHideTimer()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun glassBg(alpha: Float = overlayAlpha, stroke: Boolean = true, color: Int = 0x0C0E12, radiusDp: Float = 999f): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * resources.displayMetrics.density
            val a = (alpha.coerceIn(0.0f, 0.85f) * 255).toInt()
            setColor((a shl 24) or (color and 0xFFFFFF))
            if (stroke) {
                val sa = ((alpha + 0.16f).coerceIn(0.18f, 0.7f) * 255).toInt()
                setStroke(dp(1), (sa shl 24) or 0xFFFFFF)
            }
        }
    }

    private fun makeIconBtn(label: String, sizeDp: Int = 46, textSizeSp: Float = 16f, isDanger: Boolean = false, onClick: (View) -> Unit): TextView {
        val tv = TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = textSizeSp
            gravity = Gravity.CENTER
            background = if (isDanger) glassBg(0.45f, true, 0xDC2626) else glassBg()
            setOnClickListener {
                vibrate(18)
                onClick(it)
                resetHideTimer()
            }
        }
        if (!isDanger) glassViews.add(tv)
        val lp = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        tv.layoutParams = lp
        return tv
    }

    private fun buildOverlay(): FrameLayout {
        val wrap = FrameLayout(this)

        // Top bar: LIVE chip (left) | Tuning + Close (right)
        val topBar = FrameLayout(this).apply { setPadding(dp(18), dp(14), dp(18), 0) }
        val liveChip = TextView(this).apply {
            text = "● LIVE  720p"
            setTextColor(Color.WHITE)
            textSize = 11f
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = glassBg()
        }
        glassViews.add(liveChip)
        topBar.addView(liveChip, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.LEFT or Gravity.CENTER_VERTICAL
        ))

        val topRight = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val tuneBtn = makeIconBtn("⚙", 38, 16f) {
            tuningBox.visibility = if (tuningBox.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            if (tuningBox.visibility == View.VISIBLE) mainHandler.removeCallbacks(hideRunnable)
        }
        val closeBtn = makeIconBtn("✕", 38, 15f, true) {
            finish()
        }
        (closeBtn.layoutParams as LinearLayout.LayoutParams).marginStart = dp(8)
        topRight.addView(tuneBtn)
        topRight.addView(closeBtn)
        topBar.addView(topRight, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.RIGHT or Gravity.CENTER_VERTICAL
        ))
        wrap.addView(topBar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP
        ))

        // Compact opacity slider popover
        tuningBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = glassBg(0.75f, true, 0x101216, 14f)
            val seek = SeekBar(this@LiveActivity).apply {
                max = 65
                progress = (overlayAlpha * 100).toInt()
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        overlayAlpha = p / 100f
                        glassViews.forEach { it.background = glassBg(overlayAlpha) }
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })
            }
            addView(seek, LinearLayout.LayoutParams(dp(160), LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        wrap.addView(tuningBox, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.RIGHT
        ).apply { topMargin = dp(58); marginEnd = dp(18) })

        // Left rail: SAT & MENU
        val leftCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            val sat = makeIconBtn("SAT", 48, 11f) { sendKey("FAVORITE") }
            val menu = makeIconBtn("☰", 48, 18f) { sendKey("MENU") }
            (menu.layoutParams as LinearLayout.LayoutParams).topMargin = dp(14)
            addView(sat)
            addView(menu)
        }
        wrap.addView(leftCol, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.LEFT or Gravity.CENTER_VERTICAL
        ).apply { marginStart = dp(20) })

        // Right rail: Circular D-Pad ONLY (UP/DOWN = CH, LEFT/RIGHT = VOL, OK)
        val dpadSize = dp(148)
        val dpad = FrameLayout(this).apply {
            background = glassBg()
        }
        glassViews.add(dpad)
        fun dirBtn(lbl: String, key: String, grav: Int, wDp: Int, hDp: Int): TextView {
            return TextView(this).apply {
                text = lbl
                setTextColor(Color.WHITE)
                textSize = 16f
                gravity = Gravity.CENTER
                setOnClickListener { vibrate(16); sendKey(key); resetHideTimer() }
                dpad.addView(this, FrameLayout.LayoutParams(dp(wDp), dp(hDp), grav))
            }
        }
        dirBtn("▲", "UP", Gravity.TOP or Gravity.CENTER_HORIZONTAL, 56, 44)
        dirBtn("▼", "DOWN", Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 56, 44)
        dirBtn("◄", "LEFT", Gravity.LEFT or Gravity.CENTER_VERTICAL, 44, 56)
        dirBtn("►", "RIGHT", Gravity.RIGHT or Gravity.CENTER_VERTICAL, 44, 56)
        val okBtn = TextView(this).apply {
            text = "OK"
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
            background = glassBg(0.32f, true, 0xFFFFFF)
            setOnClickListener { vibrate(20); sendKey("OK"); resetHideTimer() }
        }
        dpad.addView(okBtn, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER))
        wrap.addView(dpad, FrameLayout.LayoutParams(dpadSize, dpadSize, Gravity.RIGHT or Gravity.CENTER_VERTICAL).apply {
            marginEnd = dp(20)
        })

        // Bottom dock: Single Mute | INFO | CC | EXIT
        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = glassBg()
        }
        glassViews.add(dock)
        fun dockItem(lbl: String, onClick: (TextView) -> Unit): TextView {
            return TextView(this).apply {
                text = lbl
                setTextColor(Color.WHITE)
                textSize = 13f
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(6), dp(12), dp(6))
                setOnClickListener { vibrate(16); onClick(this); resetHideTimer() }
            }
        }
        dock.addView(dockItem("🔊") { tv ->
            audioMuted = !audioMuted
            tv.text = if (audioMuted) "🔇" else "🔊"
        })
        dock.addView(dockItem("ⓘ") { sendKey("INFO") })
        dock.addView(dockItem("CC") { sendKey("SUBTITLE") })
        dock.addView(dockItem("↩") { sendKey("EXIT") })

        wrap.addView(dock, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply { bottomMargin = dp(14) })

        return wrap
    }

    private fun setOverlayVisible(vis: Boolean) {
        overlayVisible = vis
        overlay.animate().alpha(if (vis) 1f else 0f).setDuration(220).withEndAction {
            overlay.visibility = if (vis) View.VISIBLE else View.INVISIBLE
        }.start()
        if (vis) {
            overlay.visibility = View.VISIBLE
            resetHideTimer()
        } else {
            tuningBox.visibility = View.GONE
            mainHandler.removeCallbacks(hideRunnable)
        }
    }

    private fun resetHideTimer() {
        mainHandler.removeCallbacks(hideRunnable)
        if (overlayVisible && tuningBox.visibility != View.VISIBLE) {
            mainHandler.postDelayed(hideRunnable, 4500L)
        }
    }

    private fun sendKey(key: String) {
        TelnetClient.KEY_CODES[key]?.let { telnet.sendTap(it) }
    }

    private fun vibrate(ms: Long) {
        try {
            val v = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            if (Build.VERSION.SDK_INT >= 26) {
                v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(ms)
            }
        } catch (_: Exception) {}
    }

    private fun showStreamError(message: String) {
        mainHandler.post {
            if (!isFinishing && !isDestroyed) {
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun createLegacyAudioTrack(bufferSize: Int): AudioTrack {
        return AudioTrack(
            AudioManager.STREAM_MUSIC,
            48000,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize,
            AudioTrack.MODE_STREAM
        )
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        videoSurface = holder.surface
        startStream()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        stopStream()
        videoSurface = null
    }

    private fun getLocalIp(): String {
        return try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return "0.0.0.0"
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val a = addrs.nextElement()
                    if (a is Inet4Address && !a.isLoopbackAddress) {
                        val ip = a.hostAddress ?: continue
                        if (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) return ip
                    }
                }
            }
            "0.0.0.0"
        } catch (_: Exception) { "0.0.0.0" }
    }

    private fun soapPost(path: String, serviceType: String, action: String, innerXml: String): String {
        val body = "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
            "<s:Body><u:$action xmlns:u=\"$serviceType\">$innerXml</u:$action></s:Body></s:Envelope>"
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val req = "POST $path HTTP/1.1\r\n" +
            "HOST: $receiverIp:49152\r\n" +
            "CONTENT-TYPE: text/xml; charset=\"utf-8\"\r\n" +
            "SOAPACTION: \"$serviceType#$action\"\r\n" +
            "CONTENT-LENGTH: ${bodyBytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        var s: Socket? = null
        return try {
            s = Socket()
            s.connect(InetSocketAddress(receiverIp, 49152), 2500)
            s.soTimeout = 2500
            val out = s.getOutputStream()
            out.write(req.toByteArray(Charsets.UTF_8))
            out.write(bodyBytes)
            out.flush()
            val inp = s.getInputStream()
            val buf = ByteArray(2048)
            val baos = ByteArrayOutputStream()
            while (true) {
                val n = inp.read(buf)
                if (n <= 0) break
                baos.write(buf, 0, n)
            }
            baos.toString("UTF-8")
        } catch (_: Exception) {
            ""
        } finally {
            try { s?.close() } catch (_: Exception) {}
        }
    }

    private fun startStream() {
        if (!running.compareAndSet(false, true)) return
        stopping.set(false)
        val myIp = getLocalIp()
        if (myIp == "0.0.0.0") {
            running.set(false)
            showStreamError("تعذر بدء البث: لم يتم العثور على IP محلي للجهاز (تحقق من اتصال Wi-Fi)")
            return
        }

        // Start Video + Audio UDP decoder threads first so no SPS/PPS is missed
        Thread({ runVideoLoop() }, "live-video").start()
        Thread({ runAudioLoop() }, "live-audio").start()

        // UPnP Mirror handshake + Keepalive Ping loop
        Thread({
            val acUrl = "/upnp/service/AccessControlServer/Control"
            val acType = "urn:schemas-upnp-org:service:AccessControlServer:1"
            val mcUrl = "/upnp/service/MirrorControlServer/Control"
            val mcType = "urn:schemas-upnp-org:service:MirrorControlServer:1"

            soapPost(acUrl, acType, "Hello",
                "<RemoteID>$remoteId</RemoteID><RemoteIP>$myIp</RemoteIP><Version>1.0</Version><DeviceInfo>Android</DeviceInfo><SDKVersion>1.0</SDKVersion>")
            val param = "fps=25,resend=0,cip=$myIp,cport=19888,video_play=1,audio_play=1,source=h264,latency=0"
            soapPost(mcUrl, mcType, "SetMirrorParameter",
                "<RemoteID>$remoteId</RemoteID><MirrorParameter>$param</MirrorParameter>")
            soapPost(mcUrl, mcType, "StartMirror", "<RemoteID>$remoteId</RemoteID>")

            var pingTime = 1
            while (running.get()) {
                try { Thread.sleep(2500L) } catch (_: InterruptedException) { break }
                if (!running.get()) break
                soapPost(acUrl, acType, "Ping", "<RemoteID>$remoteId</RemoteID><PingTime>$pingTime</PingTime>")
                pingTime++
            }
        }, "live-upnp").start()
    }

    private fun stopStream() {
        if (!stopping.compareAndSet(false, true)) return
        running.set(false)
        try { videoSocket?.close() } catch (_: Exception) {}
        try { audioSocket?.close() } catch (_: Exception) {}
        videoSocket = null
        audioSocket = null

        val rid = remoteId
        Thread({
            soapPost("/upnp/service/MirrorControlServer/Control",
                "urn:schemas-upnp-org:service:MirrorControlServer:1", "StopMirror", "<RemoteID>$rid</RemoteID>")
            soapPost("/upnp/service/AccessControlServer/Control",
                "urn:schemas-upnp-org:service:AccessControlServer:1", "Byebye", "<RemoteID>$rid</RemoteID>")
        }, "live-stop").start()
    }

    private fun feedCodec(codec: MediaCodec, data: ByteArray, offset: Int, length: Int) {
        if (length <= 0) return
        val inIdx = codec.dequeueInputBuffer(8000)
        if (inIdx >= 0) {
            val buf = codec.getInputBuffer(inIdx) ?: return
            buf.clear()
            val copyLen = minOf(length, buf.remaining())
            buf.put(data, offset, copyLen)
            codec.queueInputBuffer(inIdx, 0, copyLen, System.nanoTime() / 1000L, 0)
        }
        val info = MediaCodec.BufferInfo()
        while (true) {
            val outIdx = codec.dequeueOutputBuffer(info, 0)
            if (outIdx >= 0) {
                codec.releaseOutputBuffer(outIdx, true)
            } else {
                break
            }
        }
    }

    private fun runVideoLoop() {
        val surface = videoSurface ?: return
        var codec: MediaCodec? = null
        try {
            val sock = DatagramSocket(null)
            try {
                sock.reuseAddress = true
                sock.receiveBufferSize = 1024 * 1024
                sock.bind(InetSocketAddress(11111))
                sock.soTimeout = 1500
            } catch (_: BindException) {
                try { sock.close() } catch (_: Exception) {}
                showStreamError("تعذر بدء البث: منفذ UDP 11111 مستخدم بالفعل (BindException)")
                stopStream()
                return
            }
            videoSocket = sock

            val fmt = MediaFormat.createVideoFormat("video/avc", 1280, 720)
            codec = MediaCodec.createDecoderByType("video/avc").apply {
                configure(fmt, surface, null, 0)
                start()
            }

            val pktBuf = ByteArray(2048)
            val pkt = DatagramPacket(pktBuf, pktBuf.size)
            val fuBuf = ByteArrayOutputStream(262144)
            val nalStart = byteArrayOf(0, 0, 0, 1)

            while (running.get()) {
                try {
                    sock.receive(pkt)
                } catch (_: Exception) {
                    continue
                }
                val len = pkt.length
                if (len <= 12) continue
                val b0 = pktBuf[0].toInt() and 0xFF
                val cc = b0 and 0x0F
                var off = 12 + cc * 4
                if ((b0 and 0x10) != 0 && off + 4 <= len) {
                    val extWords = ((pktBuf[off + 2].toInt() and 0xFF) shl 8) or (pktBuf[off + 3].toInt() and 0xFF)
                    off += 4 + extWords * 4
                }
                var end = len
                if ((b0 and 0x20) != 0 && end > off) {
                    val pad = pktBuf[end - 1].toInt() and 0xFF
                    end -= pad
                }
                if (off >= end) continue

                val nalHdr = pktBuf[off].toInt() and 0xFF
                val nalType = nalHdr and 0x1F
                when (nalType) {
                    in 1..23 -> {
                        val out = ByteArray(4 + (end - off))
                        System.arraycopy(nalStart, 0, out, 0, 4)
                        System.arraycopy(pktBuf, off, out, 4, end - off)
                        feedCodec(codec, out, 0, out.size)
                    }
                    24 -> { // STAP-A
                        var p = off + 1
                        while (p + 2 <= end) {
                            val nSize = ((pktBuf[p].toInt() and 0xFF) shl 8) or (pktBuf[p + 1].toInt() and 0xFF)
                            p += 2
                            if (p + nSize > end) break
                            val out = ByteArray(4 + nSize)
                            System.arraycopy(nalStart, 0, out, 0, 4)
                            System.arraycopy(pktBuf, p, out, 4, nSize)
                            feedCodec(codec, out, 0, out.size)
                            p += nSize
                        }
                    }
                    28 -> { // FU-A
                        if (off + 2 > end) continue
                        val fuHdr = pktBuf[off + 1].toInt() and 0xFF
                        val isStart = (fuHdr and 0x80) != 0
                        val isEnd = (fuHdr and 0x40) != 0
                        if (isStart) {
                            fuBuf.reset()
                            fuBuf.write(nalStart)
                            fuBuf.write((nalHdr and 0xE0) or (fuHdr and 0x1F))
                        }
                        fuBuf.write(pktBuf, off + 2, end - (off + 2))
                        if (isEnd && fuBuf.size() > 4) {
                            val frame = fuBuf.toByteArray()
                            feedCodec(codec, frame, 0, frame.size)
                            fuBuf.reset()
                        }
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            try { videoSocket?.close() } catch (_: Exception) {}
        }
    }

    private fun runAudioLoop() {
        var codec: MediaCodec? = null
        var track: AudioTrack? = null
        try {
            val sock = DatagramSocket(null)
            try {
                sock.reuseAddress = true
                sock.receiveBufferSize = 256 * 1024
                sock.bind(InetSocketAddress(19890))
                sock.soTimeout = 1500
            } catch (_: BindException) {
                try { sock.close() } catch (_: Exception) {}
                showStreamError("تعذر بدء البث: منفذ UDP 19890 مستخدم بالفعل (BindException)")
                stopStream()
                return
            }
            audioSocket = sock

            val fmt = MediaFormat.createAudioFormat("audio/mp4a-latm", 48000, 2).apply {
                setByteBuffer("csd-0", ByteBuffer.wrap(byteArrayOf(0x11.toByte(), 0x90.toByte())))
            }
            codec = MediaCodec.createDecoderByType("audio/mp4a-latm").apply {
                configure(fmt, null, null, 0)
                start()
            }

            val minBuf = AudioTrack.getMinBufferSize(48000, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            val bufSize = maxOf(minBuf, 8192)
            track = if (Build.VERSION.SDK_INT >= 26) {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(48000)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build()
                    )
                    .setBufferSizeInBytes(bufSize)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            } else {
                createLegacyAudioTrack(bufSize)
            }
            track.play()

            val pktBuf = ByteArray(2048)
            val pkt = DatagramPacket(pktBuf, pktBuf.size)
            val info = MediaCodec.BufferInfo()

            while (running.get()) {
                try {
                    sock.receive(pkt)
                } catch (_: Exception) {
                    continue
                }
                val len = pkt.length
                // Skip 24-byte header + 7-byte ADTS header (total 31 bytes) when ADTS sync present
                var off = 31
                if (len <= off) continue
                if (!((pktBuf[24].toInt() and 0xFF) == 0xFF && (pktBuf[25].toInt() and 0xF0) == 0xF0)) {
                    // Fallback: scan for ADTS sync FF F1 / FF F9
                    var found = -1
                    for (i in 0 until minOf(len - 7, 64)) {
                        if ((pktBuf[i].toInt() and 0xFF) == 0xFF && (pktBuf[i + 1].toInt() and 0xF6) == 0xF0) {
                            found = i + 7
                            break
                        }
                    }
                    if (found < 0 || found >= len) continue
                    off = found
                }

                val inIdx = codec.dequeueInputBuffer(5000)
                if (inIdx >= 0) {
                    val ib = codec.getInputBuffer(inIdx) ?: continue
                    ib.clear()
                    val n = minOf(len - off, ib.remaining())
                    ib.put(pktBuf, off, n)
                    codec.queueInputBuffer(inIdx, 0, n, System.nanoTime() / 1000L, 0)
                }
                while (true) {
                    val outIdx = codec.dequeueOutputBuffer(info, 0)
                    if (outIdx >= 0) {
                        val ob = codec.getOutputBuffer(outIdx)
                        if (ob != null && info.size > 0 && !audioMuted) {
                            val pcm = ByteArray(info.size)
                            ob.position(info.offset)
                            ob.limit(info.offset + info.size)
                            ob.get(pcm)
                            track.write(pcm, 0, pcm.size)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                    } else break
                }
            }
        } catch (_: Exception) {
        } finally {
            try { track?.stop() } catch (_: Exception) {}
            try { track?.release() } catch (_: Exception) {}
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            try { audioSocket?.close() } catch (_: Exception) {}
        }
    }

    override fun onPause() {
        super.onPause()
        stopStream()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(hideRunnable)
        stopStream()
        telnet.closeQuietly(shutdownExecutor = true)
        super.onDestroy()
    }
}
