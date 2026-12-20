// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Xol Terminal Authors
package dev.xol.terminal

import android.content.Context
import dev.xol.terminal.boot.Distro
import java.io.File

/** All on-device locations. Everything lives in the app's private storage: no root needed. */
class Paths(ctx: Context) {
    val files: File = ctx.filesDir
    /** Shared by every distro and bound to /root: dotfiles and ~/.xol are the same everywhere. */
    val home = File(files, "home")
    /** `~/.xol`: xol.properties, colors.properties, keypad.properties, font.ttf, themes/, hooks/. */
    val xolDir = File(home, ".xol")
    val tmp = File(files, "tmp")
    val cache: File = ctx.cacheDir
    val nativeDir: String = ctx.applicationInfo.nativeLibraryDir
    val proot = File(nativeDir, "libproot.so")
    val loader = File(nativeDir, "libproot-loader.so")

    fun rootfs(d: Distro) = File(files, d.dirName)
    fun installedMarker(d: Distro) = File(rootfs(d), ".xol-installed")
    fun overlayMarker(d: Distro) = File(rootfs(d), ".xol-overlay")

    fun ensureDirs() {
        for (d in listOf(home, xolDir, tmp)) d.mkdirs()
    }
}
