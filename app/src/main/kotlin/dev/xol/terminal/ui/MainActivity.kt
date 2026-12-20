// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Xol Terminal Authors
package dev.xol.terminal.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Vibrator
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import dev.xol.terminal.Paths
import dev.xol.terminal.boot.Bootstrap
import dev.xol.terminal.boot.Desktop
import dev.xol.terminal.boot.Distro
import dev.xol.terminal.boot.Launcher
import dev.xol.terminal.config.XolConfig
import dev.xol.terminal.service.KeepAliveService
import dev.xol.terminal.term.Sessions
import dev.xol.terminal.term.TerminalSession
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom

class MainActivity : Activity(), Sessions.Ui {
    private lateinit var paths: Paths
    private lateinit var cfg: XolConfig
    private lateinit var root: LinearLayout
    private lateinit var tabBar: LinearLayout
    private lateinit var tabScroll: HorizontalScrollView
    private lateinit var term: TerminalView
    private lateinit var keys: ExtraKeysView
    private lateinit var overlay: LinearLayout
    private lateinit var overlayTitle: TextView
    private lateinit var overlayStatus: TextView
    private lateinit var overlayBar: ProgressBar
    private var current: TerminalSession? = null
    private var cfgStamp = 0L
    private var installing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        paths = Paths(this)
        XolConfig.installDefaults(this, paths)
        cfg = XolConfig(paths).also { it.load() }
        cfgStamp = cfg.stamp()
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        buildUi()
        applyConfig()
        requestStorageIfWanted()
        KeepAliveService.start(this)
        startFlow()
    }

    override fun onResume() {
        super.onResume()
        Sessions.ui = this
        if (cfg.stamp() != cfgStamp) reloadConfig(false)
        current?.let { attach(it) }
    }

    override fun onPause() {
        if (Sessions.ui === this) Sessions.ui = null
        super.onPause()
    }

    override fun onBackPressed() {
        moveTaskToBack(true)
    }

    // ------------------------------------------------------------------ UI

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        tabBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        tabScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(tabBar)
        }
        val plus = barButton("+") { newSession() }
        val menu = barButton("⋮") { showMenu(it) }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(tabScroll, LinearLayout.LayoutParams(0, dp(40), 1f))
            addView(plus, LinearLayout.LayoutParams(dp(44), dp(40)))
            addView(menu, LinearLayout.LayoutParams(dp(44), dp(40)))
        }
        topBar = top

        term = TerminalView(this).apply {
            onTap = { showKeyboard() }
            closeSession = { s -> this@MainActivity.closeSession(s) }
            onModifiersChanged = { keys.setModifiers(ctrl, alt) }
        }
        keys = ExtraKeysView(this) { spec -> onExtraKey(spec) }

        overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(32), dp(32), dp(32))
            visibility = View.GONE
        }
        overlayTitle = TextView(this).apply { textSize = 20f; gravity = Gravity.CENTER; text = "Setting up" }
        overlayBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        overlayStatus = TextView(this).apply { textSize = 14f; gravity = Gravity.CENTER }
        overlay.addView(overlayTitle)
        overlay.addView(overlayBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(24)).apply { topMargin = dp(16) })
        overlay.addView(overlayStatus, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })

        val frame = FrameLayout(this).apply {
            addView(term, FrameLayout.LayoutParams(-1, -1))
            addView(this@MainActivity.overlay, FrameLayout.LayoutParams(-1, -1))
        }
        root.addView(top, LinearLayout.LayoutParams(-1, dp(40)))
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(keys, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(root)
    }

    private lateinit var topBar: LinearLayout

    private fun barButton(label: String, onClick: (View) -> Unit) = TextView(this).apply {
        text = label
        textSize = 20f
        gravity = Gravity.CENTER
        setOnClickListener { onClick(it) }
    }

    private fun applyConfig() {
        val pal = cfg.palette
        window.statusBarColor = pal.surface
        window.navigationBarColor = pal.surface
        if (cfg.keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (cfg.xol.bool("fullscreen", false)) window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        root.setBackgroundColor(pal.bg)
        topBar.setBackgroundColor(pal.surface)
        for (i in 0 until topBar.childCount) (topBar.getChildAt(i) as? TextView)?.setTextColor(pal.fg)
        overlay.setBackgroundColor(pal.bg)
        overlayTitle.setTextColor(pal.fg)
        overlayStatus.setTextColor(pal.ansi[15])
        term.applyConfig(cfg)
        keys.rebuild(cfg)
        keys.setModifiers(term.ctrl, term.alt)
        refreshTabs()
    }

    private fun reloadConfig(toast: Boolean) {
        cfg.load()
        cfgStamp = cfg.stamp()
        applyConfig()
        if (toast) Toast.makeText(this, "Reloaded .xol (${cfg.palette.name})", Toast.LENGTH_SHORT).show()
    }

    private fun refreshTabs() {
        tabBar.removeAllViews()
        val pal = cfg.palette
        for (s in Sessions.list) {
            val active = s === current
            val label = (if (s.exitCode != null) "✕ " else "") + "${s.tag}${s.id}: ${s.title.take(18)}"
            val tv = TextView(this).apply {
                text = label
                textSize = 13f
                typeface = Typeface.create(cfg.typeface, if (active) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (active) pal.bg else pal.fg)
                setPadding(dp(12), 0, dp(12), 0)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    setColor(if (active) pal.accent else pal.keyBg)
                    cornerRadius = dp(8).toFloat()
                }
                setOnClickListener { attach(s) }
                setOnLongClickListener { closeSession(s); true }
            }
            tabBar.addView(tv, LinearLayout.LayoutParams(-2, dp(32)).apply { setMargins(dp(4), 0, dp(2), 0) })
        }
    }

    private fun showMenu(anchor: View) {
        val m = PopupMenu(this, anchor)
        val items = ArrayList<String>()
        items += listOf("New session…", "Close session", "—", "Desktop…")
        if (DesktopState.active) items += listOf("Open desktop view", "Stop desktop")
        items += listOf("—", "Theme…", "Default distro…", "—", "Copy visible screen", "Paste", "—",
            "Font size +", "Font size -", "Reload .xol", "Reset terminal", "Exit app")
        items.forEachIndexed { i, t -> if (t != "—") m.menu.add(0, i, i, t) }
        m.setOnMenuItemClickListener { item ->
            when (items[item.itemId]) {
                "New session…" -> pickDistro("New session") { newSession(it) }
                "Close session" -> current?.let { closeSession(it) }
                "Desktop…" -> pickDistro("Desktop on…") { d -> pickDesktop(d) { de -> startDesktop(d, de) } }
                "Open desktop view" -> openDesktopView()
                "Stop desktop" -> stopDesktop()
                "Theme…" -> pickTheme()
                "Default distro…" -> pickDistro("Default distro") {
                    cfg.xol.set("distro", it.id); reloadConfig(false)
                    Toast.makeText(this, "Default: ${it.label}", Toast.LENGTH_SHORT).show()
                }
                "Copy visible screen" -> copyScreen()
                "Paste" -> term.paste()
                "Font size +" -> { cfg.xol.set("font.size", (cfg.fontSize + 1).toString()); reloadConfig(false) }
                "Font size -" -> { cfg.xol.set("font.size", (cfg.fontSize - 1).toString()); reloadConfig(false) }
                "Reload .xol" -> reloadConfig(true)
                "Reset terminal" -> current?.emu?.reset()
                "Exit app" -> startService(
                    Intent(this, KeepAliveService::class.java).setAction(KeepAliveService.ACTION_EXIT),
                )
            }
            true
        }
        m.show()
    }

    private fun pickDistro(title: String, then: (Distro) -> Unit) {
        val ds = Distro.values()
        val names = Array(ds.size) { i ->
            val d = ds[i]
            d.label + if (!paths.proot.isFile || Bootstrap.isInstalled(paths, d)) "" else "  (downloads on first use)"
        }
        AlertDialog.Builder(this).setTitle(title).setItems(names) { _, i -> then(ds[i]) }.show()
    }

    private fun pickDesktop(d: Distro, then: (Desktop) -> Unit) {
        val opts = d.desktops
        val names = Array(opts.size) { opts[it].label }
        AlertDialog.Builder(this).setTitle("${d.label} desktop").setItems(names) { _, i -> then(opts[i]) }.show()
    }

    private fun pickTheme() {
        val names = cfg.themeNames().toTypedArray()
        if (names.isEmpty()) return
        AlertDialog.Builder(this).setTitle("Theme").setItems(names) { _, i ->
            cfg.setTheme(names[i]); reloadConfig(true)
        }.show()
    }

    private fun copyScreen() {
        val s = current ?: return
        val emu = s.emu
        val text = emu.getText(0, 0, emu.rows - 1, emu.cols - 1)
        val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("xol", text))
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
    }

    private fun onExtraKey(spec: dev.xol.terminal.config.KeySpec) {
        when (spec.name) {
            "CTRL" -> { term.ctrl = !term.ctrl; keys.setModifiers(term.ctrl, term.alt) }
            "ALT" -> { term.alt = !term.alt; keys.setModifiers(term.ctrl, term.alt) }
            "KEYBOARD" -> term.toggleKeyboard()
            "PASTE" -> term.paste()
            "COPY" -> copyScreen()
            else -> {
                if (spec.send != null) {
                    if (spec.send.length == 1) term.sendText(spec.send) else term.sendRaw(spec.send)
                } else {
                    term.sendNamed(spec.name)
                }
            }
        }
    }

    // ------------------------------------------------------------------ sessions

    private fun startFlow() = ensureInstalled(cfg.distro) { ensureSession() }

    /** Downloads and unpacks [d] if needed (with the progress overlay), then runs [then]. */
    private fun ensureInstalled(d: Distro, then: () -> Unit) {
        if (installing) return
        if (!paths.proot.isFile || Bootstrap.isInstalled(paths, d)) { then(); return }
        installing = true
        overlayTitle.text = "Setting up ${d.label}"
        overlayStatus.text = ""
        overlayBar.progress = 0
        overlay.visibility = View.VISIBLE
        Thread {
            try {
                Bootstrap.install(this, paths, cfg, d) { msg, pct ->
                    runOnUiThread { overlayStatus.text = msg; overlayBar.progress = pct }
                }
                runOnUiThread { installing = false; overlay.visibility = View.GONE; then() }
            } catch (e: Exception) {
                runOnUiThread {
                    installing = false
                    overlayTitle.text = "Setup failed"
                    overlayStatus.text = "${e.message}\n\nTap to retry, or open the menu for another distro."
                    overlay.setOnClickListener { overlay.setOnClickListener(null); ensureInstalled(d, then) }
                }
            }
        }.start()
    }

    private fun ensureSession() {
        if (Sessions.list.isEmpty()) newSession() else attach(current ?: Sessions.list.first())
    }

    private fun newSession(d: Distro = cfg.distro) {
        if (installing) return
        ensureInstalled(d) { openSession(d) }
    }

    private fun openSession(
        d: Distro, command: String? = null, env: Map<String, String> = emptyMap(), tag: String = "",
    ): TerminalSession {
        if (paths.proot.isFile && Bootstrap.isInstalled(paths, d)) Bootstrap.refreshOverlay(this, paths, cfg, d)
        val spec = Launcher.spec(paths, cfg, d, command, env)
        val cols = if (term.width > 0) term.gridCols else 80
        val rows = if (term.height > 0) term.gridRows else 24
        val s = TerminalSession(Sessions.nextId(), spec, cols, rows, cfg.scrollback)
        s.tag = if (tag.isNotEmpty()) tag else if (d != cfg.distro) "${d.id.take(4)}·" else ""
        Sessions.add(s)
        attach(s)
        s.start()
        return s
    }

    // ------------------------------------------------------------------ desktop

    private fun randomString(n: Int, alphabet: String): String {
        val r = SecureRandom()
        return buildString { repeat(n) { append(alphabet[r.nextInt(alphabet.length)]) } }
    }

    private fun startDesktop(d: Distro, de: Desktop) {
        if (!paths.proot.isFile) {
            Toast.makeText(this, "proot is not bundled in this build", Toast.LENGTH_LONG).show()
            return
        }
        stopDesktop()
        cfg.xol.set("desktop.environment.${d.id}", de.id)
        reloadConfig(false)
        ensureInstalled(d) {
            val port = cfg.desktopPort
            val token = randomString(16, "0123456789abcdef")
            val pass = randomString(8, "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789")
            val env = mapOf("XOL_DESKTOP" to de.id, "XOL_TOKEN" to token, "XOL_VNC_PASSWORD" to pass)
            val s = openSession(d, "xol-desktop start", env, "desk·")
            DesktopState.set(port, token, pass, s)
            Toast.makeText(this, "Starting ${de.id} on ${d.label}… the desktop opens when it is ready", Toast.LENGTH_LONG).show()
            waitForDesktop(s, port)
        }
    }

    private fun portOpen(port: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 500); true }
    } catch (ignored: Exception) {
        false
    }

    private fun waitForDesktop(s: TerminalSession, port: Int) {
        Thread {
            val deadline = System.currentTimeMillis() + 20 * 60_000L
            while (System.currentTimeMillis() < deadline && DesktopState.session === s) {
                if (s.exitCode != null) {
                    runOnUiThread {
                        Toast.makeText(this, "Desktop stopped, see the desk tab for details", Toast.LENGTH_LONG).show()
                        DesktopState.clear()
                    }
                    return@Thread
                }
                if (portOpen(port)) { runOnUiThread { openDesktopView() }; return@Thread }
                try { Thread.sleep(1500) } catch (ignored: InterruptedException) { return@Thread }
            }
        }.start()
    }

    private fun openDesktopView() {
        if (DesktopState.active) startActivity(Intent(this, DesktopActivity::class.java))
    }

    private fun stopDesktop() {
        val s = DesktopState.session ?: return
        DesktopState.clear()
        if (Sessions.list.contains(s)) closeSession(s)
    }

    private fun attach(s: TerminalSession) {
        current = s
        term.session = s
        refreshTabs()
        term.requestFocus()
        term.invalidate()
    }

    private fun closeSession(s: TerminalSession) {
        Sessions.remove(s)
        if (Sessions.list.isEmpty()) {
            current = null
            newSession()
        } else {
            attach(Sessions.list.last())
        }
    }

    private fun requestStorageIfWanted() {
        if (!cfg.xol.bool("storage.access", true) || Build.VERSION.SDK_INT < 23) return
        if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE), 1,
            )
        }
    }

    // ------------------------------------------------------------------ Sessions.Ui

    override fun onChanged(s: TerminalSession) {
        if (s === current) term.invalidate()
    }

    override fun onTitle(s: TerminalSession) = refreshTabs()

    override fun onExit(s: TerminalSession) {
        runOnUiThread { refreshTabs(); if (s === current) term.invalidate() }
    }

    override fun onBell(s: TerminalSession) {
        if (cfg.vibrateOnBell) {
            @Suppress("DEPRECATION")
            (getSystemService(VIBRATOR_SERVICE) as? Vibrator)?.vibrate(40)
        }
    }

    override fun onXol(cmd: String) {
        if (cmd == "reload") reloadConfig(true)
    }
}
