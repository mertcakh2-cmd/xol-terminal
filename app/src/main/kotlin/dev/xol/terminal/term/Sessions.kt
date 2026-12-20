// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Xol Terminal Authors
package dev.xol.terminal.term

import java.util.concurrent.CopyOnWriteArrayList

/** Process-wide session list, so shells survive the activity being recreated. */
object Sessions {
    interface Ui {
        fun onChanged(s: TerminalSession)
        fun onTitle(s: TerminalSession)
        fun onExit(s: TerminalSession)
        fun onBell(s: TerminalSession)
        fun onXol(cmd: String)
    }

    @Volatile var ui: Ui? = null
    val list = CopyOnWriteArrayList<TerminalSession>()
    private var nextId = 1

    fun nextId(): Int = nextId++

    fun add(s: TerminalSession) { list.add(s) }

    fun remove(s: TerminalSession) {
        s.close()
        list.remove(s)
    }

    fun closeAll() {
        for (s in list) s.close()
        list.clear()
    }
}
