package com.timo.remote

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.RecognizerIntent
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var telnet: TelnetClient
    private val mainHandler = Handler(Looper.getMainLooper())

    private val voiceLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        setMicState(false)
        if (result.resultCode == RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (spoken.isNotEmpty()) {
                handleVoiceCommand(spoken)
            }
        }
    }

    private val statusRunnable = object : Runnable {
        override fun run() {
            telnet.checkStandby { state ->
                mainHandler.post {
                    webView.evaluateJavascript(
                        "if(window.setReceiverState)window.setReceiverState('$state');", null
                    )
                }
            }
            mainHandler.postDelayed(this, 6000)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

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

    private fun setMicState(listening: Boolean) {
        mainHandler.post {
            webView.evaluateJavascript(
                "if(window.setMicState)window.setMicState($listening);", null
            )
        }
    }

    private fun startVoiceInput() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-EG")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ar-EG")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "قول الأمر الصوتي...")
        }
        setMicState(true)
        try {
            voiceLauncher.launch(intent)
        } catch (_: ActivityNotFoundException) {
            setMicState(false)
            Toast.makeText(this, "خدمة المايك غير متوفرة", Toast.LENGTH_SHORT).show()
        }
    }

    private fun normalizeArabic(text: String): String {
        return text.lowercase()
            .replace("أ", "ا").replace("إ", "ا").replace("آ", "ا")
            .replace("ة", "ه").replace("ى", "ي")
            .replace("٠", "0").replace("١", "1").replace("٢", "2").replace("٣", "3").replace("٤", "4")
            .replace("٥", "5").replace("٦", "6").replace("٧", "7").replace("٨", "8").replace("٩", "9")
            .trim()
    }

    private fun handleVoiceCommand(raw: String) {
        val t = normalizeArabic(raw)
        val digits = t.filter { it.isDigit() }
        // Pure or explicit channel number command
        if (digits.isNotEmpty() && (t.all { it.isDigit() || it.isWhitespace() } ||
            t.contains("قناه") || t.contains("رقم") || t.contains("هات"))) {
            telnet.sendChannelNumber(digits)
            return
        }

        when {
            t.contains("لانشر") -> telnet.unlockLauncher()
            t.contains("خلفيه") || t.contains("تطبيقات") || t.contains("مفتوحه") ->
                TelnetClient.KEY_CODES["RECENT_APPS"]?.let { telnet.sendTap(it) }
            t.contains("اشاره") || t.contains("سيجنال") ->
                TelnetClient.KEY_CODES["INFO"]?.let { telnet.sendTap(it, 1300L) }
            t.contains("بلوجن") || t.contains("بلاجن") || t.contains("اضافات") ->
                TelnetClient.KEY_CODES["BLUE"]?.let { telnet.sendTap(it, 1300L) }
            t.contains("معلومات") || t.contains("انفو") ->
                TelnetClient.KEY_CODES["INFO"]?.let { telnet.sendTap(it) }
            t.contains("علي") || t.contains("زود") || t.contains("اعلي") ->
                repeat(3) { TelnetClient.KEY_CODES["VOL_UP"]?.let { telnet.sendTap(it, 120L) } }
            t.contains("وطي") || t.contains("نقص") || t.contains("خفض") ->
                repeat(3) { TelnetClient.KEY_CODES["VOL_DOWN"]?.let { telnet.sendTap(it, 120L) } }
            t.contains("كتم") || t.contains("صامت") || t.contains("اكتم") ->
                TelnetClient.KEY_CODES["MUTE"]?.let { telnet.sendTap(it) }
            t.contains("منيو") || t.contains("قايمه") || t.contains("قائمه") ->
                TelnetClient.KEY_CODES["MENU"]?.let { telnet.sendTap(it) }
            t.contains("اكزت") || t.contains("خروج") || t.contains("رجوع") || t.contains("اقفل القايمه") ->
                TelnetClient.KEY_CODES["EXIT"]?.let { telnet.sendTap(it) }
            t.contains("ريكال") || t.contains("السابقه") || t.contains("اخر القنوات") ->
                TelnetClient.KEY_CODES["RECALL"]?.let { telnet.sendTap(it) }
            t.contains("ماوس") || t.contains("موس") || t.contains("مؤشر") ->
                TelnetClient.KEY_CODES["CURSOR"]?.let { telnet.sendTap(it) }
            t.contains("دليل") || t.contains("جدول") || t.contains("برامج") ->
                TelnetClient.KEY_CODES["EPG"]?.let { telnet.sendTap(it) }
            t.contains("بعده") || t.contains("تاليه") || t.contains("قدام") ->
                TelnetClient.KEY_CODES["CH_UP"]?.let { telnet.sendTap(it) }
            t.contains("قبله") || t.contains("ورا") ->
                TelnetClient.KEY_CODES["CH_DOWN"]?.let { telnet.sendTap(it) }
            t.contains("اوك") || t.contains("موافق") ->
                TelnetClient.KEY_CODES["OK"]?.let { telnet.sendTap(it) }
            t.contains("اقفل") || t.contains("طفي") || t.contains("اطفي") || t.contains("شغل") || t.contains("افتح") ->
                TelnetClient.KEY_CODES["POWER"]?.let { telnet.sendTap(it) }
            else -> Toast.makeText(this, "أمر غير معروف: $raw", Toast.LENGTH_SHORT).show()
        }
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
        fun startVoice() {
            vibrate(25)
            mainHandler.post { startVoiceInput() }
        }

        @JavascriptInterface
        fun sendKey(key: String, eventType: String) {
            if (key == "LAUNCHER_UNLOCK") {
                vibrate(60)
                telnet.unlockLauncher()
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
                    telnet.sendTap(code)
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
