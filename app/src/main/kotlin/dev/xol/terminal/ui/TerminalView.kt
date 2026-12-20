// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Xol Terminal Authors
package dev.xol.terminal.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.GestureDetector
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import dev.xol.terminal.config.XolConfig
import dev.xol.terminal.term.Emulator
import dev.xol.terminal.term.Keys
import dev.xol.terminal.term.TerminalSession
import kotlin.math.ceil

/** Renders one [TerminalSession] and turns touch / keyboard input into terminal input. */
class TerminalView(context: Context) : View(context) {
    var session: TerminalSession? = null
        set(value) {
            field = value
            scrollOffset = 0
            clearSelection()
            updateGrid()
            invalidate()
        }

    /** One-shot virtual modifiers driven by the extra-keys bar. */
    var ctrl = false
    var alt = false
    var onModifiersChanged: (() -> Unit)? = null
    var onTap: (() -> Unit)? = null

    private lateinit var cfg: XolConfig
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val fill = Paint()
    private var sizePx = 0f
    private var cellW = 1f
    private var cellH = 1f
    private var baseline = 0f
    private var scrollOffset = 0
    private var scrollAccum = 0f
    private var cursorOn = true
    private val handler = Handler(Looper.getMainLooper())

    private var selecting = false
    private var selR1 = 0; private var selC1 = 0; private var selR2 = 0; private var selC2 = 0
    private var hasSel = false

