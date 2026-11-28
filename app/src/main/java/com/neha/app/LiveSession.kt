package com.neha.app

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Real-time voice call with Gemini Live API (speech in, speech out, can be interrupted, can use phone tools).
 */
class LiveSession(
    private val act: MainActivity,
    private val actions: Actions,
    private val key: String,
    private val system: String,
    private val interruptible: Boolean
) {

    companion object {
        private val MODELS = listOf(
            "gemini-3.1-flash-live-preview",
            "gemini-2.5-flash-native-audio-preview-12-2025"
        )
        private const val URL =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    }

    // (model, nestedConfigLayout)
    private val attempts = MODELS.flatMap { m -> listOf(m to false, m to true) }

    private val client = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    @Volatile private var ws: WebSocket? = null
    @Volatile private var running = false
    @Volatile private var ready = false
    @Volatile private var playing = false
    @Volatile private var attempt = 0

    private var rec: AudioRecord? = null
    private var track: AudioTrack? = null
    private val q = LinkedBlockingQueue<ByteArray>()
    private val inBuf = StringBuilder()
    private val outBuf = StringBuilder()
    private var savedMode = AudioManager.MODE_NORMAL

    private fun state(st: String, extra: String = "") {
        act.js("window.onLive&&window.onLive(" + JSONObject.quote(st) + "," + JSONObject.quote(extra) + ")")
    }

    fun start() {
        running = true
        ready = false
        attempt = 0
        val am = act.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        savedMode = am.mode
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        @Suppress("DEPRECATION")
        am.isSpeakerphoneOn = true
        state("connecting")
        connect()
    }

    private fun connect() {
        val id = attempt
        ws = client.newWebSocket(
            Request.Builder().url("$URL?key=$key").build(),
            L(id)
        )
    }

    private fun sendSetup(id: Int) {
        val (model, nested) = attempts[id]
        val setup = JSONObject().put("model", "models/$model")
        setup.put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
        val modalities = JSONArray().put("AUDIO")
        if (nested) setup.put("generationConfig", JSONObject().put("responseModalities", modalities))
        else setup.put("responseModalities", modalities)
        setup.put("tools", JSONArray().put(JSONObject().put("functionDeclarations", actions.declarations())))
        setup.put("inputAudioTranscription", JSONObject())
        setup.put("outputAudioTranscription", JSONObject())
        ws?.send(JSONObject().put("setup", setup).toString())
    }

    private inner class L(val id: Int) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (id != attempt || !running) return
            sendSetup(id)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (id != attempt || !running) return
            handle(text)
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (id != attempt || !running) return
            handle(bytes.utf8())
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (id != attempt || !running) return
            val code = response?.code ?: 0
            if (code == 401 || code == 403) {
                fail("Gemini key এই সেবায় কাজ করছে না (কোড $code)। key বা এলাকা দেখুন।")
                return
            }
            retryOrFail("${t.message ?: "সংযোগ হয়নি"} (কোড $code)")
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (id != attempt || !running) return
            if (!ready) retryOrFail("$code $reason")
            else {
                stopInternal()
                state("closed", "কথোপকথন শেষ হয়েছে। আবার 📞 চাপুন।")
            }
        }
    }

    private fun retryOrFail(why: String) {
        if (!ready && attempt + 1 < attempts.size) {
            attempt++
            try {
                ws?.cancel()
            } catch (_: Exception) {
            }
            connect()
        } else {
            fail("লাইভ সংযোগ হয়নি: ${why.take(200)}")
        }
    }

    private fun fail(msg: String) {
        stopInternal()
        state("error", msg)
    }

    private fun handle(s: String) {
        val j = try {
            JSONObject(s)
        } catch (_: Exception) {
            return
        }
        if (j.has("setupComplete")) {
            ready = true
            if (!startAudio()) return
            state("listening")
            return
        }
        j.optJSONObject("serverContent")?.let { sc ->
            sc.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
                for (i in 0 until parts.length()) {
                    val d = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                    if (d.optString("mimeType").startsWith("audio")) {
                        val bytes = Base64.decode(d.optString("data"), Base64.DEFAULT)
                        if (!playing) {
                            playing = true
                            state("speaking")
                        }
                        q.add(bytes)
                    }
                }
            }
            sc.optJSONObject("inputTranscription")?.optString("text")?.let { inBuf.append(it) }
            sc.optJSONObject("outputTranscription")?.optString("text")?.let { outBuf.append(it) }
            if (sc.optBoolean("interrupted")) {
                q.clear()
                try {
                    track?.pause()
                    track?.flush()
                    track?.play()
                } catch (_: Exception) {
                }
                flushTurn()
            }
            if (sc.optBoolean("turnComplete")) flushTurn()
        }
        j.optJSONObject("toolCall")?.let { handleTools(it) }
    }

    private fun flushTurn() {
        val u = inBuf.toString().trim()
        val m = outBuf.toString().trim()
        inBuf.setLength(0)
        outBuf.setLength(0)
        if (u.isNotEmpty() || m.isNotEmpty()) {
            act.js("window.onLiveTurn&&window.onLiveTurn(" + JSONObject.quote(u) + "," + JSONObject.quote(m) + ")")
        }
    }

    private fun handleTools(tc: JSONObject) {
        val calls = tc.optJSONArray("functionCalls") ?: return
        state("thinking")
        Thread {
            val resp = JSONArray()
            for (i in 0 until calls.length()) {
                val c = calls.getJSONObject(i)
                val name = c.optString("name")
                val result = actions.run(name, c.optJSONObject("args") ?: JSONObject())
                resp.put(
                    JSONObject().put("id", c.optString("id")).put("name", name)
                        .put("response", JSONObject().put("result", result))
                )
            }
            ws?.send(
                JSONObject().put("toolResponse", JSONObject().put("functionResponses", resp)).toString()
            )
        }.start()
    }

    @SuppressLint("MissingPermission")
    private fun startAudio(): Boolean {
        return try {
            val minIn = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val r = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION, 16000,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minIn, 3200) * 2
            )
            if (r.state != AudioRecord.STATE_INITIALIZED) {
                fail("মাইক চালু করা যায়নি। অন্য অ্যাপ মাইক ব্যবহার করছে কিনা দেখুন।")
                return false
            }
            rec = r
            try {
                if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(r.audioSessionId)?.enabled = true
                if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(r.audioSessionId)?.enabled = true
            } catch (_: Exception) {
            }
            val minOut = AudioTrack.getMinBufferSize(24000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val t = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
                )
                .setAudioFormat(
                    AudioFormat.Builder().setSampleRate(24000)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
                )
                .setBufferSizeInBytes(maxOf(minOut, 48000))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            track = t
            t.play()
            r.startRecording()
            Thread { micLoop(r) }.start()
            Thread { playLoop(t) }.start()
            true
        } catch (e: Exception) {
            fail("অডিও চালু হয়নি: ${e.message}")
            false
        }
    }

    private fun micLoop(r: AudioRecord) {
        val buf = ShortArray(1600) // 100 ms
        while (running) {
            val n = r.read(buf, 0, buf.size)
            if (n <= 0) continue
            val bytes = ByteArray(n * 2)
            if (interruptible || !playing) {
                for (i in 0 until n) {
                    bytes[2 * i] = (buf[i].toInt() and 0xff).toByte()
                    bytes[2 * i + 1] = (buf[i].toInt() shr 8).toByte()
                }
            } // else: keep silence while NEHA speaks (no earphones, avoids echo loop)
            val msg = JSONObject().put(
                "realtimeInput",
                JSONObject().put(
                    "audio",
                    JSONObject().put("data", Base64.encodeToString(bytes, Base64.NO_WRAP))
                        .put("mimeType", "audio/pcm;rate=16000")
                )
            )
            ws?.send(msg.toString())
        }
    }

    private fun playLoop(t: AudioTrack) {
        while (running) {
            val b = try {
                q.poll(400, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                null
            }
            if (b == null) {
                if (playing) {
                    playing = false
                    if (ready && running) state("listening")
                }
                continue
            }
            try {
                t.write(b, 0, b.size)
            } catch (_: Exception) {
            }
        }
    }

    private fun stopInternal() {
        if (!running) return
        running = false
        try {
            ws?.close(1000, "bye")
        } catch (_: Exception) {
        }
        try {
            rec?.stop()
            rec?.release()
        } catch (_: Exception) {
        }
        try {
            track?.stop()
            track?.release()
        } catch (_: Exception) {
        }
        rec = null
        track = null
        q.clear()
        playing = false
        try {
            val am = act.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = false
            am.mode = savedMode
        } catch (_: Exception) {
        }
        flushTurn()
    }

    fun stop() {
        stopInternal()
    }
}
