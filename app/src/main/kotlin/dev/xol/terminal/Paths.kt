// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Xol Terminal Authors
package dev.xol.terminal

import android.content.Context
import java.io.File

/** All on-device locations. Everything lives in the app's private storage: no root needed. */
class Paths(ctx: Context) {
    val files: File = ctx.filesDir
    val rootfs = File(files, "rootfs")
    /** Bound to /root inside the Ubuntu rootfs. */
    val home = File(files, "home")
    /** `~/.xol` inside Ubuntu: xol.properties, colors.properties, keypad.properties, font.ttf. */
    val xolDir = File(home, ".xol")
    val tmp = File(files, "tmp")
    val cache: File = ctx.cacheDir
    val nativeDir: String = ctx.applicationInfo.nativeLibraryDir
    val proot = File(nativeDir, "libproot.so")
    val loader = File(nativeDir, "libproot-loader.so")
    val installedMarker = File(rootfs, ".xol-installed")

    fun ensureDirs() {
        for (d in listOf(rootfs, home, xolDir, tmp)) d.mkdirs()
    }
}