    private val blink = object : Runnable {
        override fun run() {
            cursorOn = !cursorOn
            invalidate()
            if (cfg.cursorBlink) handler.postDelayed(this, 530)
        }
    }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            clearSelection()
            requestFocus()
            onTap?.invoke()
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (selecting || scaling.isInProgress) return false
            scrollAccum += dy
            val lines = (scrollAccum / cellH).toInt()
            if (lines == 0) return true
            scrollAccum -= lines * cellH
            val s = session ?: return true
            if (s.emu.altScreen) {
                val key = if (lines > 0) "DOWN" else "UP"
                repeat(kotlin.math.abs(lines)) { sendNamed(key) }
            } else {
                scrollOffset = (scrollOffset - lines).coerceIn(0, s.emu.scrollbackSize)
                invalidate()
            }
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            val s = session ?: return
            selecting = true
            hasSel = true
            selR1 = rowAt(e.y); selC1 = colAt(e.x)
            selR2 = selR1; selC2 = selC1
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            invalidate()
        }
    })

    private val scaling = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            sizePx = (sizePx * d.scaleFactor).coerceIn(8f * resources.displayMetrics.scaledDensity, 48f * resources.displayMetrics.scaledDensity)
            measureFont()
            updateGrid()
            invalidate()
            return true
        }
    })

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    fun applyConfig(c: XolConfig) {
        cfg = c
        sizePx = c.fontSize * resources.displayMetrics.scaledDensity
        paint.typeface = c.typeface
        measureFont()
        handler.removeCallbacks(blink)
        cursorOn = true
        if (c.cursorBlink) handler.postDelayed(blink, 530)
        updateGrid()
        invalidate()
    }

    private fun measureFont() {
        paint.textSize = sizePx
        cellW = paint.measureText("M").coerceAtLeast(1f)
        val fm = paint.fontMetrics
        cellH = ceil(fm.descent - fm.ascent).coerceAtLeast(1f)
        baseline = -fm.ascent
    }

    private fun updateGrid() {
        val s = session ?: return
        if (width <= 0 || height <= 0) return
        s.resize((width / cellW).toInt().coerceAtLeast(2), (height / cellH).toInt().coerceAtLeast(1))
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        updateGrid()
    }

    val gridCols: Int get() = (width / cellW).toInt().coerceAtLeast(2)
    val gridRows: Int get() = (height / cellH).toInt().coerceAtLeast(1)

    fun resetScroll() {
        scrollOffset = 0
        invalidate()
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(blink)
        super.onDetachedFromWindow()
    }

    // ------------------------------------------------------------------ drawing

    private fun resolve(code: Int, default: Int, isFg: Boolean, bold: Boolean): Int {
        val pal = cfg.palette
        return when (code ushr 24) {
            1 -> {
                var i = code and 0xff
                if (isFg && bold && cfg.boldBright && i < 8) i += 8
                pal.table[i]
            }
            2 -> 0xff000000.toInt() or (code and 0xffffff)
            else -> default
        }
    }

    private fun inSelection(a: Int, c: Int): Boolean {
        if (!hasSel) return false
        var r1 = selR1; var c1 = selC1; var r2 = selR2; var c2 = selC2
        if (r1 > r2 || (r1 == r2 && c1 > c2)) { r1 = selR2; c1 = selC2; r2 = selR1; c2 = selC1 }
        if (a < r1 || a > r2) return false
        if (a == r1 && c < c1) return false
        if (a == r2 && c > c2) return false
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val pal = cfg.palette
        canvas.drawColor(pal.bg)
        val s = session ?: return
        val emu = s.emu
        synchronized(emu) {
            val rows = emu.rows
            val cols = emu.cols
            val chars = CharArray(2)
            for (y in 0 until rows) {
                val a = y - scrollOffset
                val row = emu.rowAt(a)
                val top = y * cellH
                val limit = minOf(cols, row.size)
                for (x in 0 until limit) {
                    val fl = row.fl[x]
                    var fg = row.fg[x]
                    var bg = row.bg[x]
                    val bold = fl and Emulator.BOLD != 0
                    var fgc = resolve(fg, pal.fg, true, bold)
                    var bgc = resolve(bg, pal.bg, false, false)
                    if (fl and Emulator.INVERSE != 0) { val t = fgc; fgc = bgc; bgc = t }
                    val sel = inSelection(a, x)
                    if (sel) { bgc = pal.selBg; fgc = pal.selFg }
                    val left = x * cellW
                    if (bgc != pal.bg) {
                        fill.color = bgc
                        val w = if (fl and Emulator.WIDE != 0) cellW * 2 else cellW
                        canvas.drawRect(left, top, left + w, top + cellH, fill)
                    }
                    val cp = row.ch[x]
                    if (cp == 32 || cp == 0 || fl and Emulator.INVIS != 0) {
                        // nothing to draw, but underline/strike below still apply
                    } else {
                        paint.color = fgc
                        paint.isFakeBoldText = bold
                        paint.textSkewX = if (fl and Emulator.ITALIC != 0) -0.2f else 0f
                        paint.alpha = if (fl and Emulator.DIM != 0) 150 else 255
                        val n = Character.toChars(cp, chars, 0)
                        canvas.drawText(chars, 0, n, left, top + baseline, paint)
                        paint.alpha = 255
                    }
                    if (fl and Emulator.UNDERLINE != 0) {
                        fill.color = fgc
                        canvas.drawRect(left, top + cellH - 2f, left + cellW, top + cellH - 1f, fill)
                    }
                    if (fl and Emulator.STRIKE != 0) {
                        fill.color = fgc
                        canvas.drawRect(left, top + cellH / 2, left + cellW, top + cellH / 2 + 1f, fill)
                    }
                }
            }
            if (scrollOffset == 0 && emu.cursorVisible && (cursorOn || !cfg.cursorBlink)) drawCursor(canvas, emu)
        }
    }

    private fun drawCursor(canvas: Canvas, emu: Emulator) {
        val pal = cfg.palette
        val left = emu.cx * cellW
        val top = emu.cy * cellH
        fill.color = pal.cursor
        val style = when (cfg.cursorStyle) {
            "bar" -> 3
            "underline" -> 4
            else -> if (emu.cursorStyle in 3..4) emu.cursorStyle else 1
        }
        if (!hasFocus()) {
            fill.style = Paint.Style.STROKE
            fill.strokeWidth = 2f
            canvas.drawRect(left + 1, top + 1, left + cellW - 1, top + cellH - 1, fill)
            fill.style = Paint.Style.FILL
            return
        }
        when (style) {
            3, 6 -> canvas.drawRect(left, top, left + 3f, top + cellH, fill)
            4, 5 -> canvas.drawRect(left, top + cellH - 3f, left + cellW, top + cellH, fill)
            else -> {
                canvas.drawRect(left, top, left + cellW, top + cellH, fill)
                val row = emu.rowAt(emu.cy)
                val cp = if (emu.cx < row.size) row.ch[emu.cx] else 32
                if (cp > 32) {
                    paint.color = pal.bg
                    paint.isFakeBoldText = false
                    val tmp = CharArray(2)
                    val n = Character.toChars(cp, tmp, 0)
                    canvas.drawText(tmp, 0, n, left, top + baseline, paint)
                }
            }
        }
    }

    // ------------------------------------------------------------------ touch + selection

    private fun rowAt(y: Float): Int = (y / cellH).toInt().coerceIn(0, gridRows - 1) - scrollOffset
    private fun colAt(x: Float): Int = (x / cellW).toInt().coerceIn(0, gridCols - 1)

    fun clearSelection() {
        selecting = false
        hasSel = false
        invalidate()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaling.onTouchEvent(e)
        if (selecting) {
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> { selR2 = rowAt(e.y); selC2 = colAt(e.x); invalidate() }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    selecting = false
                    copySelection()
                }
            }
            return true
        }
        gestures.onTouchEvent(e)
        return true
    }

    private fun copySelection() {
        val s = session ?: return
        var r1 = selR1; var c1 = selC1; var r2 = selR2; var c2 = selC2
        if (r1 > r2 || (r1 == r2 && c1 > c2)) { r1 = selR2; c1 = selC2; r2 = selR1; c2 = selC1 }
        val text = s.emu.getText(r1, c1, r2, c2)
        if (text.isNotEmpty()) {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("xol", text))
            Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
        }
        clearSelection()
    }

    fun paste() {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString() ?: return
        val s = session ?: return
        val t = text.replace("\r\n", "\n").replace('\n', '\r')
        s.write(if (s.emu.bracketedPaste) "\u001b[200~$t\u001b[201~" else t)
    }

    fun showKeyboard() {
        requestFocus()
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
    }

    fun toggleKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.toggleSoftInput(0, 0)
    }

    // ------------------------------------------------------------------ input

    private fun consumeModifiers() {
        if (ctrl || alt) {
            ctrl = false; alt = false
            onModifiersChanged?.invoke()
        }
    }

    /** Sends typed text, applying one-shot Ctrl/Alt. */
    fun sendText(text: String, extraCtrl: Boolean = false, extraAlt: Boolean = false) {
        val s = session ?: return
        if (text.isEmpty()) return
        scrollOffset = 0
        var out = text
        val useCtrl = ctrl || extraCtrl
        val useAlt = alt || extraAlt
        if (useCtrl && text.length == 1) Keys.ctrlChar(text[0])?.let { out = it.toString() }
        if (useAlt) out = "\u001b$out"
        consumeModifiers()
        s.write(out)
    }

    /** Sends text exactly as given (keypad `send=` values). */
    fun sendRaw(text: String) {
        val s = session ?: return
        scrollOffset = 0
        consumeModifiers()
        s.write(text)
    }

    fun sendNamed(name: String, shift: Boolean = false, hwCtrl: Boolean = false, hwAlt: Boolean = false) {
        val s = session ?: return
        val seq = Keys.encode(name, s.emu.appCursor, ctrl || hwCtrl, alt || hwAlt, shift) ?: return
        scrollOffset = 0
        consumeModifiers()
        s.write(seq)
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        return object : BaseInputConnection(this, true) {
            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
                editable?.clear()
                sendText(text.toString())
                return true
            }

            override fun finishComposingText(): Boolean {
                val t = editable?.toString().orEmpty()
                editable?.clear()
                sendText(t)
                return true
            }

            override fun deleteSurroundingText(before: Int, after: Int): Boolean {
                repeat(before.coerceAtLeast(1)) { sendNamed("BKSP") }
                editable?.clear()
                return true
            }
        }
    }

    override fun onKeyDown(keyCode: Int, e: KeyEvent): Boolean {
        val s = session ?: return super.onKeyDown(keyCode, e)
        if (s.exitCode != null && (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)) {
            closeSession?.invoke(s)
            return true
        }
        when (keyCode) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_APP_SWITCH, KeyEvent.KEYCODE_POWER ->
                return super.onKeyDown(keyCode, e)
            KeyEvent.KEYCODE_VOLUME_DOWN -> return volume(cfg.xol.str("volume.down", "CTRL"))
            KeyEvent.KEYCODE_VOLUME_UP -> return volume(cfg.xol.str("volume.up", "NONE"))
            KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT, KeyEvent.KEYCODE_CTRL_LEFT,
            KeyEvent.KEYCODE_CTRL_RIGHT, KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT,
            KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT, KeyEvent.KEYCODE_CAPS_LOCK -> return true
        }
        val name = Keys.nameForKeyCode(keyCode)
        if (name != null) {
            sendNamed(name, e.isShiftPressed, e.isCtrlPressed, e.isAltPressed)
            return true
        }
        val metaNoCtrl = e.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_MASK).inv()
        val uc = e.getUnicodeChar(metaNoCtrl)
        if (uc == 0 || uc and KeyCharacterMap.COMBINING_ACCENT != 0) return super.onKeyDown(keyCode, e)
        sendText(String(Character.toChars(uc)), e.isCtrlPressed, e.isAltPressed)
        return true
    }

    private fun volume(action: String): Boolean {
        when (action.uppercase()) {
            "CTRL" -> { ctrl = !ctrl; onModifiersChanged?.invoke() }
            "ALT" -> { alt = !alt; onModifiersChanged?.invoke() }
            "ESC" -> sendNamed("ESC")
            "TAB" -> sendNamed("TAB")
            else -> return false
        }
        return true
    }

    var closeSession: ((TerminalSession) -> Unit)? = null
}
