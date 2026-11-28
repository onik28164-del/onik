package com.neha.app

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.WebChromeClient
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var web: WebView
    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var player: MediaPlayer? = null
    private var speakGen = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        setContentView(web)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webChromeClient = WebChromeClient()
        web.addJavascriptInterface(Bridge(), "Android")
        web.loadUrl("file:///android_asset/index.html")
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        }
        tts = TextToSpeech(this) { ttsReady = it == TextToSpeech.SUCCESS }
    }

    override fun onDestroy() {
        recognizer?.destroy(); tts?.shutdown(); player?.release()
        super.onDestroy()
    }

    private fun js(code: String) { main.post { web.evaluateJavascript(code, null) } }

    inner class Bridge {
        @JavascriptInterface
        fun chat(key: String, model: String, system: String, msgsJson: String) {
            Thread {
                val r = try {
                    JSONObject().put("ok", true).put("text", callGemini(key, model, system, msgsJson))
                } catch (e: Exception) {
                    JSONObject().put("ok", false).put("error", e.message ?: "Error")
                }
                js("window.onChat($r)")
            }.start()
        }

        @JavascriptInterface
        fun listen(lang: String) { main.post { startListening(lang) } }

        @JavascriptInterface
        fun stopListen() { main.post { recognizer?.cancel() } }

        @JavascriptInterface
        fun speak(text: String, lang: String) { main.post { speakText(text, lang) } }

        @JavascriptInterface
        fun stopSpeak() { main.post { stopSpeaking() } }

        @JavascriptInterface
        fun copy(text: String) {
            main.post {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("neha", text))
            }
        }

        @JavascriptInterface
        fun saveFile(name: String, content: String): String {
            return try {
                var safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
                if (safe.isEmpty()) safe = "file.txt"
                if (Build.VERSION.SDK_INT >= 29) {
                    val ext = safe.substringAfterLast('.', "")
                    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "text/plain"
                    val v = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, safe)
                        put(MediaStore.MediaColumns.MIME_TYPE, mime)
                        put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/NEHA")
                    }
                    val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)
                        ?: throw Exception("insert failed")
                    contentResolver.openOutputStream(uri)!!.use { it.write(content.toByteArray()) }
                    "Download/NEHA/$safe"
                } else {
                    val dir = File(getExternalFilesDir(null), "NEHA")
                    dir.mkdirs()
                    File(dir, safe).writeText(content)
                    dir.absolutePath + "/" + safe
                }
            } catch (e: Exception) {
                "ERROR: " + (e.message ?: "")
            }
        }
    }

    private fun callGemini(key: String, model: String, system: String, msgsJson: String): String {
        val arr = JSONArray(msgsJson)
        val contents = JSONArray()
        for (i in 0 until arr.length()) {
            val m = arr.getJSONObject(i)
            val role = if (m.getString("role") == "assistant") "model" else "user"
            contents.put(JSONObject().put("role", role).put("parts",
                JSONArray().put(JSONObject().put("text", m.getString("content")))))
        }
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("contents", contents)
        val c = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            .openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.connectTimeout = 20000; c.readTimeout = 120000; c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("x-goog-api-key", key)
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream).bufferedReader().use { it.readText() }
        if (code !in 200..299) throw Exception("API $code: " + text.take(300))
        val parts = JSONObject(text).getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts")
        val sb = StringBuilder()
        for (i in 0 until parts.length()) sb.append(parts.getJSONObject(i).optString("text"))
        return sb.toString().trim()
    }

    private fun startListening(lang: String) {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { js("window.onListenError(-1)"); return }
        recognizer?.destroy()
        val r = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onResults(b: Bundle?) {
                val t = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: ""
                js("window.onHeard(${JSONObject.quote(t)})")
            }
            override fun onError(e: Int) { js("window.onListenError($e)") }
            override fun onReadyForSpeech(p: Bundle?) { js("window.onListening()") }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(b: Bundle?) {}
            override fun onEvent(t: Int, b: Bundle?) {}
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
        r.startListening(i)
    }

    private fun stopSpeaking() {
        speakGen++
        player?.let { try { it.stop() } catch (_: Exception) {}; it.release() }
        player = null
        tts?.stop()
    }

    private fun splitText(s: String): List<String> {
        val out = mutableListOf<String>()
        var cur = ""
        for (m in Regex("[^।.!?]+[।.!?]*").findAll(s)) {
            if ((cur + m.value).length > 170 && cur.isNotEmpty()) { out.add(cur.trim()); cur = m.value } else cur += m.value
        }
        if (cur.isNotBlank()) out.add(cur.trim())
        return if (out.isEmpty()) listOf(s) else out
    }

    private fun speakText(text: String, lang: String) {
        stopSpeaking()
        val gen = speakGen
        val clean = text.replace(Regex("[*_#`>~]"), "").replace(Regex("\\s+"), " ").trim()
        Thread {
            try {
                val tl = lang.take(2)
                val files = splitText(clean).mapIndexed { i, chunk ->
                    val c = URL("https://translate.google.com/translate_tts?ie=UTF-8&client=tw-ob&tl=$tl&q=" +
                        URLEncoder.encode(chunk, "UTF-8")).openConnection() as HttpURLConnection
                    c.setRequestProperty("User-Agent", "Mozilla/5.0")
                    c.connectTimeout = 15000; c.readTimeout = 20000
                    if (c.responseCode != 200) throw Exception("tts ${c.responseCode}")
                    val f = File(cacheDir, "tts_${gen}_$i.mp3")
                    f.writeBytes(c.inputStream.readBytes()); f.absolutePath
                }
                main.post { playFiles(files, 0, gen) }
            } catch (_: Exception) {
                main.post { nativeSpeak(clean, lang, gen) }
            }
        }.start()
    }

    private fun playFiles(files: List<String>, idx: Int, gen: Int) {
        if (gen != speakGen) return
        if (idx >= files.size) { js("window.onSpoken()"); return }
        try {
            val p = MediaPlayer()
            player = p
            p.setDataSource(files[idx])
            p.setOnCompletionListener { it.release(); playFiles(files, idx + 1, gen) }
            p.setOnErrorListener { mp, _, _ -> mp.release(); playFiles(files, idx + 1, gen); true }
            p.prepare(); p.start()
        } catch (_: Exception) { playFiles(files, idx + 1, gen) }
    }

    private fun nativeSpeak(text: String, lang: String, gen: Int) {
        val t = tts
        if (t == null || !ttsReady || gen != speakGen) { js("window.onSpoken()"); return }
        t.language = Locale.forLanguageTag(lang)
        t.setPitch(1.15f)
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { js("window.onSpoken()") }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { js("window.onSpoken()") }
        })
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "neha")
    }
}
