// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Xol Terminal Authors
package dev.xol.terminal.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import dev.xol.terminal.Paths
import dev.xol.terminal.config.XolConfig
import dev.xol.terminal.term.TerminalSession

/** Connection details of the running desktop session; kept in memory only, never written to disk. */
object DesktopState {
    @Volatile var port = 0
    @Volatile var token = ""
    @Volatile var password = ""
    @Volatile var session: TerminalSession? = null
    val active: Boolean get() = session != null && port != 0

    fun set(p: Int, t: String, pw: String, s: TerminalSession) {
        port = p; token = t; password = pw; session = s
    }

    fun clear() {
        port = 0; token = ""; password = ""; session = null
    }
}

/**
 * Shows the guest desktop. The guest runs a VNC server plus websockify/noVNC on 127.0.0.1;
 * this activity just points a WebView at it. Nothing is exposed to the network.
 */
class DesktopActivity : Activity() {
    private lateinit var web: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!DesktopState.active) { finish(); return }
        val cfg = XolConfig(Paths(this)).also { it.load() }
        val pal = cfg.palette
        window.statusBarColor = pal.surface
        window.navigationBarColor = pal.surface

        web = WebView(this).apply {
            setBackgroundColor(pal.bg)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.setSupportZoom(false)
            webViewClient = object : WebViewClient() {
                // never leave the local noVNC page
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean =
                    r.url.host != "127.0.0.1"
            }
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(pal.surface)
            gravity = Gravity.CENTER_VERTICAL
        }
        fun button(label: String, onClick: () -> Unit) = TextView(this).apply {
            text = label
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(pal.fg)
            background = GradientDrawable().apply { setColor(pal.keyBg); cornerRadius = 20f }
            setOnClickListener { onClick() }
        }
        val lp = { LinearLayout.LayoutParams(0, (44 * resources.displayMetrics.density).toInt(), 1f).apply { setMargins(6, 6, 6, 6) } }
        bar.addView(button("Terminal") { finish() }, lp())
        bar.addView(button("Reload") { load() }, lp())
        bar.addView(button("Keyboard") {
            web.requestFocus()
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .toggleSoftInput(InputMethodManager.SHOW_FORCED, 0)
        }, lp())

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.bg)
            addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(bar, LinearLayout.LayoutParams(-1, -2))
        }
        setContentView(root)
        load()
    }

    private fun load() {
        val path = Uri.encode("websockify?token=${DesktopState.token}")
        val url = "http://127.0.0.1:${DesktopState.port}/vnc.html?autoconnect=true&resize=scale" +
            "&reconnect=true&reconnect_delay=1500&password=${Uri.encode(DesktopState.password)}&path=$path"
        web.loadUrl(url)
    }

    override fun onBackPressed() = finish()

    override fun onDestroy() {
        if (::web.isInitialized) { web.stopLoading(); web.destroy() }
        super.onDestroy()
    }
}
