// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Xol Terminal Authors
package dev.xol.terminal.term

import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import dev.xol.terminal.boot.LaunchSpec
import dev.xol.terminal.pty.Native
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** One shell on one PTY, with its own emulator and reader thread. */
class TerminalSession(
    val id: Int,
    private val spec: LaunchSpec,
    cols: Int,
    rows: Int,
    scrollback: Int,
) : Emulator.Callbacks {
    @Volatile var title: String = "bash"
    @Volatile var exitCode: Int? = null
    /** Short prefix shown on the tab, e.g. "arch·" or "desk·". */
    var tag: String = ""

    val emu = Emulator(cols, rows, scrollback, this)

    private var pfd: ParcelFileDescriptor? = null
    private var output: FileOutputStream? = null
    private var pid = -1
    private var fd = -1
    private val writer = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val dirty = AtomicBoolean(false)

    fun start() {
        spec.notice?.let { emu.feedString(it) }
        val r = Native.spawn(spec.cmd, spec.cwd, spec.args, spec.env, emu.rows, emu.cols)
        if (r == null) {
            exitCode = -1
            emu.feedString("\u001b[31mXol: could not start ${spec.cmd}\u001b[0m\r\n")
            return
        }
        fd = r[0]; pid = r[1]
        val p = ParcelFileDescriptor.adoptFd(fd)
        pfd = p
        output = FileOutputStream(p.fileDescriptor)
        val input = FileInputStream(p.fileDescriptor)
        Thread({
            val buf = ByteArray(8192)
            try {
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    emu.feed(buf, n)
                }
            } catch (ignored: IOException) {
                // EIO is the normal end of a pty when the child exits
            }
            val code = Native.waitFor(pid)
            exitCode = code
            emu.feedString("\r\n\u001b[38;2;166;173;200m[process exited with code $code - press Enter to close]\u001b[0m\r\n")
            try { p.close() } catch (ignored: IOException) {}
            Sessions.ui?.onExit(this)
        }, "xol-session-$id").start()
    }

    override fun write(data: ByteArray) {
        val out = output ?: return
        writer.execute {
            try {
                out.write(data)
                out.flush()
            } catch (ignored: IOException) {
            }
        }
    }

    fun write(s: String) = write(s.toByteArray(Charsets.UTF_8))

    fun resize(cols: Int, rows: Int) {
        if (cols == emu.cols && rows == emu.rows) return
        emu.resize(cols, rows)
        if (fd >= 0 && exitCode == null) Native.setSize(fd, rows, cols)
    }

    fun close() {
        if (pid > 0 && exitCode == null) {
            Native.kill(pid, 1)   // SIGHUP
            Thread {
                try { Thread.sleep(800) } catch (ignored: InterruptedException) {}
                if (exitCode == null) Native.kill(pid, 9)
            }.start()
        }
        writer.shutdown()
    }

    // ---- Emulator.Callbacks (reader thread) ----
    override fun onTitle(title: String) {
        this.title = title.ifEmpty { "bash" }
        main.post { Sessions.ui?.onTitle(this) }
    }

    override fun onBell() {
        main.post { Sessions.ui?.onBell(this) }
    }

    override fun onXol(cmd: String) {
        main.post { Sessions.ui?.onXol(cmd) }
    }

    override fun onChanged() {
        if (dirty.compareAndSet(false, true)) {
            main.postDelayed({
                dirty.set(false)
                Sessions.ui?.onChanged(this)
            }, 16)
        }
    }
}
