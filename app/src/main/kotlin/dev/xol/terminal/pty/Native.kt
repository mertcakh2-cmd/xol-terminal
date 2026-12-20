// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Xol Terminal Authors
package dev.xol.terminal.pty

/** JNI bridge to libxolpty (see app/src/main/cpp). */
object Native {
    init {
        System.loadLibrary("xolpty")
    }

    /** Returns `[masterFd, pid]` or null when the process could not be started. */
    @JvmStatic
    external fun spawn(
        cmd: String, cwd: String?, args: Array<String>, env: Array<String>, rows: Int, cols: Int,
    ): IntArray?

    @JvmStatic external fun setSize(fd: Int, rows: Int, cols: Int)
    @JvmStatic external fun waitFor(pid: Int): Int
    @JvmStatic external fun kill(pid: Int, sig: Int)
}
