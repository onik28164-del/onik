package com.neha.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.Locale

class MainActivity : Activity() {

    lateinit var web: WebView
    lateinit var prefs: SharedPreferences
    val mem by lazy { Memory(this) }
    private val actions by lazy { Actions(this) }

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var rate = 1.0f
    private var sr: SpeechRecognizer? = null
    private var live: LiveSession? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        prefs = getSharedPreferences("neha", MODE_PRIVATE)
        window.statusBarColor = 0xFF261A30.toInt()
        window.navigationBarColor = 0xFF261A30.toInt()

        web = WebView(this)
        web.setBackgroundColor(0xFF1A1220.toInt())
        val s = web.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.allowFileAccess = false
        s.allowContentAccess = false
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView?, r: WebResourceRequest?): Boolean {
                val u = r?.url ?: return true
                if (u.scheme == "http" || u.scheme == "https") {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, u))
                    } catch (_: Exception) {
                    }
                }
                return true
            }
        }
        web.addJavascriptInterface(Bridge(), "Android")
        setContentView(web)
        web.loadUrl("file:///android_asset/index.html")

        tts = TextToSpeech(this) { st ->
            ttsReady = st == TextToSpeech.SUCCESS
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) {
                    if (id == "last") js("window.onSpoken&&window.onSpoken()")
                }

                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) {
                    if (id == "last") js("window.onSpoken&&window.onSpoken()")
                }
            })
        }

        val need = ArrayList<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.RECORD_AUDIO)
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.READ_CONTACTS)
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
    }

    override fun onDestroy() {
        live?.stop()
        tts?.stop()
        tts?.shutdown()
        sr?.destroy()
        super.onDestroy()
    }

    fun js(code: String) {
        runOnUiThread { web.evaluateJavascript(code, null) }
    }

    private fun nativeSpeak(text: String, lang: String) {
        val t = tts
        if (t == null || !ttsReady) {
            js("window.onSpoken&&window.onSpoken()")
            return
        }
        val r = t.setLanguage(Locale.forLanguageTag(lang))
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
            js("window.toast&&toast('এই ভাষার ভয়েস ফোনে নেই। Settings > Text-to-speech থেকে ইনস্টল করুন।')")
        }
        t.setSpeechRate(rate)
        val clean = text.replace(Regex("[*_#`>]"), " ").replace(Regex("\\s+"), " ").trim()
        if (clean.isEmpty()) {
            js("window.onSpoken&&window.onSpoken()")
            return
        }
        val chunks = clean.chunked(1500)
        chunks.forEachIndexed { i, c ->
            t.speak(c, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, if (i == chunks.lastIndex) "last" else "p$i")
        }
    }

    private fun nativeListen(lang: String) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            js("window.onListenError(9)")
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            js("window.onListenError(-1)")
            return
        }
        sr?.destroy()
        val rec = SpeechRecognizer.createSpeechRecognizer(this)
        sr = rec
        rec.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) {
                js("window.onListening&&window.onListening()")
            }

            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(code: Int) {
                js("window.onListenError($code)")
            }

            override fun onResults(r: Bundle?) {
                val l = r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val t = l?.firstOrNull() ?: ""
                js("window.onHeard(" + JSONObject.quote(t) + ")")
            }

            override fun onPartialResults(p: Bundle?) {}
            override fun onEvent(t: Int, p: Bundle?) {}
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        rec.startListening(i)
    }

    inner class Bridge {

        @JavascriptInterface
        fun listen(lang: String) {
            runOnUiThread { nativeListen(lang) }
        }

        @JavascriptInterface
        fun liveStart(key: String, sys: String, interruptible: Boolean) {
            runOnUiThread {
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
                    js("window.onLive&&window.onLive('error','মাইকের অনুমতি দিন, তারপর আবার 📞 চাপুন।')")
                    return@runOnUiThread
                }
                tts?.stop()
                sr?.cancel()
                live?.stop()
                val full = Gemini.fullSystem(mem, sys, true)
                live = LiveSession(this@MainActivity, actions, key, full, interruptible)
                live?.start()
            }
        }

        @JavascriptInterface
        fun liveStop() {
            runOnUiThread {
                live?.stop()
                live = null
            }
        }

        @JavascriptInterface
        fun stopListen() {
            runOnUiThread { sr?.cancel() }
        }

        @JavascriptInterface
        fun speak(text: String, lang: String) {
            runOnUiThread { nativeSpeak(text, lang) }
        }

        @JavascriptInterface
        fun stopSpeak() {
            runOnUiThread { tts?.stop() }
        }

        @JavascriptInterface
        fun setRate(r: String) {
            rate = r.toFloatOrNull()?.coerceIn(0.5f, 2.0f) ?: 1.0f
        }

        @JavascriptInterface
        fun chat(key: String, model: String, sys: String, hist: String, tools: Boolean) {
            Thread {
                val r = try {
                    Gemini.chat(actions, mem, key, model, sys, JSONArray(hist), tools)
                } catch (e: Exception) {
                    JSONObject().put("ok", false).put("error", "সমস্যা: ${e.message}").toString()
                }
                js("window.onChat($r)")
            }.start()
        }

        @JavascriptInterface
        fun saveFile(name: String, content: String): String {
            return try {
                val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
                val mime = if (safe.endsWith(".html") || safe.endsWith(".htm")) "text/html" else "text/plain"
                val cv = ContentValues()
                cv.put(MediaStore.Downloads.DISPLAY_NAME, safe)
                cv.put(MediaStore.Downloads.MIME_TYPE, mime)
                cv.put(MediaStore.Downloads.RELATIVE_PATH, "Download/NEHA")
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                    ?: return "ERROR: ফাইল বানানো যায়নি"
                contentResolver.openOutputStream(uri)?.use { it.write(content.toByteArray(Charsets.UTF_8)) }
                "Download/NEHA/$safe"
            } catch (e: Exception) {
                "ERROR: ${e.message}"
            }
        }

        @JavascriptInterface
        fun copy(text: String) {
            runOnUiThread {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("NEHA", text))
            }
        }

        @JavascriptInterface
        fun openPreview(html: String) {
            runOnUiThread {
                PreviewActivity.html = html
                startActivity(Intent(this@MainActivity, PreviewActivity::class.java))
            }
        }

        @JavascriptInterface
        fun status(): String =
            JSONObject()
                .put("a11y", NehaAccessibility.inst != null)
                .put("notif", NehaNotifications.connected)
                .toString()

        @JavascriptInterface
        fun openSettingsPage(page: String) {
            runOnUiThread {
                try {
                    actions.settingsIntent(page)?.let { startActivity(it) }
                } catch (_: Exception) {
                }
            }
        }

        @JavascriptInterface
        fun getMemory(): String = mem.all().joinToString("\n")

        @JavascriptInterface
        fun clearMemory() {
            mem.clear()
        }

        @JavascriptInterface
        fun checkUpdate() {
            Thread {
                try {
                    val j = JSONObject(
                        Markets.http(
                            "https://api.github.com/repos/onik28164-del/onik/releases/tags/latest",
                            mapOf("Accept" to "application/vnd.github+json")
                        )
                    )
                    val assets = j.getJSONArray("assets")
                    for (i in 0 until assets.length()) {
                        val a = assets.getJSONObject(i)
                        if (a.getString("name") == "neha.apk") {
                            val t = Instant.parse(a.getString("updated_at")).toEpochMilli()
                            if (t > BuildConfig.BUILD_TIME + 15 * 60 * 1000L) {
                                js("window.onUpdate&&window.onUpdate(" + JSONObject.quote(a.getString("browser_download_url")) + ")")
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }.start()
        }

        @JavascriptInterface
        fun openUrl(u: String) {
            if (!(u.startsWith("https://") || u.startsWith("http://"))) return
            runOnUiThread {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)))
                } catch (_: Exception) {
                }
            }
        }
    }
}
