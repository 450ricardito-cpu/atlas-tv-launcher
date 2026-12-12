package com.rojas.atlastv

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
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

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView

    private val pickBgLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            try {
                contentResolver.openInputStream(uri)?.use { stream ->
                    val bytes = stream.readBytes()
                    val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                    val mime = contentResolver.getType(uri) ?: "image/jpeg"
                    val dataUrl = "data:$mime;base64,$b64"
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
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this)
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        setContentView(webView)

        val ws: WebSettings = webView.settings
        ws.javaScriptEnabled = true
        ws.domStorageEnabled = true
        ws.allowFileAccess = true
        ws.mediaPlaybackRequiresUserGesture = false
        ws.cacheMode = WebSettings.LOAD_DEFAULT

        webView.webViewClient = WebViewClient()
        webView.webChromeClient = WebChromeClient()
        webView.addJavascriptInterface(AtlasBridge(), "AtlasTV")
        webView.loadUrl("file:///android_asset/launcher.html")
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
        val w = 96
        val h = 96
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
        bmp.compress(Bitmap.CompressFormat.PNG, 90, out)
        return "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun launchSettingsSafe(action: String) {
        runOnUiThread {
            try {
                startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {
                try {
                    startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Exception) {
                }
            }
        }
    }

    inner class AtlasBridge {
        @JavascriptInterface
        fun getInstalledApps(): String {
            val pm = packageManager
            val arr = JSONArray()
            val seen = HashSet<String>()

            val intent = Intent(Intent.ACTION_MAIN, null)
            intent.addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)

            val tvIntent = Intent(Intent.ACTION_MAIN, null)
            tvIntent.addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
            val tvApps = pm.queryIntentActivities(tvIntent, PackageManager.MATCH_ALL)

            for (ri in (tvApps + apps)) {
                val pkg = ri.activityInfo.packageName
                if (pkg == packageName || seen.contains(pkg)) continue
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
        fun launchApp(pkg: String) {
            runOnUiThread {
                try {
                    val launch = packageManager.getLeanbackLaunchIntentForPackage(pkg)
                        ?: packageManager.getLaunchIntentForPackage(pkg)
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(launch)
                    }
                } catch (_: Exception) {
                }
            }
        }

        @JavascriptInterface
        fun openSettings() {
            launchSettingsSafe(Settings.ACTION_SETTINGS)
        }

        @JavascriptInterface
        fun openWifiSettings() {
            launchSettingsSafe(Settings.ACTION_WIFI_SETTINGS)
        }

        @JavascriptInterface
        fun openDateSettings() {
            launchSettingsSafe(Settings.ACTION_DATE_SETTINGS)
        }

        @JavascriptInterface
        fun openInputsOrDisplay() {
            launchSettingsSafe(Settings.ACTION_DISPLAY_SETTINGS)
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
