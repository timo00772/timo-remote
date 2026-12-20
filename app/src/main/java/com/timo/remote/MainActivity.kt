package com.timo.remote

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private val telnet = BoxTelnet()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgExec = Executors.newCachedThreadPool()
    private var speechRecognizer: SpeechRecognizer? = null
    private var cachedChannels: List<ChannelItem> = emptyList()
    private var isResumed = false

    private val prefs by lazy { getSharedPreferences("timo_remote", Context.MODE_PRIVATE) }

    private val statusPoller = object : Runnable {
        override fun run() {
            if (!isResumed) return
            bgExec.execute {
                val st = telnet.checkPowerStatus()
                runJs("window.onPowerStatus('$st')")
            }
            mainHandler.postDelayed(this, 3500)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val savedIp = prefs.getString("box_ip", "").orEmpty()
        val savedUser = prefs.getString("box_user", "").orEmpty()
        val savedPass = prefs.getString("box_pass", "").orEmpty()
        if (savedIp.isNotBlank()) {
            telnet.configure(savedIp, savedUser, savedPass)
        }
        cachedChannels = ChannelSync.loadLocalCache(this)

        webView = WebView(this)
        setContentView(webView)
        webView.setBackgroundColor(0xFF090C12.toInt())
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
        }
        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                pushInitialState()
            }
        }
        webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")
        webView.loadUrl("file:///android_asset/index.html")
    }

    override fun onResume() {
        super.onResume()
        isResumed = true
        mainHandler.removeCallbacks(statusPoller)
        mainHandler.post(statusPoller)
    }

    override fun onPause() {
        isResumed = false
        mainHandler.removeCallbacks(statusPoller)
        stopVoiceInternal()
        super.onPause()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(statusPoller)
        stopVoiceInternal()
        telnet.close()
        bgExec.shutdownNow()
        super.onDestroy()
    }

    private fun pushInitialState() {
        val snd = prefs.getBoolean("sound_on", true)
        val vib = prefs.getBoolean("vib_on", true)
        runJs("window.initFromAndroid(${JSONObject.quote(ChannelSync.toJson(cachedChannels))}, $snd, $vib)")
    }

    private fun runJs(script: String) {
        mainHandler.post {
            try {
                webView.evaluateJavascript(script, null)
            } catch (_: Throwable) {}
        }
    }

    private fun vibrateMs(ms: Long) {
        if (!prefs.getBoolean("vib_on", true)) return
        try {
            val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(ms)
            }
        } catch (_: Throwable) {}
    }

    private fun startVoiceInternal() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 101)
            return
        }
        mainHandler.post {
            try {
                stopVoiceInternal()
                val sr = SpeechRecognizer.createSpeechRecognizer(this)
                speechRecognizer = sr
                sr.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) { runJs("window.onVoiceState(true)") }
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() { runJs("window.onVoiceState(false)") }
                    override fun onError(error: Int) { runJs("window.onVoiceState(false)") }
                    override fun onResults(results: Bundle?) {
                        runJs("window.onVoiceState(false)")
                        val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                        if (spoken.isNotBlank()) handleVoiceCommand(spoken)
                    }
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-EG")
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }
                sr.startListening(intent)
            } catch (_: Throwable) {
                runJs("window.onVoiceState(false)")
            }
        }
    }

    private fun stopVoiceInternal() {
        try {
            speechRecognizer?.destroy()
        } catch (_: Throwable) {}
        speechRecognizer = null
    }

    private fun handleVoiceCommand(raw: String) {
        bgExec.execute {
            val match = ChannelSync.findBestMatch(cachedChannels, raw)
            if (match != null) {
                telnet.dialChannel(match.num)
                runJs("window.showToast(${JSONObject.quote(match.name)})")
            } else {
                runJs("window.showToast(${JSONObject.quote(raw)})")
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101 && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startVoiceInternal()
        } else {
            runJs("window.onVoiceState(false)")
        }
    }

    inner class AndroidBridge {
        @JavascriptInterface
        fun sendKey(label: String) {
            vibrateMs(35)
            telnet.sendButton(label)
        }

        @JavascriptInterface
        fun fixLauncher() {
            vibrateMs(65)
            telnet.fixLauncher { ok ->
                runJs(if (ok) "window.showToast('تم')" else "window.showToast('تعذر الاتصال')")
            }
        }

        @JavascriptInterface
        fun dialChannel(num: String, name: String) {
            vibrateMs(35)
            telnet.dialChannel(num)
            runJs("window.showToast(${JSONObject.quote(name)})")
        }

        @JavascriptInterface
        fun startVoice() {
            vibrateMs(35)
            startVoiceInternal()
        }

        @JavascriptInterface
        fun scanDevices() {
            bgExec.execute {
                val found = LanScanner.scan(this@MainActivity)
                val arr = JSONArray()
                for (b in found) {
                    arr.put(JSONObject().put("ip", b.ip).put("name", b.name))
                }
                runJs("window.onDevicesScanned(${JSONObject.quote(arr.toString())})")
            }
        }

        @JavascriptInterface
        fun connectBox(ip: String, user: String, pass: String) {
            val cleanIp = ip.trim()
            if (!BoxTelnet.isPrivateLanIp(cleanIp)) {
                runJs("window.showToast('عنوان غير صالح')")
                return
            }
            prefs.edit()
                .putString("box_ip", cleanIp)
                .putString("box_user", user)
                .putString("box_pass", pass)
                .apply()
            telnet.configure(cleanIp, user, pass)
            runJs("window.showToast('تم الحفظ')")
            bgExec.execute {
                val st = telnet.checkPowerStatus()
                runJs("window.onPowerStatus('$st')")
            }
        }

        @JavascriptInterface
        fun syncChannels() {
            bgExec.execute {
                val list = ChannelSync.syncFromBox(this@MainActivity, telnet)
                cachedChannels = list
                runJs("window.onChannelsUpdated(${JSONObject.quote(ChannelSync.toJson(list))})")
                runJs(if (list.isNotEmpty()) "window.showToast('تم التحديث')" else "window.showToast('لا توجد قنوات')")
            }
        }

        @JavascriptInterface
        fun setSoundPref(enabled: Boolean) {
            prefs.edit().putBoolean("sound_on", enabled).apply()
        }

        @JavascriptInterface
        fun setVibPref(enabled: Boolean) {
            prefs.edit().putBoolean("vib_on", enabled).apply()
        }
    }
}
