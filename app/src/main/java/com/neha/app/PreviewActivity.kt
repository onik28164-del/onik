package com.neha.app

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.webkit.WebView

class PreviewActivity : Activity() {

    companion object {
        var html: String = ""
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val w = WebView(this)
        w.settings.javaScriptEnabled = true
        w.settings.allowFileAccess = false
        w.settings.allowContentAccess = false
        setContentView(w)
        w.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
    }
}
