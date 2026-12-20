// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Xol Terminal Authors
package dev.xol.terminal.config

import android.content.Context
import android.graphics.Typeface
import dev.xol.terminal.Paths
import dev.xol.terminal.boot.Desktop
import dev.xol.terminal.boot.Distro
import dev.xol.terminal.term.Keys
import java.io.File

/** One button of the extra-keys row. */
class KeySpec(
    val name: String,
    val label: String,
    /** Literal text to send, or null for special/named keys. */
    val send: String?,
    val repeat: Boolean,
)

/** Loads and owns everything under `~/.xol`. */
class XolConfig(private val paths: Paths) {
    val xol = PropFile(File(paths.xolDir, "xol.properties"))
    val colors = PropFile(File(paths.xolDir, "colors.properties"))
    val keypad = PropFile(File(paths.xolDir, "keypad.properties"))

    /** colors.properties on top of every ~/.xol/themes/*.properties. */
    var themes: Map<String, String> = emptyMap(); private set
    var palette: Palette = Palette.mocha(); private set
    var typeface: Typeface = Typeface.MONOSPACE; private set

    fun load() {
        xol.load(); colors.load(); keypad.load()
        val merged = LinkedHashMap<String, String>()
        File(paths.xolDir, "themes").listFiles { f -> f.name.endsWith(".properties") }?.sortedBy { it.name }?.forEach {
            val pf = PropFile(it); pf.load(); merged.putAll(pf.map)
        }
        merged.putAll(colors.map)
        themes = merged
        palette = Palette.fromProps(colors.str("theme", "mocha"), themes)
        typeface = try {
            val f = File(paths.xolDir, xol.str("font.file", "font.ttf"))
            if (f.isFile) Typeface.createFromFile(f) else Typeface.MONOSPACE
        } catch (ignored: Exception) {
            Typeface.MONOSPACE
        }
    }

    /** Sum of modification times, used to notice edits made from inside Ubuntu. */
    fun stamp(): Long = listOf(xol.file, colors.file, keypad.file, File(paths.xolDir, xol.str("font.file", "font.ttf")),
        File(paths.xolDir, "themes"))
        .sumOf { it.lastModified() } +
        (File(paths.xolDir, "themes").listFiles()?.sumOf { it.lastModified() } ?: 0L)

    /** Every theme that defines a background, e.g. mocha, nova, dracula... */
    fun themeNames(): List<String> =
        themes.keys.filter { it.endsWith(".background") }.map { it.removeSuffix(".background") }.sorted()

    fun setTheme(name: String) = colors.set("theme", name)

    val fontSize: Int get() = xol.int("font.size", 14).coerceIn(6, 40)
    val scrollback: Int get() = xol.int("scrollback", 5000).coerceIn(0, 100000)
    val cursorStyle: String get() = xol.str("cursor.style", "block")
    val cursorBlink: Boolean get() = xol.bool("cursor.blink", true)
    val boldBright: Boolean get() = xol.bool("bold.bright", true)
    val vibrateOnBell: Boolean get() = xol.str("bell", "vibrate") == "vibrate"
    val keepScreenOn: Boolean get() = xol.bool("keep.screen.on", false)
    val showExtraKeys: Boolean get() = xol.bool("extra.keys", true)
    val term: String get() = xol.str("term", "xterm-256color")

    // ---- distros and desktops
    val distro: Distro get() = Distro.of(xol.str("distro", "ubuntu"))
    val desktopRes: String get() = xol.str("desktop.resolution", "1280x720")
    val desktopPort: Int get() = xol.int("desktop.port", 6080).coerceIn(1024, 65535)
    val desktopTheme: String get() = xol.str("desktop.theme", "mocha")

    /** `desktop.environment.<distro>` wins over `desktop.environment`; `auto` = the distro's default. */
    fun desktopFor(d: Distro): Desktop {
        val v = xol.str("desktop.environment.${d.id}", xol.str("desktop.environment", "auto"))
        return Desktop.of(v)?.takeIf { it in d.desktops } ?: d.defaultDesktop
    }

    /** Rows of the extra-keys bar as declared by `row.N` in keypad.properties. */
    fun keypadRows(): List<List<KeySpec>> {
        val rows = ArrayList<List<KeySpec>>()
        for (n in 1..8) {
            val line = keypad.map["row.$n"] ?: continue
            val keys = line.split(Regex("\\s+")).filter { it.isNotEmpty() }.map { keySpec(it) }
            if (keys.isNotEmpty()) rows.add(keys)
        }
        if (rows.isEmpty()) rows.add(listOf("ESC", "TAB", "CTRL", "ALT", "-", "/", "UP", "KEYBOARD").map { keySpec(it) })
        return rows
    }

    private fun keySpec(name: String): KeySpec {
        val label = keypad.map["key.$name.label"]
        val send = keypad.map["key.$name.send"]?.let { Keys.unescape(it) }
        val repeat = name in setOf("UP", "DOWN", "LEFT", "RIGHT", "BKSP", "PGUP", "PGDN")
        if (send != null) return KeySpec(name, label ?: name, send, false)
        if (name in Keys.NAMES || name in SPECIALS) {
            return KeySpec(name, label ?: DEFAULT_LABELS[name] ?: name, null, repeat)
        }
        // any other token is typed literally (e.g. "-", "/", "|", "~")
        return KeySpec(name, label ?: name, Keys.unescape(name), false)
    }

    companion object {
        val SPECIALS = setOf("CTRL", "ALT", "KEYBOARD", "PASTE", "COPY")
        val DEFAULT_LABELS = mapOf(
            "UP" to "▲", "DOWN" to "▼", "LEFT" to "◀", "RIGHT" to "▶", "BKSP" to "⌫",
            "ENTER" to "⏎", "KEYBOARD" to "⌨", "PGUP" to "PgUp", "PGDN" to "PgDn",
        )

        /** Creates ~/.xol and the shell skeleton on first launch; never overwrites user edits. */
        fun installDefaults(ctx: Context, paths: Paths) {
            paths.ensureDirs()
            copyAssets(ctx, "xol", paths.xolDir)
            copyAssets(ctx, "home-skel", paths.home)
        }

        private fun copyAssets(ctx: Context, assetDir: String, dest: File) {
            val am = ctx.assets
            val names = am.list(assetDir) ?: return
            dest.mkdirs()
            for (n in names) {
                val sub = "$assetDir/$n"
                // aapt2 drops assets whose name starts with "."; "dot-bashrc" is stored as ".bashrc"
                val out = File(dest, if (n.startsWith("dot-")) "." + n.removePrefix("dot-") else n)
                if ((am.list(sub) ?: emptyArray()).isNotEmpty()) {
                    copyAssets(ctx, sub, out)
                } else if (!out.exists()) {
                    am.open(sub).use { i -> out.outputStream().use { o -> i.copyTo(o) } }
                }
            }
        }
    }
}
