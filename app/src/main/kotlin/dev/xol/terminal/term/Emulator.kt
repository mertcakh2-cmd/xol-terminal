// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Xol Terminal Authors
package dev.xol.terminal.term

/** One line of the terminal grid. Colors are encoded, see [Emulator.IDX] / [Emulator.RGB]. */
class Row(cols: Int) {
    val ch = IntArray(cols) { 32 }
    val fg = IntArray(cols)
    val bg = IntArray(cols)
    val fl = IntArray(cols)
    var wrapped = false

    val size: Int get() = ch.size

    fun clear(from: Int, to: Int, bgColor: Int) {
        val a = from.coerceAtLeast(0)
        val b = to.coerceAtMost(ch.size)
        for (i in a until b) {
            ch[i] = 32; fg[i] = 0; bg[i] = bgColor; fl[i] = 0
        }
    }

    fun resized(n: Int): Row {
        val r = Row(n)
        val m = minOf(n, ch.size)
        System.arraycopy(ch, 0, r.ch, 0, m)
        System.arraycopy(fg, 0, r.fg, 0, m)
        System.arraycopy(bg, 0, r.bg, 0, m)
        System.arraycopy(fl, 0, r.fl, 0, m)
        r.wrapped = wrapped
        return r
    }
}

/**
 * A compact xterm-compatible terminal emulator: UTF-8, 256 colors and truecolor,
 * scroll regions, alternate screen, DEC line drawing, bracketed paste and the
 * private `OSC 777;xol;<cmd>` channel used by the `xol` shell command.
 *
 * All public methods are synchronized on the instance; the renderer must hold the
 * same lock while reading rows.
 */
