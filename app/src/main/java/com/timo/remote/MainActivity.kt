package com.timo.remote

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var telnet: TelnetClient
    private val mainHandler = Handler(Looper.getMainLooper())
    private val statusRunnable = object : Runnable {
        override fun run() {
            telnet.checkStandby { state ->
                mainHandler.post {
                    webView.evaluateJavascript("if(window.setReceiverState)window.setReceiverState('$state');", null)
                }
            }
            mainHandler.postDelayed(this, 6000)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Full-screen edge-to-edge matching the approved preview
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.statusBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        val prefs = getSharedPreferences("timo_remote", Context.MODE_PRIVATE)
        val ip = prefs.getString("receiver_ip", "192.168.1.15") ?: "192.168.1.15"
        telnet = TelnetClient(ip, 23)

        webView = WebView(this).apply {
            setBackgroundColor(0xFF191A1D.toInt())
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            webViewClient = WebViewClient()
            addJavascriptInterface(RemoteBridge(), "TimoNative")
            loadUrl("file:///android_asset/index.html")
        }
        setContentView(webView)
    }

    override fun onResume() {
        super.onResume()
        mainHandler.post(statusRunnable)
    }

    override fun onPause() {
        super.onPause()
        mainHandler.removeCallbacks(statusRunnable)
    }

    override fun onDestroy() {
        super.onDestroy()
        telnet.closeQuietly()
    }

    inner class RemoteBridge {
        @JavascriptInterface
        fun sendKey(key: String, eventType: String) {
            if (key == "LAUNCHER_UNLOCK") {
                vibrate(60)
                telnet.unlockLauncher()
                return
            }
            if (key == "SOURCE") {
                if (eventType == "DOWN" || eventType == "TAP") {
                    vibrate(25)
                    telnet.sendKeyeventFallback("KEYCODE_TV_INPUT")
                }
                return
            }
            val code = TelnetClient.KEY_CODES[key] ?: return
            when (eventType) {
                "DOWN" -> {
                    vibrate(22)
                    telnet.sendKeyEvent(code, true)
                }
                "UP" -> telnet.sendKeyEvent(code, false)
                else -> {
                    vibrate(22)
                    telnet.sendKeyEvent(code, true)
                    telnet.sendKeyEvent(code, false)
                }
            }
        }

        private fun vibrate(ms: Long) {
            try {
                val v = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
                v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
            } catch (_: Exception) {}
        }
    }
}
