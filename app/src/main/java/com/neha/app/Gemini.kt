package com.neha.app

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Gemini {

    private val DEFAULTS = listOf("gemini-3.8-flash", "gemini-3.7-flash", "gemini-3.6-flash", "gemini-3.5-flash")

    @Volatile
    private var lastGood: String? = null

    private class Resp(val code: Int, val text: String, val model: String)

    private fun call(model: String, key: String, body: JSONObject): Pair<Int, String> {
        val c = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            .openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 20000
        c.readTimeout = 120000
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("x-goog-api-key", key)
        c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = c.responseCode
        val s = if (code in 200..299) c.inputStream else c.errorStream
        val t = s?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
        return code to t
    }

    private fun post(cands: List<String>, key: String, body: JSONObject): Resp {
        var last = Resp(0, "", cands.first())
        for (m in cands) {
            val (code, text) = call(m, key, body)
            last = Resp(code, text, m)
            if (code in 200..299) {
                lastGood = m
                return last
            }
            val low = text.lowercase()
            val modelProblem = code == 404 || (code == 400 && low.contains("model") && !low.contains("api key"))
            if (!modelProblem) return last
        }
        return last
    }

    private fun errMsg(r: Resp): String {
        val detail = try {
            JSONObject(r.text).getJSONObject("error").optString("message").take(160)
        } catch (_: Exception) {
            r.text.take(160)
        }
        val head = when {
            r.code == 429 -> "কোটা শেষ বা খুব দ্রুত পাঠানো হয়েছে। একটু পরে চেষ্টা করুন।"
            r.code == 404 -> "মডেল পাওয়া যায়নি (${r.model})। ⚙ থেকে Model ঘর ফাঁকা রাখুন।"
            r.code == 403 -> "এই key-তে অনুমতি নেই, বা আপনার এলাকায় সেবাটি বন্ধ।"
            r.code == 400 && detail.contains("API key", ignoreCase = true) -> "Gemini key ঠিক নেই। ⚙ থেকে আবার দিন।"
            r.code >= 500 -> "Google-এর সার্ভারে সমস্যা। একটু পরে চেষ্টা করুন।"
            else -> "সমস্যা হয়েছে (কোড ${r.code})।"
        }
        return if (detail.isBlank()) head else "$head\n$detail"
    }

    fun fullSystem(mem: Memory, sys: String, withMemory: Boolean): String {
        val facts = mem.all()
        val now = SimpleDateFormat("EEEE, d MMMM yyyy, HH:mm", Locale.ENGLISH).format(Date())
        var full = "$sys\n\nCurrent date and time: $now"
        if (withMemory && facts.isNotEmpty()) {
            full += "\n\nThings the user asked you to remember:\n" + facts.joinToString("\n") { "- $it" }
        }
        return full
    }

    private fun fail(msg: String): String = JSONObject().put("ok", false).put("error", msg).toString()

    fun chat(act: Actions, mem: Memory, key: String, model: String, sys: String, hist: JSONArray, tools: Boolean): String {
        try {
            val contents = JSONArray()
            for (i in 0 until hist.length()) {
                val h = hist.getJSONObject(i)
                val role = if (h.optString("role") == "user") "user" else "model"
                contents.put(
                    JSONObject().put("role", role)
                        .put("parts", JSONArray().put(JSONObject().put("text", h.optString("content"))))
                )
            }
            val full = fullSystem(mem, sys, tools)
            val cands = (listOfNotNull(model.trim().ifBlank { null }, lastGood) + DEFAULTS).distinct()
            var useModels = cands
            val used = JSONArray()

            for (round in 0 until 6) {
                val body = JSONObject()
                    .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", full))))
                    .put("contents", contents)
                if (tools) body.put("tools", JSONArray().put(JSONObject().put("functionDeclarations", act.declarations())))

                val r = post(useModels, key, body)
                if (r.code !in 200..299) return fail(errMsg(r))
                useModels = listOf(r.model)

                val root = JSONObject(r.text)
                val cand = root.optJSONArray("candidates")?.optJSONObject(0)
                val content = cand?.optJSONObject("content")
                val parts = content?.optJSONArray("parts")
                if (parts == null || parts.length() == 0) {
                    val reason = root.optJSONObject("promptFeedback")?.optString("blockReason")
                        ?: cand?.optString("finishReason") ?: ""
                    return fail("উত্তর আসেনি ($reason)। অন্যভাবে বলে দেখুন।")
                }

                val calls = ArrayList<JSONObject>()
                val text = StringBuilder()
                for (i in 0 until parts.length()) {
                    val p = parts.getJSONObject(i)
                    if (p.has("functionCall")) calls.add(p.getJSONObject("functionCall"))
                    else if (!p.optBoolean("thought", false) && p.has("text")) text.append(p.getString("text"))
                }

                if (calls.isEmpty()) {
                    return JSONObject().put("ok", true).put("text", text.toString().trim()).put("actions", used).toString()
                }

                // keep the model turn exactly as returned (needed for thought signatures)
                if (!content!!.has("role")) content.put("role", "model")
                contents.put(content)
                val respParts = JSONArray()
                for (c in calls) {
                    val n = c.optString("name")
                    val result = act.run(n, c.optJSONObject("args") ?: JSONObject())
                    used.put(n)
                    respParts.put(
                        JSONObject().put(
                            "functionResponse",
                            JSONObject().put("name", n).put("response", JSONObject().put("result", result))
                        )
                    )
                }
                contents.put(JSONObject().put("role", "user").put("parts", respParts))
            }
            return JSONObject().put("ok", true).put("text", "কাজটা শেষ করতে পারিনি, আবার বলুন।").put("actions", used).toString()
        } catch (e: java.io.IOException) {
            return fail("ইন্টারনেট সংযোগে সমস্যা। নেট চালু আছে কিনা দেখুন।")
        } catch (e: Exception) {
            return fail("অপ্রত্যাশিত সমস্যা: ${e.javaClass.simpleName}: ${e.message}")
        }
    }
}
