package com.timo.remote

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.RecognizerIntent
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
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
                        "if(window.setReceiverState)window.setReceiverState('$state');", null,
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
        telnet = TelnetClient(ip, 23) { foundIp ->
            prefs.edit().putString("receiver_ip", foundIp).apply()
            showTip("تم الاتصال بالرسيفر: $foundIp")
        }

        webView = WebView(this).apply {
            setBackgroundColor(0xFF191A1D.toInt())
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val url = request?.url?.toString().orEmpty()
                    return !url.startsWith("file:///android_asset/")
                }
            }
            addJavascriptInterface(RemoteBridge(), "TimoNative")
            loadUrl("file:///android_asset/index.html")
        }
        setContentView(webView)
        ViewCompat.setOnApplyWindowInsetsListener(webView) { v, insets ->
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.setPadding(0, 0, 0, nav.bottom)
            insets
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView.evaluateJavascript("if(window.closeAllModals){window.closeAllModals();}else{false;}") { res ->
                    if (res != "true") {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                        isEnabled = true
                    }
                }
            }
        })
    }

    private fun setMicState(listening: Boolean) {
        mainHandler.post {
            webView.evaluateJavascript(
                "if(window.setMicState)window.setMicState($listening);", null,
            )
        }
    }

    private fun setCursorState(active: Boolean) {
        mainHandler.post {
            webView.evaluateJavascript(
                "if(window.setCursorState)window.setCursorState($active);", null,
            )
        }
    }

    private fun showTip(msg: String) {
        mainHandler.post {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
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
            showTip("خدمة المايك غير متوفرة")
        }
    }

    private fun normalizeArabic(text: String): String {
        return text.lowercase()
            .replace("َ", "").replace("ُ", "").replace("ِ", "")
            .replace("ّ", "").replace("ْ", "").replace("ً", "")
            .replace("ٌ", "").replace("ٍ", "")
            .replace("أ", "ا").replace("إ", "ا").replace("آ", "ا")
            .replace("ة", "ه").replace("ى", "ي")
            .replace("٠", "0").replace("١", "1").replace("٢", "2").replace("٣", "3").replace("٤", "4")
            .replace("٥", "5").replace("٦", "6").replace("٧", "7").replace("٨", "8").replace("٩", "9")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun handleVoiceCommand(raw: String) {
        val t = normalizeArabic(raw)
        val digits = t.filter { it.isDigit() }

        // 1. شغل قناة [رقم] (أو رقم مباشر)
        if (digits.isNotEmpty() && (
                t.all { it.isDigit() || it.isWhitespace() } ||
                t.contains("قناه") || t.contains("رقم") || t.contains("شغل") || t.contains("هات")
            )) {
            telnet.sendChannelNumber(digits)
            showTip("تم: قناة $digits")
            return
        }

        // Order matters to prevent substring collisions!
        when {
            // 18. فك اللانشر
            t.contains("لانشر") -> {
                telnet.unlockLauncher()
                showTip("تم: فك اللانشر")
            }
            // 4. خروج / رجوع (NO "اقفل القايمه" to avoid overlapping with MENU)
            t.contains("خروج") || t.contains("رجوع") || t.contains("اكزت") -> {
                TelnetClient.KEY_CODES["EXIT"]?.let { telnet.sendTap(it) }
                showTip("تم: خروج")
            }
            // 5. افتح الخلفية / التطبيقات / البرامج المفتوحة في الخلفية
            t.contains("خلفيه") || t.contains("تطبيقات") || t.contains("برامج") || t.contains("مفتوحه") -> {
                TelnetClient.KEY_CODES["RECENT_APPS"]?.let { telnet.sendTap(it) }
                showTip("تم: فتح البرامج في الخلفية")
            }
            // 3. افتح قائمة / منيو
            t.contains("منيو") || t.contains("قايمه") || t.contains("قائمه") -> {
                TelnetClient.KEY_CODES["MENU"]?.let { telnet.sendTap(it) }
                showTip("تم: القائمة")
            }
            // 6. افتح سات / الأقمار -> FAVORITE (364)
            t.contains("سات") || t.contains("اقمار") || t.contains("قمر") -> {
                TelnetClient.KEY_CODES["FAVORITE"]?.let { telnet.sendTap(it) }
                showTip("تم: FAVORITE")
            }
            // 7. لايف / بث / مباشر -> LiveActivity
            t.contains("لايف") || t.contains("بث") || t.contains("مباشر") -> {
                val i = Intent(this, LiveActivity::class.java)
                i.putExtra("receiver_ip", telnet.host)
                startActivity(i)
                showTip("تم: البث الحي")
            }
            // 8a. علي الصوت (avoid matching bare "على" -> "علي"!)
            t.contains("علي الصوت") || t.contains("اعلي الصوت") || t.contains("زود الصوت") ||
                t.contains("ارفع الصوت") || t.contains("زود") || t.contains("ارفع") || t == "علي" -> {
                repeat(3) { TelnetClient.KEY_CODES["VOL_UP"]?.let { telnet.sendTap(it, 120L) } }
                showTip("تم: الصوت +3")
            }
            // 8b. وطي الصوت
            t.contains("وطي الصوت") || t.contains("نقص الصوت") || t.contains("خفض الصوت") ||
                t.contains("وطي") || t.contains("نقص") || t.contains("خفض") -> {
                repeat(3) { TelnetClient.KEY_CODES["VOL_DOWN"]?.let { telnet.sendTap(it, 120L) } }
                showTip("تم: الصوت -3")
            }
            // 9. اكتم الصوت
            t.contains("كتم") || t.contains("اكتم") || t.contains("صامت") -> {
                TelnetClient.KEY_CODES["MUTE"]?.let { telnet.sendTap(it) }
                showTip("تم: كتم")
            }
            // 10a. القناة اللي بعدها
            t.contains("بعدها") || t.contains("بعده") || t.contains("تاليه") || t.contains("قدام") -> {
                TelnetClient.KEY_CODES["CH_UP"]?.let { telnet.sendTap(it) }
                showTip("تم: القناة التالية")
            }
            // 10b. القناة اللي قبلها
            t.contains("قبلها") || t.contains("قبله") || t.contains("ورا") -> {
                TelnetClient.KEY_CODES["CH_DOWN"]?.let { telnet.sendTap(it) }
                showTip("تم: القناة السابقة")
            }
            // 11. موافق / أوكي
            t.contains("موافق") || t.contains("اوكي") || t.contains("اوك") -> {
                TelnetClient.KEY_CODES["OK"]?.let { telnet.sendTap(it) }
                showTip("تم: موافق")
            }
            // 12. افتح ماوس -> CURSOR (481)
            t.contains("ماوس") || t.contains("موس") || t.contains("مؤشر") -> {
                TelnetClient.KEY_CODES["CURSOR"]?.let { val on = telnet.sendInstantToggle(it); setCursorState(on); showTip(if (on) "تم: تشغيل الماوس" else "تم: إخفاء الماوس") }
            }
            // 13. افتح بيب -> PIP (68)
            t.contains("بيب") || t.contains("pip") -> {
                TelnetClient.KEY_CODES["PIP"]?.let { telnet.sendTap(it) }
                showTip("تم: PIP")
            }
            // 14. الترجمة -> SUBTITLE (66)
            t.contains("ترجمه") || t.contains("سبتايتل") -> {
                TelnetClient.KEY_CODES["SUBTITLE"]?.let { telnet.sendTap(it) }
                showTip("تم: الترجمة")
            }
            // 15. الدليل -> EPG (362)
            t.contains("دليل") || t.contains("epg") -> {
                TelnetClient.KEY_CODES["EPG"]?.let { telnet.sendTap(it) }
                showTip("تم: EPG")
            }
            // 16. راديو -> toggle RADIO/TV (377)
            t.contains("راديو") -> {
                TelnetClient.KEY_CODES["RADIO/TV"]?.let { telnet.sendTap(it) }
                showTip("تم: تبديل راديو / تلفزيون")
            }
            // 17. نوم -> SLEEP (64) x2 (1st wakes OSD, 2nd +10 min)
            t.contains("نوم") || t.contains("سليب") -> {
                repeat(2) { TelnetClient.KEY_CODES["SLEEP"]?.let { telnet.sendTap(it, 120L) } }
                showTip("تم: نوم +10")
            }
            // 2. اقفل الرسيفر / افتح الرسيفر -> POWER (116)
            t.contains("اقفل الرسيفر") || t.contains("اطفي الرسيفر") || t.contains("طفي الرسيفر") ||
                t.contains("افتح الرسيفر") || t.contains("شغل الرسيفر") || t.contains("باور") ||
                t == "اقفل" || t == "اطفي" || t == "طفي" -> {
                TelnetClient.KEY_CODES["POWER"]?.let { telnet.sendTap(it) }
                showTip("تم: باور")
            }
            else -> showTip("أمر غير معروف: $raw")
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
        telnet.closeQuietly(shutdownExecutor = true)
    }

    inner class RemoteBridge {
        @JavascriptInterface
        fun openLive() {
            vibrate(25)
            mainHandler.post {
                val i = Intent(this@MainActivity, LiveActivity::class.java)
                i.putExtra("receiver_ip", telnet.host)
                startActivity(i)
            }
        }

        @JavascriptInterface
        fun openFacebook() {
            mainHandler.post {
                try {
                    val intent = Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://www.facebook.com/share/1K9nhi8CSa/")
                    )
                    startActivity(intent)
                } catch (_: Exception) {
                    showTip("تعذّر فتح رابط فيسبوك")
                }
            }
        }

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
            if (key == "CURSOR") {
                if (eventType == "TAP" || eventType == "DOWN") {
                    vibrate(22)
                    val on = telnet.sendInstantToggle(code)
                    setCursorState(on)
                }
                return
            }
            if (telnet.isCursorActive()) {
                when (key) {
                    "UP" -> { if (eventType == "DOWN" || eventType == "TAP") telnet.sendMouseMove(0, -28); return }
                    "DOWN" -> { if (eventType == "DOWN" || eventType == "TAP") telnet.sendMouseMove(0, 28); return }
                    "LEFT" -> { if (eventType == "DOWN" || eventType == "TAP") telnet.sendMouseMove(-28, 0); return }
                    "RIGHT" -> { if (eventType == "DOWN" || eventType == "TAP") telnet.sendMouseMove(28, 0); return }
                    "OK" -> { if (eventType == "DOWN" || eventType == "TAP") { vibrate(20); telnet.sendMouseClick() }; return }
                }
            }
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
                if (Build.VERSION.SDK_INT >= 26) {
                    v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    v.vibrate(ms)
                }
            } catch (_: Exception) {}
        }
    }
}