class Emulator(
    cols0: Int,
    rows0: Int,
    private val maxScrollback: Int,
    private val cb: Callbacks,
) {
    interface Callbacks {
        fun write(data: ByteArray)
        fun onTitle(title: String)
        fun onBell()
        fun onXol(cmd: String)
        fun onChanged()
    }

    companion object {
        const val IDX = 0x01000000
        const val RGB = 0x02000000

        const val BOLD = 1
        const val DIM = 2
        const val ITALIC = 4
        const val UNDERLINE = 8
        const val BLINK = 16
        const val INVERSE = 32
        const val INVIS = 64
        const val STRIKE = 128
        const val WIDE = 256
        const val WIDECONT = 512

        private const val S_GROUND = 0
        private const val S_ESC = 1
        private const val S_CSI = 2
        private const val S_OSC = 3
        private const val S_STR = 4
        private const val S_CHARSET = 5
        private const val S_HASH = 6
        private const val S_PCT = 7
        private const val S_OSC_ESC = 8
        private const val S_STR_ESC = 9

        private const val MAX_PARAMS = 24

        private const val DEC_GRAPHICS = "◆▒␉␌␍␊°±␤␋┘┐┌└┼⎺⎻─⎼⎽├┤┴┬│≤≥π≠£·"

        fun charWidth(cp: Int): Int {
            if (cp < 0x20 || cp in 0x7f..0x9f) return 0
            if (cp < 0x300) return 1
            if (cp in 0x300..0x36f || cp in 0x200b..0x200f || cp in 0xfe00..0xfe0f ||
                cp in 0x20d0..0x20ff || cp == 0xfeff
            ) return 0
            if (cp in 0x1100..0x115f || cp in 0x2e80..0x303e || cp in 0x3041..0xa4cf ||
                cp in 0xac00..0xd7a3 || cp in 0xf900..0xfaff || cp in 0xfe30..0xfe6f ||
                cp in 0xff00..0xff60 || cp in 0xffe0..0xffe6 || cp in 0x1f300..0x1f64f ||
                cp in 0x1f680..0x1f6ff || cp in 0x1f900..0x1f9ff || cp in 0x20000..0x3fffd
            ) return 2
            return 1
        }
    }

    var cols: Int = cols0.coerceAtLeast(1)
        private set
    var rows: Int = rows0.coerceAtLeast(1)
        private set

    private var screen: Array<Row> = Array(rows) { Row(cols) }
    private var mainBuf: Array<Row>? = null
    private val scrollback = ArrayDeque<Row>()

    var cx = 0; private set
    var cy = 0; private set
    var cursorVisible = true; private set
    var cursorStyle = 1; private set
    var appCursor = false; private set
    var bracketedPaste = false; private set
    var altScreen = false; private set
    var title = ""; private set

    private var penFg = 0
    private var penBg = 0
    private var penFl = 0
    private var scrollTop = 0
    private var scrollBottom = rows - 1
    private var wrapPending = false
    private var autowrap = true
    private var originMode = false
    private var insertMode = false
    private var tabs = BooleanArray(cols)
    private var lastChar = 32

    private var savedCx = 0
    private var savedCy = 0
    private var savedFg = 0
    private var savedBg = 0
    private var savedFl = 0
    private var savedWrap = false

    private val charsets = BooleanArray(4)
    private var gl = 0
    private var charsetTarget = 0

    private var state = S_GROUND
    private val params = IntArray(MAX_PARAMS)
    private var nParams = 0
    private var curParam = -1
    private var csiPrefix = 0.toChar()
    private var csiInter = 0.toChar()
    private val strBuf = StringBuilder()

    private var utf8Need = 0
    private var utf8Cp = 0

    init {
        resetTabs()
    }

    val scrollbackSize: Int get() = synchronized(this) { scrollback.size }

    /** Absolute row access: 0..rows-1 is the live screen, negative indexes reach into history. */
    fun rowAt(a: Int): Row = synchronized(this) {
        if (a >= 0) screen[a.coerceAtMost(rows - 1)]
        else {
            val i = scrollback.size + a
            if (i in 0 until scrollback.size) scrollback[i] else screen[0]
        }
    }

    // ---------------------------------------------------------------- input

    fun feed(buf: ByteArray, len: Int) {
        synchronized(this) {
            for (i in 0 until len) decode(buf[i].toInt() and 0xff)
        }
        cb.onChanged()
    }

    fun feedString(s: String) {
        val b = s.toByteArray(Charsets.UTF_8)
        feed(b, b.size)
    }

    private fun decode(b: Int) {
        if (utf8Need > 0) {
            if (b and 0xc0 == 0x80) {
                utf8Cp = (utf8Cp shl 6) or (b and 0x3f)
                if (--utf8Need == 0) process(utf8Cp)
                return
            }
            utf8Need = 0
            process(0xfffd)
        }
        when {
            b < 0x80 -> process(b)
            b and 0xe0 == 0xc0 -> { utf8Need = 1; utf8Cp = b and 0x1f }
            b and 0xf0 == 0xe0 -> { utf8Need = 2; utf8Cp = b and 0x0f }
            b and 0xf8 == 0xf0 -> { utf8Need = 3; utf8Cp = b and 0x07 }
            else -> { /* stray continuation or C1 byte: ignore */ }
        }
    }

    private fun process(cp: Int) {
        when (state) {
            S_GROUND -> ground(cp)
            S_ESC -> esc(cp)
            S_CSI -> csi(cp)
            S_OSC -> osc(cp)
            S_OSC_ESC -> {
                if (cp == '\\'.code) endOsc() else { state = S_ESC; esc(cp) }
            }
            S_STR -> {
                if (cp == 0x1b) state = S_STR_ESC else if (cp == 7) state = S_GROUND
            }
            S_STR_ESC -> {
                if (cp == '\\'.code) state = S_GROUND else { state = S_ESC; esc(cp) }
            }
            S_CHARSET -> {
                charsets[charsetTarget] = cp == '0'.code
                state = S_GROUND
            }
            S_HASH -> {
                if (cp == '8'.code) fillE()
                state = S_GROUND
            }
            S_PCT -> state = S_GROUND
        }
    }

    private fun ground(cp: Int) {
        when {
            cp == 0x1b -> state = S_ESC
            cp < 0x20 -> control(cp)
            cp == 0x7f -> {}
            else -> printChar(cp)
        }
    }

    private fun control(cp: Int) {
        when (cp) {
            0x07 -> cb.onBell()
            0x08 -> { if (cx > 0) cx--; wrapPending = false }
            0x09 -> { cx = nextTab(cx); wrapPending = false }
            0x0a, 0x0b, 0x0c -> { index(); wrapPending = false }
            0x0d -> { cx = 0; wrapPending = false }
            0x0e -> gl = 1
            0x0f -> gl = 0
        }
    }

    private fun esc(cp: Int) {
        if (cp < 0x20) { control(cp); return }
        state = S_GROUND
        when (cp.toChar()) {
            '[' -> {
                nParams = 0; curParam = -1; csiPrefix = 0.toChar(); csiInter = 0.toChar()
                state = S_CSI
            }
            ']' -> { strBuf.setLength(0); state = S_OSC }
            'P', '_', '^', 'X' -> state = S_STR
            '(' -> { charsetTarget = 0; state = S_CHARSET }
            ')' -> { charsetTarget = 1; state = S_CHARSET }
            '*' -> { charsetTarget = 2; state = S_CHARSET }
            '+' -> { charsetTarget = 3; state = S_CHARSET }
            '#' -> state = S_HASH
            '%' -> state = S_PCT
            '7' -> saveCursor()
            '8' -> restoreCursor()
            'D' -> index()
            'E' -> { cx = 0; index() }
            'M' -> reverseIndex()
            'H' -> if (cx in tabs.indices) tabs[cx] = true
            'c' -> reset()
            else -> {}
        }
    }

    private fun osc(cp: Int) {
        when {
            cp == 7 -> endOsc()
            cp == 0x1b -> state = S_OSC_ESC
            cp < 0x20 -> {}
            strBuf.length < 4096 -> strBuf.appendCodePoint(cp)
        }
    }

    private fun endOsc() {
        state = S_GROUND
        val s = strBuf.toString()
        val i = s.indexOf(';')
        if (i < 0) return
        val ps = s.substring(0, i).toIntOrNull() ?: return
        val rest = s.substring(i + 1)
        when (ps) {
            0, 2 -> { title = rest; cb.onTitle(rest) }
            777 -> if (rest.startsWith("xol;")) cb.onXol(rest.substring(4))
        }
    }

    // ---------------------------------------------------------------- CSI

    private fun pushParam() {
        if (nParams < MAX_PARAMS) params[nParams++] = curParam
        curParam = -1
    }

    private fun csi(cp: Int) {
        when {
            cp in 0x30..0x39 -> curParam = (if (curParam < 0) 0 else curParam) * 10 + (cp - 0x30)
            cp == ';'.code || cp == ':'.code -> pushParam()
            cp in 0x3c..0x3f -> csiPrefix = cp.toChar()
            cp in 0x20..0x2f -> csiInter = cp.toChar()
            cp in 0x40..0x7e -> {
                pushParam()
                state = S_GROUND
                execCsi(cp.toChar())
            }
            cp == 0x1b -> state = S_ESC
            cp < 0x20 -> control(cp)
            else -> state = S_GROUND
        }
    }

    /** Parameter with a default for missing/zero values. */
    private fun p(i: Int, def: Int): Int {
        if (i >= nParams) return def
        val v = params[i]
        return if (v <= 0) def else v
    }

    /** Parameter where 0 is meaningful. */
    private fun raw(i: Int, def: Int): Int {
        if (i >= nParams) return def
        val v = params[i]
        return if (v < 0) def else v
    }

    private fun execCsi(c: Char) {
        if (csiPrefix == '?') {
            when (c) {
                'h' -> privateModes(true)
                'l' -> privateModes(false)
            }
            return
        }
        if (csiPrefix != 0.toChar()) {
            if (csiPrefix == '>' && c == 'c') reply("\u001b[>0;115;0c")
            return
        }
        if (csiInter == ' ' && c == 'q') { cursorStyle = raw(0, 1); return }
        if (csiInter == '!' && c == 'p') { softReset(); return }

        when (c) {
            'A' -> { cy = maxOf(cy - p(0, 1), if (cy >= scrollTop) scrollTop else 0); wrapPending = false }
            'B', 'e' -> { cy = minOf(cy + p(0, 1), if (cy <= scrollBottom) scrollBottom else rows - 1); wrapPending = false }
            'C', 'a' -> { cx = minOf(cx + p(0, 1), cols - 1); wrapPending = false }
            'D' -> { cx = maxOf(cx - p(0, 1), 0); wrapPending = false }
            'E' -> { cy = minOf(cy + p(0, 1), rows - 1); cx = 0; wrapPending = false }
            'F' -> { cy = maxOf(cy - p(0, 1), 0); cx = 0; wrapPending = false }
            'G', '`' -> { cx = (p(0, 1) - 1).coerceIn(0, cols - 1); wrapPending = false }
            'H', 'f' -> setCursor(p(0, 1) - 1, p(1, 1) - 1)
            'd' -> setCursor(p(0, 1) - 1, cx)
            'I' -> { repeat(p(0, 1)) { cx = nextTab(cx) }; wrapPending = false }
            'Z' -> { repeat(p(0, 1)) { cx = prevTab(cx) }; wrapPending = false }
            'J' -> eraseDisplay(raw(0, 0))
            'K' -> eraseLine(raw(0, 0))
            'L' -> if (cy in scrollTop..scrollBottom) scrollDown(p(0, 1), cy, scrollBottom)
            'M' -> if (cy in scrollTop..scrollBottom) scrollUp(p(0, 1), cy, scrollBottom, false)
            '@' -> insertChars(p(0, 1))
            'P' -> deleteChars(p(0, 1))
            'X' -> { screen[cy].clear(cx, cx + p(0, 1), penBg) }
            'S' -> scrollUp(p(0, 1), scrollTop, scrollBottom, true)
            'T' -> scrollDown(p(0, 1), scrollTop, scrollBottom)
            'b' -> repeat(p(0, 1).coerceAtMost(4096)) { printChar(lastChar) }
            'm' -> sgr()
            'r' -> {
                val top = p(0, 1) - 1
                val bot = p(1, rows) - 1
                if (top < bot && bot < rows) { scrollTop = top; scrollBottom = bot; setCursor(0, 0) }
            }
            's' -> saveCursor()
            'u' -> restoreCursor()
            'g' -> when (raw(0, 0)) {
                0 -> if (cx in tabs.indices) tabs[cx] = false
                3 -> tabs.fill(false)
            }
            'h' -> if (raw(0, 0) == 4) insertMode = true
            'l' -> if (raw(0, 0) == 4) insertMode = false
            'n' -> when (raw(0, 0)) {
                5 -> reply("\u001b[0n")
                6 -> {
                    val row = if (originMode) cy - scrollTop else cy
                    reply("\u001b[${row + 1};${cx + 1}R")
                }
            }
            'c' -> reply("\u001b[?1;2c")
            else -> {}
        }
    }

    private fun privateModes(on: Boolean) {
        for (i in 0 until nParams) {
            when (params[i]) {
                1 -> appCursor = on
                6 -> { originMode = on; setCursor(0, 0) }
                7 -> autowrap = on
                25 -> cursorVisible = on
                47, 1047 -> switchAlt(on)
                1048 -> if (on) saveCursor() else restoreCursor()
                1049 -> if (on) { saveCursor(); switchAlt(true) } else { switchAlt(false); restoreCursor() }
                2004 -> bracketedPaste = on
            }
        }
    }

    private fun sgr() {
        if (nParams == 0) { penFg = 0; penBg = 0; penFl = 0; return }
        var i = 0
        while (i < nParams) {
            val v = if (params[i] < 0) 0 else params[i]
            when {
                v == 0 -> { penFg = 0; penBg = 0; penFl = 0 }
                v == 1 -> penFl = penFl or BOLD
                v == 2 -> penFl = penFl or DIM
                v == 3 -> penFl = penFl or ITALIC
                v == 4 || v == 21 -> penFl = penFl or UNDERLINE
                v == 5 || v == 6 -> penFl = penFl or BLINK
                v == 7 -> penFl = penFl or INVERSE
                v == 8 -> penFl = penFl or INVIS
                v == 9 -> penFl = penFl or STRIKE
                v == 22 -> penFl = penFl and (BOLD or DIM).inv()
                v == 23 -> penFl = penFl and ITALIC.inv()
                v == 24 -> penFl = penFl and UNDERLINE.inv()
                v == 25 -> penFl = penFl and BLINK.inv()
                v == 27 -> penFl = penFl and INVERSE.inv()
                v == 28 -> penFl = penFl and INVIS.inv()
                v == 29 -> penFl = penFl and STRIKE.inv()
                v in 30..37 -> penFg = IDX or (v - 30)
                v == 39 -> penFg = 0
                v in 40..47 -> penBg = IDX or (v - 40)
                v == 49 -> penBg = 0
                v in 90..97 -> penFg = IDX or (v - 90 + 8)
                v in 100..107 -> penBg = IDX or (v - 100 + 8)
                v == 38 || v == 48 -> {
                    val mode = if (i + 1 < nParams) params[i + 1] else -1
                    var color = -1
                    if (mode == 5 && i + 2 < nParams) {
                        color = IDX or (params[i + 2].coerceIn(0, 255))
                        i += 2
                    } else if (mode == 2 && i + 4 < nParams) {
                        val r = params[i + 2].coerceIn(0, 255)
                        val g = params[i + 3].coerceIn(0, 255)
                        val b = params[i + 4].coerceIn(0, 255)
                        color = RGB or (r shl 16) or (g shl 8) or b
                        i += 4
                    } else {
                        i = nParams
                    }
                    if (color != -1) { if (v == 38) penFg = color else penBg = color }
                }
            }
            i++
        }
    }

    // ---------------------------------------------------------------- screen ops

    private fun reply(s: String) = cb.write(s.toByteArray(Charsets.UTF_8))

    private fun setCursor(row: Int, col: Int) {
        val top = if (originMode) scrollTop else 0
        val bot = if (originMode) scrollBottom else rows - 1
        cy = (row + top).coerceIn(top, bot)
        cx = col.coerceIn(0, cols - 1)
        wrapPending = false
    }

    private fun saveCursor() {
        savedCx = cx; savedCy = cy; savedFg = penFg; savedBg = penBg; savedFl = penFl; savedWrap = wrapPending
    }

    private fun restoreCursor() {
        cx = savedCx.coerceIn(0, cols - 1)
        cy = savedCy.coerceIn(0, rows - 1)
        penFg = savedFg; penBg = savedBg; penFl = savedFl; wrapPending = savedWrap
    }

    private fun addScrollback(r: Row) {
        if (maxScrollback <= 0) return
        scrollback.addLast(r)
        while (scrollback.size > maxScrollback) scrollback.removeFirst()
    }

    private fun blankRow(): Row = Row(cols).also { it.clear(0, cols, penBg) }

    private fun index() {
        if (cy == scrollBottom) scrollUp(1, scrollTop, scrollBottom, true)
        else if (cy < rows - 1) cy++
    }

    private fun reverseIndex() {
        if (cy == scrollTop) scrollDown(1, scrollTop, scrollBottom)
        else if (cy > 0) cy--
    }

    private fun scrollUp(n: Int, top: Int, bottom: Int, toHistory: Boolean) {
        val count = n.coerceAtMost(bottom - top + 1)
        repeat(count) {
            val removed = screen[top]
            if (toHistory && !altScreen && top == 0) addScrollback(removed)
            System.arraycopy(screen, top + 1, screen, top, bottom - top)
            screen[bottom] = blankRow()
        }
    }

    private fun scrollDown(n: Int, top: Int, bottom: Int) {
        val count = n.coerceAtMost(bottom - top + 1)
        repeat(count) {
            System.arraycopy(screen, top, screen, top + 1, bottom - top)
            screen[top] = blankRow()
        }
    }

    private fun eraseDisplay(mode: Int) {
        when (mode) {
            0 -> {
                screen[cy].clear(cx, cols, penBg)
                for (r in cy + 1 until rows) screen[r] = blankRow()
            }
            1 -> {
                for (r in 0 until cy) screen[r] = blankRow()
                screen[cy].clear(0, cx + 1, penBg)
            }
            2 -> for (r in 0 until rows) screen[r] = blankRow()
            3 -> scrollback.clear()
        }
    }

    private fun eraseLine(mode: Int) {
        when (mode) {
            0 -> screen[cy].clear(cx, cols, penBg)
            1 -> screen[cy].clear(0, cx + 1, penBg)
            2 -> screen[cy].clear(0, cols, penBg)
        }
    }

    private fun insertChars(n: Int) {
        val row = screen[cy]
        val count = n.coerceAtMost(cols - cx)
        if (count <= 0) return
        val move = cols - cx - count
        for (a in arrayOf(row.ch, row.fg, row.bg, row.fl)) System.arraycopy(a, cx, a, cx + count, move)
        row.clear(cx, cx + count, penBg)
    }

    private fun deleteChars(n: Int) {
        val row = screen[cy]
        val count = n.coerceAtMost(cols - cx)
        if (count <= 0) return
        val move = cols - cx - count
        for (a in arrayOf(row.ch, row.fg, row.bg, row.fl)) System.arraycopy(a, cx + count, a, cx, move)
        row.clear(cols - count, cols, penBg)
    }

    private fun fillE() {
        for (r in 0 until rows) {
            val row = screen[r]
            for (c in 0 until cols) { row.ch[c] = 'E'.code; row.fg[c] = 0; row.bg[c] = 0; row.fl[c] = 0 }
        }
    }

    private fun resetTabs() {
        tabs = BooleanArray(cols)
        var i = 8
        while (i < cols) { tabs[i] = true; i += 8 }
    }

    private fun nextTab(from: Int): Int {
        var i = from + 1
        while (i < cols - 1 && !tabs[i]) i++
        return minOf(i, cols - 1)
    }

    private fun prevTab(from: Int): Int {
        var i = from - 1
        while (i > 0 && !tabs[i]) i--
        return maxOf(i, 0)
    }

    private fun switchAlt(on: Boolean) {
        if (on && !altScreen) {
            mainBuf = screen
            screen = Array(rows) { Row(cols) }
            altScreen = true
            scrollTop = 0; scrollBottom = rows - 1
        } else if (!on && altScreen) {
            screen = mainBuf ?: Array(rows) { Row(cols) }
            mainBuf = null
            altScreen = false
            scrollTop = 0; scrollBottom = rows - 1
        }
    }

    private fun printChar(cp0: Int) {
        var cp = cp0
        if (charsets[gl] && cp in 0x60..0x7e) cp = DEC_GRAPHICS[cp - 0x60].code
        val w = charWidth(cp)
        if (w == 0) return
        lastChar = cp
        if (wrapPending) {
            if (autowrap) { screen[cy].wrapped = true; cx = 0; index() }
            wrapPending = false
        }
        if (w == 2 && cx == cols - 1) {
            if (!autowrap) return
            screen[cy].ch[cx] = 32
            screen[cy].wrapped = true
            cx = 0; index()
        }
        if (insertMode) insertChars(w)
        val row = screen[cy]
        row.ch[cx] = cp; row.fg[cx] = penFg; row.bg[cx] = penBg
        row.fl[cx] = penFl or (if (w == 2) WIDE else 0)
        if (w == 2) {
            row.ch[cx + 1] = 0; row.fg[cx + 1] = penFg; row.bg[cx + 1] = penBg
            row.fl[cx + 1] = penFl or WIDECONT
        }
        if (cx + w >= cols) { cx = cols - 1; wrapPending = true } else cx += w
    }

    // ---------------------------------------------------------------- lifecycle

    fun softReset() {
        penFg = 0; penBg = 0; penFl = 0
        scrollTop = 0; scrollBottom = rows - 1
        originMode = false; insertMode = false; autowrap = true
        appCursor = false; cursorVisible = true
        charsets.fill(false); gl = 0
    }

    fun reset() {
        synchronized(this) {
            switchAlt(false)
            softReset()
            screen = Array(rows) { Row(cols) }
            scrollback.clear()
            cx = 0; cy = 0; wrapPending = false
            bracketedPaste = false
            resetTabs()
            state = S_GROUND
        }
        cb.onChanged()
    }

    fun resize(newCols: Int, newRows: Int) {
        synchronized(this) {
            val nc = newCols.coerceAtLeast(1)
            val nr = newRows.coerceAtLeast(1)
            if (nc == cols && nr == rows) return
            val altActive = altScreen
            val main = if (altActive) (mainBuf ?: screen) else screen
            val curRow = if (altActive) 0 else cy
            var dropTop = 0
            var pull = 0
            if (nr < main.size) {
                dropTop = maxOf(0, minOf(main.size - nr, curRow + 1 - nr))
                for (i in 0 until dropTop) addScrollback(main[i])
            } else if (nr > main.size && !altActive) {
                pull = minOf(nr - main.size, scrollback.size)
            }
            val pulled = ArrayList<Row>(pull)
            repeat(pull) { pulled.add(0, scrollback.removeLast()) }
            val newMain = Array(nr) { idx ->
                val src = idx - pull + dropTop
                when {
                    idx < pull -> pulled[idx].resized(nc)
                    src in main.indices -> main[src].resized(nc)
                    else -> Row(nc)
                }
            }
            if (altActive) {
                mainBuf = newMain
                screen = Array(nr) { idx -> if (idx < screen.size) screen[idx].resized(nc) else Row(nc) }
            } else {
                screen = newMain
                cy = (cy - dropTop + pull).coerceIn(0, nr - 1)
            }
            cols = nc; rows = nr
            cx = cx.coerceIn(0, nc - 1)
            cy = cy.coerceIn(0, nr - 1)
            scrollTop = 0; scrollBottom = nr - 1
            wrapPending = false
            resetTabs()
        }
        cb.onChanged()
    }

    /** Extracts text between two absolute cells (inclusive). */
    fun getText(r1: Int, c1: Int, r2: Int, c2: Int): String = synchronized(this) {
        val sb = StringBuilder()
        for (a in r1..r2) {
            val row = rowAt(a)
            val from = if (a == r1) c1 else 0
            val to = if (a == r2) c2 else row.size - 1
            val line = StringBuilder()
            for (c in from.coerceAtLeast(0)..to.coerceAtMost(row.size - 1)) {
                if (row.fl[c] and WIDECONT != 0) continue
                line.appendCodePoint(if (row.ch[c] == 0) 32 else row.ch[c])
            }
            var end = line.length
            while (end > 0 && line[end - 1] == ' ') end--
            sb.append(line, 0, end)
            if (a != r2 && !row.wrapped) sb.append('\n')
        }
        sb.toString()
    }
}
