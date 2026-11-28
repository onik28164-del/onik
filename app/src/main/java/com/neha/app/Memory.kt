package com.neha.app

import android.content.Context
import org.json.JSONArray

class Memory(ctx: Context) {
    private val p = ctx.getSharedPreferences("neha_mem", Context.MODE_PRIVATE)

    fun all(): List<String> {
        return try {
            val a = JSONArray(p.getString("f", "[]"))
            (0 until a.length()).map { a.getString(it) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun save(l: List<String>) {
        val a = JSONArray()
        l.forEach { a.put(it) }
        p.edit().putString("f", a.toString()).apply()
    }

    fun add(f: String) {
        val l = all().toMutableList()
        l.add(f.take(300))
        save(l.takeLast(100))
    }

    fun forget(k: String): Int {
        val l = all()
        val keep = l.filter { !it.contains(k, ignoreCase = true) }
        save(keep)
        return l.size - keep.size
    }

    fun clear() {
        save(emptyList())
    }
}
