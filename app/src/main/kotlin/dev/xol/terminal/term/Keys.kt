// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Xol Terminal Authors
package dev.xol.terminal.term

import android.view.KeyEvent

/** Key names (as used in keypad.properties) and their xterm escape encodings. */
object Keys {
    private val FUNC_TILDE = mapOf(
        "F5" to 15, "F6" to 17, "F7" to 18, "F8" to 19,
        "F9" to 20, "F10" to 21, "F11" to 23, "F12" to 24,
    )
    private val FUNC_SS3 = mapOf("F1" to 'P', "F2" to 'Q', "F3" to 'R', "F4" to 'S')
    private val TILDE = mapOf("INS" to 2, "DEL" to 3, "PGUP" to 5, "PGDN" to 6)
    private val CURSOR = mapOf("UP" to 'A', "DOWN" to 'B', "RIGHT" to 'C', "LEFT" to 'D', "HOME" to 'H', "END" to 'F')

    val NAMES: Set<String> = CURSOR.keys + TILDE.keys + FUNC_SS3.keys + FUNC_TILDE.keys +
        setOf("ESC", "TAB", "BKSP", "ENTER")

    fun nameForKeyCode(k: Int): String? = when (k) {
        KeyEvent.KEYCODE_DPAD_UP -> "UP"
        KeyEvent.KEYCODE_DPAD_DOWN -> "DOWN"
        KeyEvent.KEYCODE_DPAD_LEFT -> "LEFT"
        KeyEvent.KEYCODE_DPAD_RIGHT -> "RIGHT"
        KeyEvent.KEYCODE_MOVE_HOME -> "HOME"
        KeyEvent.KEYCODE_MOVE_END -> "END"
        KeyEvent.KEYCODE_PAGE_UP -> "PGUP"
        KeyEvent.KEYCODE_PAGE_DOWN -> "PGDN"
        KeyEvent.KEYCODE_INSERT -> "INS"
        KeyEvent.KEYCODE_FORWARD_DEL -> "DEL"
        KeyEvent.KEYCODE_DEL -> "BKSP"
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> "ENTER"
        KeyEvent.KEYCODE_TAB -> "TAB"
        KeyEvent.KEYCODE_ESCAPE -> "ESC"
        in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> "F" + (k - KeyEvent.KEYCODE_F1 + 1)
        else -> null
    }

    fun encode(name: String, appCursor: Boolean, ctrl: Boolean, alt: Boolean, shift: Boolean): String? {
        val mod = 1 + (if (shift) 1 else 0) + (if (alt) 2 else 0) + (if (ctrl) 4 else 0)
        val hasMod = mod > 1
        CURSOR[name]?.let { l ->
            return when {
                hasMod -> "\u001b[1;$mod$l"
                appCursor -> "\u001bO$l"
                else -> "\u001b[$l"
            }
        }
        TILDE[name]?.let { n -> return if (hasMod) "\u001b[$n;$mod~" else "\u001b[$n~" }
        FUNC_SS3[name]?.let { l -> return if (hasMod) "\u001b[1;$mod$l" else "\u001bO$l" }
        FUNC_TILDE[name]?.let { n -> return if (hasMod) "\u001b[$n;$mod~" else "\u001b[$n~" }
        return when (name) {
            "ESC" -> "\u001b"
            "TAB" -> if (shift) "\u001b[Z" else "\t"
            "BKSP" -> (if (alt) "\u001b" else "") + (if (ctrl) "\u0008" else "\u007f")
            "ENTER" -> (if (alt) "\u001b" else "") + "\r"
            else -> null
        }
    }

    fun ctrlChar(c: Char): Char? = when (c) {
        in 'a'..'z' -> (c - 'a' + 1).toChar()
        in 'A'..'Z' -> (c - 'A' + 1).toChar()
        in '@'..'_' -> (c.code - 0x40).toChar()
        ' ' -> 0.toChar()
        '?' -> 0x7f.toChar()
        else -> null
    }

    /** Turns `\e`, `\t`, `\x1b`, `\u001b`, `\\` ... in properties values into real characters. */
    fun unescape(s: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c != '\\' || i + 1 >= s.length) { sb.append(c); i++; continue }
            when (val n = s[i + 1]) {
                'e' -> { sb.append('\u001b'); i += 2 }
                't' -> { sb.append('\t'); i += 2 }
                'r' -> { sb.append('\r'); i += 2 }
                'n' -> { sb.append('\n'); i += 2 }
                's' -> { sb.append(' '); i += 2 }
                '\\' -> { sb.append('\\'); i += 2 }
                'x' -> {
                    val v = s.substring(i + 2).take(2).toIntOrNull(16)
                    if (v != null) { sb.append(v.toChar()); i += 4 } else { sb.append(n); i += 2 }
                }
                'u' -> {
                    val v = s.substring(i + 2).take(4).toIntOrNull(16)
                    if (v != null) { sb.append(v.toChar()); i += 6 } else { sb.append(n); i += 2 }
                }
                else -> { sb.append(n); i += 2 }
            }
        }
        return sb.toString()
    }
}
