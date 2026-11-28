package com.neha.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Looper
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

class Actions(private val a: MainActivity) {

    private fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val latch = CountDownLatch(1)
        var res: T? = null
        var err: Throwable? = null
        a.runOnUiThread {
            try {
                res = block()
            } catch (t: Throwable) {
                err = t
            } finally {
                latch.countDown()
            }
        }
        latch.await(10, TimeUnit.SECONDS)
        err?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return res as T
    }

    private fun start(i: Intent) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        onMain { a.startActivity(i) }
    }

    fun run(name: String, args: JSONObject): String = try {
        dispatch(name, args)
    } catch (e: Throwable) {
        "ERROR: ${e.javaClass.simpleName}: ${e.message}"
    }

    private fun dispatch(name: String, g: JSONObject): String {
        return when (name) {
            "open_app" -> openApp(g.optString("name"))
            "call_phone" -> {
                val r = resolve(g.optString("target")) ?: return "ERROR: contact not found or contacts permission missing"
                start(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(r.first))))
                "opened dialer for ${r.second} (${r.first}); the user must press the call button"
            }
            "send_sms" -> {
                val r = resolve(g.optString("target")) ?: return "ERROR: contact not found or contacts permission missing"
                val i = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(r.first)))
                i.putExtra("sms_body", g.optString("message"))
                start(i)
                "opened SMS draft to ${r.second}; the user must press send"
            }
            "open_url" -> {
                val u = g.optString("url")
                if (!(u.startsWith("https://") || u.startsWith("http://"))) return "ERROR: only http(s) links allowed"
                start(Intent(Intent.ACTION_VIEW, Uri.parse(u)))
                "opened link"
            }
            "youtube_search" -> {
                start(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(g.optString("query")))))
                "opened YouTube search"
            }
            "navigate" -> {
                start(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(g.optString("place")))))
                "opened maps"
            }
            "flashlight" -> flashlight(g.optBoolean("on", true))
            "set_volume" -> setVolume(g.optString("stream", "music"), g.optInt("percent", 50))
            "set_brightness" -> setBrightness(g.optInt("percent", 50))
            "set_alarm" -> {
                val i = Intent(AlarmClock.ACTION_SET_ALARM)
                    .putExtra(AlarmClock.EXTRA_HOUR, g.optInt("hour"))
                    .putExtra(AlarmClock.EXTRA_MINUTES, g.optInt("minute"))
                    .putExtra(AlarmClock.EXTRA_MESSAGE, g.optString("label", "NEHA"))
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                start(i)
                "alarm set for %02d:%02d".format(g.optInt("hour"), g.optInt("minute"))
            }
            "set_timer" -> {
                val i = Intent(AlarmClock.ACTION_SET_TIMER)
                    .putExtra(AlarmClock.EXTRA_LENGTH, g.optInt("seconds", 60))
                    .putExtra(AlarmClock.EXTRA_MESSAGE, g.optString("label", "NEHA"))
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                start(i)
                "timer set for ${g.optInt("seconds", 60)} seconds"
            }
            "open_settings" -> {
                val i = settingsIntent(g.optString("page", "main")) ?: return "ERROR: unknown settings page"
                start(i)
                "opened settings page ${g.optString("page")}"
            }
            "device_status" -> deviceStatus()
            "remember" -> {
                a.mem.add(g.optString("fact"))
                "remembered"
            }
            "forget" -> "forgot ${a.mem.forget(g.optString("keyword"))} item(s)"
            "stock_quote" -> Markets.yahoo(g.optString("symbol"))
            "dse_quote" -> Markets.dse(g.optString("code"))
            "news_search" -> Markets.news(g.optString("query"), g.optString("lang", "bn"))
            "weather" -> Markets.weather(g.optString("city"))
            "read_notifications" ->
                if (NehaNotifications.connected) NehaNotifications.read()
                else "ERROR: notification access is off. Ask the user to enable it (open_settings page notifications)."
            "screen_read" -> acc { it.readScreen() }
            "screen_click" -> acc { it.clickText(g.optString("text")) }
            "screen_type" -> acc { it.typeText(g.optString("text")) }
            "screen_scroll" -> acc { it.scroll(g.optString("direction", "down") != "up") }
            "screen_press" -> acc { it.press(g.optString("key")) }
            else -> "ERROR: unknown action $name"
        }
    }

    private fun acc(f: (NehaAccessibility) -> String): String {
        val s = NehaAccessibility.inst
            ?: return "ERROR: screen control is off. Ask the user to enable it (open_settings page accessibility)."
        return f(s)
    }

    fun settingsIntent(page: String): Intent? = when (page) {
        "wifi" -> Intent(Settings.Panel.ACTION_WIFI)
        "internet" -> Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
        "bluetooth" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
        "display" -> Intent(Settings.ACTION_DISPLAY_SETTINGS)
        "sound" -> Intent(Settings.ACTION_SOUND_SETTINGS)
        "apps" -> Intent(Settings.ACTION_APPLICATION_SETTINGS)
        "battery" -> Intent(Intent.ACTION_POWER_USAGE_SUMMARY)
        "location" -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        "accessibility" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        "notifications" -> Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")
        "write" -> Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + a.packageName))
        "tts" -> Intent("com.android.settings.TTS_SETTINGS")
        "main" -> Intent(Settings.ACTION_SETTINGS)
        else -> null
    }

    private fun openApp(name: String): String {
        val q = name.trim().lowercase()
        if (q.isEmpty()) return "ERROR: no app name"
        val pm = a.packageManager
        val li = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(li, 0).map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
        val hit = apps.firstOrNull { it.first.lowercase() == q }
            ?: apps.firstOrNull { it.first.lowercase().contains(q) }
            ?: apps.firstOrNull { it.first.length > 2 && q.contains(it.first.lowercase()) }
            ?: return "ERROR: app not found. Installed apps: " + apps.map { it.first }.sorted().take(80).joinToString(", ")
        val i = pm.getLaunchIntentForPackage(hit.second) ?: return "ERROR: cannot launch ${hit.first}"
        start(i)
        return "opened ${hit.first}"
    }

    // returns Pair(number, displayName)
    private fun resolve(t: String): Pair<String, String>? {
        val digits = t.filter { it.isDigit() || it == '+' }
        if (digits.count { it.isDigit() } >= 5 && t.none { it.isLetter() }) return digits to digits
        if (a.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        val c = a.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME),
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " LIKE ?",
            arrayOf("%$t%"), null
        )
        c?.use {
            if (it.moveToFirst()) return it.getString(0) to it.getString(1)
        }
        return null
    }

    private fun flashlight(on: Boolean): String {
        val cm = a.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return "ERROR: this phone has no flashlight"
        cm.setTorchMode(id, on)
        return if (on) "flashlight on" else "flashlight off"
    }

    private fun setVolume(stream: String, pct: Int): String {
        val am = a.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val s = when (stream) {
            "ring" -> AudioManager.STREAM_RING
            "alarm" -> AudioManager.STREAM_ALARM
            "notification" -> AudioManager.STREAM_NOTIFICATION
            else -> AudioManager.STREAM_MUSIC
        }
        val max = am.getStreamMaxVolume(s)
        am.setStreamVolume(s, (max * pct.coerceIn(0, 100) / 100.0).roundToInt(), 0)
        return "$stream volume set to ${pct.coerceIn(0, 100)}%"
    }

    private fun setBrightness(pct: Int): String {
        if (!Settings.System.canWrite(a)) {
            settingsIntent("write")?.let { start(it) }
            return "ERROR: needs 'modify system settings' permission. Opened the page; ask the user to allow it, then retry."
        }
        val p = pct.coerceIn(1, 100)
        Settings.System.putInt(a.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        Settings.System.putInt(a.contentResolver, Settings.System.SCREEN_BRIGHTNESS, (255 * p / 100.0).roundToInt().coerceIn(1, 255))
        return "brightness set to $p%"
    }

    private fun deviceStatus(): String {
        val bm = a.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val lvl = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val st = a.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
        val cm = a.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val net = when {
            caps == null -> "offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
            else -> "other"
        }
        val now = SimpleDateFormat("EEEE, d MMMM yyyy, HH:mm", Locale.ENGLISH).format(Date())
        return "battery $lvl%${if (charging) " (charging)" else ""}, network: $net, time: $now, device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}"
    }

    // ---------- tool declarations for Gemini ----------
    private fun fn(name: String, desc: String, vararg p: Triple<String, String, String>, req: List<String> = emptyList()): JSONObject {
        val o = JSONObject().put("name", name).put("description", desc)
        if (p.isNotEmpty()) {
            val props = JSONObject()
            p.forEach { props.put(it.first, JSONObject().put("type", it.second).put("description", it.third)) }
            val params = JSONObject().put("type", "object").put("properties", props)
            if (req.isNotEmpty()) params.put("required", JSONArray(req))
            o.put("parameters", params)
        }
        return o
    }

    private fun s(n: String, d: String) = Triple(n, "string", d)
    private fun i(n: String, d: String) = Triple(n, "integer", d)
    private fun b(n: String, d: String) = Triple(n, "boolean", d)

    fun declarations(): JSONArray {
        val l = listOf(
            fn("open_app", "Open an installed app by its name as shown on the phone (use the English label, e.g. WhatsApp, YouTube, Camera, Settings).", s("name", "App name"), req = listOf("name")),
            fn("call_phone", "Open the dialer for a contact name or phone number. The user presses call themselves.", s("target", "Contact name or number"), req = listOf("target")),
            fn("send_sms", "Open an SMS draft to a contact name or number. The user presses send themselves.", s("target", "Contact name or number"), s("message", "Message text"), req = listOf("target", "message")),
            fn("open_url", "Open a http(s) link in the browser.", s("url", "Full URL"), req = listOf("url")),
            fn("youtube_search", "Search YouTube (music, videos) and show results.", s("query", "Search words"), req = listOf("query")),
            fn("navigate", "Open maps for a place or address.", s("place", "Place or address"), req = listOf("place")),
            fn("flashlight", "Turn the flashlight on or off.", b("on", "true to turn on"), req = listOf("on")),
            fn("set_volume", "Set a volume level.", s("stream", "music, ring, alarm or notification"), i("percent", "0 to 100"), req = listOf("percent")),
            fn("set_brightness", "Set screen brightness.", i("percent", "1 to 100"), req = listOf("percent")),
            fn("set_alarm", "Set an alarm for a time of day (24-hour).", i("hour", "0-23"), i("minute", "0-59"), s("label", "Label"), req = listOf("hour", "minute")),
            fn("set_timer", "Start a countdown timer.", i("seconds", "Duration in seconds"), s("label", "Label"), req = listOf("seconds")),
            fn("open_settings", "Open a phone settings page.", s("page", "wifi, internet, bluetooth, display, sound, apps, battery, location, accessibility, notifications, write, tts, main"), req = listOf("page")),
            fn("device_status", "Get battery level, charging state, network, current date and time, device model."),
            fn("remember", "Save a lasting fact or preference about the user for future chats.", s("fact", "Short fact"), req = listOf("fact")),
            fn("forget", "Delete remembered facts containing a keyword.", s("keyword", "Keyword"), req = listOf("keyword")),
            fn("stock_quote", "Get a stock, ETF, index, forex or crypto quote with SMA20, SMA50 and RSI14 from Yahoo Finance (e.g. AAPL, TSLA, BTC-USD, ^GSPC, EURUSD=X).", s("symbol", "Ticker symbol"), req = listOf("symbol")),
            fn("dse_quote", "Get the latest Dhaka Stock Exchange (DSE) row for a trading code (e.g. GP, BRACBANK).", s("code", "DSE trading code"), req = listOf("code")),
            fn("news_search", "Search recent news headlines (shares, companies, any topic).", s("query", "Search words"), s("lang", "bn or en"), req = listOf("query")),
            fn("weather", "Get current weather and 3-day forecast for a city.", s("city", "City name"), req = listOf("city")),
            fn("read_notifications", "Read the user's recent phone notifications."),
            fn("screen_read", "Read the text currently visible on the phone screen."),
            fn("screen_click", "Tap a button or item on screen by its visible text.", s("text", "Visible text"), req = listOf("text")),
            fn("screen_type", "Type text into the focused or first input field on screen.", s("text", "Text to type"), req = listOf("text")),
            fn("screen_scroll", "Scroll the current screen.", s("direction", "up or down"), req = listOf("direction")),
            fn("screen_press", "Press a system key.", s("key", "back, home, recents, notifications, quick_settings, lock, screenshot"), req = listOf("key"))
        )
        return JSONArray(l)
    }
}
