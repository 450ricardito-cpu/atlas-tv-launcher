package com.rojas.atlastv

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.view.KeyEvent
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.math.max

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var mediaPlayer: MediaPlayer? = null
    private var screenReceiver: BroadcastReceiver? = null
    private var hasGreetedOnBoot = false
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    private val pickBgLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            Thread {
                try {
                    contentResolver.openInputStream(uri)?.use { stream ->
                        val raw = BitmapFactory.decodeStream(stream) ?: return@use
                        val maxDim = 1280f
                        val scale = max(raw.width / maxDim, raw.height / maxDim)
                        val scaled = if (scale > 1f) {
                            Bitmap.createScaledBitmap(
                                raw,
                                (raw.width / scale).toInt().coerceAtLeast(1),
                                (raw.height / scale).toInt().coerceAtLeast(1),
                                true
                            )
                        } else {
                            raw
                        }
                        val out = ByteArrayOutputStream()
                        scaled.compress(Bitmap.CompressFormat.JPEG, 82, out)
                        if (scaled !== raw) scaled.recycle()
                        raw.recycle()

                        val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                        val dataUrl = "data:image/jpeg;base64,$b64"
                        getSharedPreferences("atlas_tv", MODE_PRIVATE)
                            .edit()
                            .putString("bg_data_url", dataUrl)
                            .apply()
                        runOnUiThread {
                            webView.evaluateJavascript("window.applySavedBg && window.applySavedBg()", null)
                        }
                    }
                } catch (_: Exception) {
                }
            }.start()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this)
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        webView.isFocusable = true
        webView.isFocusableInTouchMode = true
        setContentView(webView)
        enableImmersiveMode()
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val res = tts?.setLanguage(Locale("es", "419"))
                ttsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
                if (!ttsReady) {
                    tts?.setLanguage(Locale("es", "ES"))
                    ttsReady = true
                }
            }
        }

        val ws: WebSettings = webView.settings
        ws.javaScriptEnabled = true
        ws.domStorageEnabled = true
        ws.allowFileAccess = true
        ws.mediaPlaybackRequiresUserGesture = false
        ws.cacheMode = WebSettings.LOAD_DEFAULT
        ws.useWideViewPort = true
        ws.loadWithOverviewMode = true

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (!hasGreetedOnBoot) {
                    hasGreetedOnBoot = true
                    Handler(Looper.getMainLooper()).postDelayed({
                        playRawAudio(R.raw.atlas_hola, "Hola, bienvenido")
                    }, 110)
                }
            }
        }
        webView.webChromeClient = WebChromeClient()
        webView.addJavascriptInterface(AtlasBridge(), "AtlasTV")
        webView.loadUrl("file:///android_asset/launcher.html")
        webView.requestFocus()

        screenReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == Intent.ACTION_SCREEN_ON) {
                    playRawAudio(R.raw.atlas_hola, "Hola, bienvenido")
                }
            }
        }
        try {
            val filter = IntentFilter(Intent.ACTION_SCREEN_ON)
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(screenReceiver, filter)
            }
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            screenReceiver?.let { unregisterReceiver(it) }
        } catch (_: Exception) {
        }
        releasePlayer()
        try { tts?.stop(); tts?.shutdown() } catch (_: Exception) {}
    }

    private fun releasePlayer()
        try { tts?.stop(); tts?.shutdown() } catch (_: Exception) {} {
        try { mediaPlayer?.stop() } catch (_: Exception) {}
        try { mediaPlayer?.release() } catch (_: Exception) {}
        mediaPlayer = null
    }

    @Suppress("DEPRECATION")
    private fun requestTvAudioFocus() {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .build()
                am.requestAudioFocus(req)
            } else {
                am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            }
        } catch (_: Exception) {
        }
    }

    @Suppress("DEPRECATION")
    private fun speakFallback(text: String?) {
        if (text != null && ttsReady) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "atlas_tts")
                } else {
                    tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null)
                }
            } catch (_: Exception) {
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun playRawAudio(resId: Int, visualText: String?) {
        runOnUiThread {
            try {
                releasePlayer()
                requestTvAudioFocus()
                val afd = resources.openRawResourceFd(resId)
                val mp = MediaPlayer()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    mp.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                } else {
                    mp.setAudioStreamType(AudioManager.STREAM_MUSIC)
                }
                mp.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                afd.close()
                mp.setVolume(1.0f, 1.0f)
                mp.setOnPreparedListener { player ->
                    try {
                        player.start()
                        if (visualText != null) {
                            val safeText = visualText.replace("'", "\\'")
                            webView.evaluateJavascript(
                                "window.showAtlasSpeech && window.showAtlasSpeech('$safeText')",
                                null
                            )
                        }
                    } catch (_: Exception) {
                        speakFallback(visualText)
                    }
                }
                mp.setOnCompletionListener { releasePlayer() }
                mp.setOnErrorListener { _, _, _ ->
                    releasePlayer()
                    speakFallback(visualText)
                    true
                }
                mediaPlayer = mp
                mp.prepareAsync()
            } catch (_: Exception) {
                speakFallback(visualText)
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enableImmersiveMode()
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val res = tts?.setLanguage(Locale("es", "419"))
                ttsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
                if (!ttsReady) {
                    tts?.setLanguage(Locale("es", "ES"))
                    ttsReady = true
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun enableImmersiveMode()
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val res = tts?.setLanguage(Locale("es", "419"))
                ttsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
                if (!ttsReady) {
                    tts?.setLanguage(Locale("es", "ES"))
                    ttsReady = true
                }
            }
        } {
        try {
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
            )
        } catch (_: Exception) {
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            webView.evaluateJavascript("window.handleTvBack ? window.handleTvBack() : false") { result ->
                if (result == "false" && webView.canGoBack()) {
                    webView.goBack()
                }
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun drawableToBase64(drawable: Drawable): String {
        val w = 72
        val h = 72
        val bmp = if (drawable is BitmapDrawable && drawable.bitmap != null) {
            Bitmap.createScaledBitmap(drawable.bitmap, w, h, true)
        } else {
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(b)
            drawable.setBounds(0, 0, w, h)
            drawable.draw(canvas)
            b
        }
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 85, out)
        return "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun launchSettingsSafe(vararg actions: String) {
        runOnUiThread {
            for (act in actions) {
                try {
                    startActivity(Intent(act).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    return@runOnUiThread
                } catch (_: Exception) {
                }
            }
            try {
                startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {
            }
        }
    }

    inner class AtlasBridge {
        @JavascriptInterface
        fun playVoice(kind: String) {
            if (kind == "inactivo") {
                playRawAudio(R.raw.atlas_inactivo, "¿Vas a seguir viendo la tele?")
            } else {
                playRawAudio(R.raw.atlas_hola, "Hola, bienvenido")
            }
        }

        @JavascriptInterface
        fun getInstalledApps(): String {
            val pm = packageManager
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PackageManager.MATCH_ALL else 0
            val arr = JSONArray()
            val seen = HashSet<String>()

            val tvIntent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
            }
            val tvApps = try { pm.queryIntentActivities(tvIntent, flags) } catch (_: Exception) { emptyList() }

            val intent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val apps = try { pm.queryIntentActivities(intent, flags) } catch (_: Exception) { emptyList() }

            val combined = (tvApps + apps).distinctBy { it.activityInfo.packageName }
                .filter { it.activityInfo.packageName != packageName }
                .sortedBy {
                    val label = it.loadLabel(pm).toString().lowercase()
                    when {
                        label.contains("youtube") -> "00_$label"
                        label.contains("netflix") -> "01_$label"
                        label.contains("prime") -> "02_$label"
                        label.contains("disney") -> "03_$label"
                        label.contains("tiktok") -> "04_$label"
                        label.contains("super") -> "05_$label"
                        label.contains("spotify") -> "06_$label"
                        label.contains("chrome") || label.contains("browser") || label.contains("google") -> "07_$label"
                        else -> "10_$label"
                    }
                }

            for (ri in combined) {
                val pkg = ri.activityInfo.packageName
                if (seen.contains(pkg)) continue
                seen.add(pkg)
                val obj = JSONObject()
                obj.put("name", ri.loadLabel(pm).toString())
                obj.put("pkg", pkg)
                try {
                    obj.put("icon", drawableToBase64(ri.loadIcon(pm)))
                } catch (_: Exception) {
                    obj.put("icon", "")
                }
                arr.put(obj)
            }
            return arr.toString()
        }

        @JavascriptInterface
        fun launchApp(pkg: String): Boolean {
            var launched = false
            runOnUiThread {
                try {
                    val launch = packageManager.getLeanbackLaunchIntentForPackage(pkg)
                        ?: packageManager.getLaunchIntentForPackage(pkg)
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                        startActivity(launch)
                        launched = true
                        return@runOnUiThread
                    }
                    val mainIntent = Intent(Intent.ACTION_MAIN, null).setPackage(pkg)
                    val resolveList = packageManager.queryIntentActivities(mainIntent, 0)
                    if (resolveList.isNotEmpty()) {
                        val ai = resolveList[0].activityInfo
                        val fallback = Intent(Intent.ACTION_MAIN).apply {
                            component = ComponentName(ai.packageName, ai.name)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivity(fallback)
                        launched = true
                    }
                } catch (_: Exception) {
                }
            }
            return launched
        }

        @JavascriptInterface
        fun openSettings() {
            launchSettingsSafe(Settings.ACTION_SETTINGS)
        }

        @JavascriptInterface
        fun openWifiSettings() {
            launchSettingsSafe(Settings.ACTION_WIFI_SETTINGS, Settings.ACTION_WIRELESS_SETTINGS)
        }

        @JavascriptInterface
        fun openDateSettings() {
            launchSettingsSafe(Settings.ACTION_DATE_SETTINGS)
        }

        @JavascriptInterface
        fun openInputsOrDisplay() {
            launchSettingsSafe("android.settings.INPUT_SETTINGS", Settings.ACTION_DISPLAY_SETTINGS)
        }

        @JavascriptInterface
        fun pickBackgroundImage() {
            runOnUiThread {
                try {
                    pickBgLauncher.launch("image/*")
                } catch (_: Exception) {
                }
            }
        }

        @JavascriptInterface
        fun getSavedBg(): String {
            return getSharedPreferences("atlas_tv", MODE_PRIVATE).getString("bg_data_url", "") ?: ""
        }

        @JavascriptInterface
        fun clearSavedBg() {
            getSharedPreferences("atlas_tv", MODE_PRIVATE).edit().remove("bg_data_url").apply()
            runOnUiThread {
                webView.evaluateJavascript("window.applySavedBg && window.applySavedBg()", null)
            }
        }
    }
}
