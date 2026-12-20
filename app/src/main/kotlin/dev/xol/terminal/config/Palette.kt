// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Xol Terminal Authors
package dev.xol.terminal.config

import android.graphics.Color

/** A terminal color scheme plus the derived colors used by the app chrome. */
class Palette(
    val name: String,
    val bg: Int,
    val fg: Int,
    val cursor: Int,
    val selBg: Int,
    val selFg: Int,
    val ansi: IntArray,
) {
    /** Darker bar color for tabs / status bar. */
    val surface: Int = blend(bg, Color.BLACK, 0.35f)
    /** Slightly lifted color for extra-key buttons. */
    val keyBg: Int = blend(bg, fg, 0.12f)
    val keyBgActive: Int = blend(bg, ansi[4], 0.55f)
    val accent: Int = ansi[4]

    /** Full xterm 256-color table (0-15 come from the theme). */
    val table: IntArray = IntArray(256).also { t ->
        for (i in 0 until 16) t[i] = ansi[i]
        val steps = intArrayOf(0, 95, 135, 175, 215, 255)
        for (i in 16 until 232) {
            val n = i - 16
            t[i] = Color.rgb(steps[n / 36], steps[(n / 6) % 6], steps[n % 6])
        }
        for (i in 232 until 256) {
            val v = 8 + (i - 232) * 10
            t[i] = Color.rgb(v, v, v)
        }
    }

    companion object {
        private fun c(hex: String): Int = Color.parseColor(hex)

        fun blend(a: Int, b: Int, t: Float): Int = Color.rgb(
            (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt(),
        )

        /** Catppuccin Mocha, using the official terminal mapping. */
        val MOCHA_HEX = listOf(
            "#45475a", "#f38ba8", "#a6e3a1", "#f9e2af", "#89b4fa", "#f5c2e7", "#94e2d5", "#bac2de",
            "#585b70", "#f38ba8", "#a6e3a1", "#f9e2af", "#89b4fa", "#f5c2e7", "#94e2d5", "#a6adc8",
        )

        /** Nova (trevordmiller/nova) terminal colors. */
        val NOVA_HEX = listOf(
            "#3c4c55", "#df8c8c", "#a8ce93", "#dada93", "#83afe5", "#9a93e1", "#7fc1ca", "#c5d4dd",
            "#899ba6", "#df8c8c", "#a8ce93", "#dada93", "#83afe5", "#9a93e1", "#7fc1ca", "#e6eef3",
        )

        fun mocha() = Palette(
            "mocha", c("#1e1e2e"), c("#cdd6f4"), c("#f5e0dc"), c("#585b70"), c("#cdd6f4"),
            IntArray(16) { c(MOCHA_HEX[it]) },
        )

        fun nova() = Palette(
            "nova", c("#3c4c55"), c("#c5d4dd"), c("#7fc1ca"), c("#556873"), c("#e6eef3"),
            IntArray(16) { c(NOVA_HEX[it]) },
        )

        /**
         * Reads `<name>.background`, `.foreground`, `.cursor`, `.selection`, `.selection.text`
         * and `.color0` .. `.color15` from colors.properties and themes/*.properties; anything missing falls back to
         * the built-in theme with the same name (or Mocha).
         */
        fun fromProps(name: String, p: Map<String, String>): Palette {
            val base = when (name) {
                "nova" -> nova()
                else -> mocha()
            }
            fun col(key: String, def: Int): Int =
                p["$name.$key"]?.let { runCatching { Color.parseColor(it) }.getOrNull() } ?: def
            val ansi = IntArray(16) { col("color$it", base.ansi[it]) }
            return Palette(
                name,
                col("background", base.bg), col("foreground", base.fg), col("cursor", base.cursor),
                col("selection", base.selBg), col("selection.text", base.selFg), ansi,
            )
        }
    }
}
