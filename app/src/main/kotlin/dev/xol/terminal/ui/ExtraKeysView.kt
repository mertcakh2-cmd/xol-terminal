// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Xol Terminal Authors
package dev.xol.terminal.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.widget.LinearLayout
import android.widget.TextView
import dev.xol.terminal.config.KeySpec
import dev.xol.terminal.config.XolConfig

/** The configurable key bar under the terminal; layout comes from keypad.properties. */
class ExtraKeysView(context: Context, private val onKey: (KeySpec) -> Unit) : LinearLayout(context) {
    private val handler = Handler(Looper.getMainLooper())
    private val buttons = HashMap<String, TextView>()
    private var cfg: XolConfig? = null

    init { orientation = VERTICAL }

    fun rebuild(c: XolConfig) {
        cfg = c
        removeAllViews()
        buttons.clear()
        val pal = c.palette
        setBackgroundColor(pal.surface)
        val dp = resources.displayMetrics.density
        for (row in c.keypadRows()) {
            val line = LinearLayout(context).apply {
                orientation = HORIZONTAL
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, (40 * dp).toInt())
            }
            for (spec in row) line.addView(button(spec, c, dp))
            addView(line)
        }
        visibility = if (c.showExtraKeys) VISIBLE else GONE
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun button(spec: KeySpec, c: XolConfig, dp: Float): TextView {
        val pal = c.palette
        val tv = TextView(context).apply {
            text = spec.label
            gravity = Gravity.CENTER
            textSize = 14f
            typeface = Typeface.create(c.typeface, Typeface.BOLD)
            setTextColor(pal.fg)
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                setMargins((2 * dp).toInt(), (2 * dp).toInt(), (2 * dp).toInt(), (2 * dp).toInt())
            }
            background = shape(pal.keyBg, dp)
        }
        val repeater = object : Runnable {
            override fun run() {
                onKey(spec)
                handler.postDelayed(this, 60)
            }
        }
        tv.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.background = shape(pal.keyBgActive, dp)
                    v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                    onKey(spec)
                    if (spec.repeat) handler.postDelayed(repeater, 400)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(repeater)
                    restyle(spec.name, tv)
                }
            }
            true
        }
        buttons[spec.name] = tv
        return tv
    }

    private var ctrlOn = false
    private var altOn = false

    fun setModifiers(ctrl: Boolean, alt: Boolean) {
        ctrlOn = ctrl; altOn = alt
        buttons["CTRL"]?.let { restyle("CTRL", it) }
        buttons["ALT"]?.let { restyle("ALT", it) }
    }

    private fun restyle(name: String, tv: TextView) {
        val c = cfg ?: return
        val dp = resources.displayMetrics.density
        val active = (name == "CTRL" && ctrlOn) || (name == "ALT" && altOn)
        tv.background = shape(if (active) c.palette.keyBgActive else c.palette.keyBg, dp)
    }

    private fun shape(color: Int, dp: Float) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = 6 * dp
    }
}
