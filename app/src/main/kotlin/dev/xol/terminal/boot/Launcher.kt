// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Xol Terminal Authors
package dev.xol.terminal.boot

import dev.xol.terminal.Paths
import dev.xol.terminal.config.XolConfig
import java.io.File

/** What to exec on the PTY. */
class LaunchSpec(
    val cmd: String,
    val cwd: String?,
    val args: Array<String>,
    val env: Array<String>,
    /** Text printed into the terminal before the process output (used for the fallback shell). */
    val notice: String? = null,
)

object Launcher {
    private const val GUEST_PATH = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"

    fun spec(paths: Paths, cfg: XolConfig): LaunchSpec {
        val ready = Bootstrap.isInstalled(paths)
        if (!paths.proot.isFile || !ready) return fallback(paths, cfg, ready)

        Bootstrap.prepareRuntime(paths, cfg)
        val x = cfg.xol

        val args = ArrayList<String>()
        args += paths.proot.path
        args += listOf("--kill-on-exit", "--link2symlink", "-0", "-r", paths.rootfs.path)
        args += listOf("-b", "/dev", "-b", "/proc", "-b", "/sys")
        args += listOf("-b", "${File(paths.rootfs, "tmp").path}:/dev/shm")
        args += listOf("-b", "${paths.home.path}:/root")
        if (x.bool("storage.bind", true)) {
            val sd = File("/storage/emulated/0")
            if (sd.isDirectory) args += listOf("-b", "${sd.path}:/sdcard")
        }
        args += "--kernel-release=6.2.0-xol"
        args += listOf("-w", "/root")
        args += x.str("proot.extra_args", "").split(Regex("\\s+")).filter { it.isNotEmpty() }

        // guest environment, set with env -i so no Android variables leak in
        args += listOf("/usr/bin/env", "-i")
        val guest = linkedMapOf(
            "HOME" to "/root",
            "USER" to "root",
            "LOGNAME" to "root",
            "SHELL" to "/bin/bash",
            "TERM" to cfg.term,
            "COLORTERM" to "truecolor",
            "LANG" to "C.UTF-8",
            "PATH" to GUEST_PATH,
            "TMPDIR" to "/tmp",
            "XOL" to "1",
            "XOL_THEME" to cfg.palette.name,
            "XOL_FIRSTBOOT_PACKAGES" to x.str("firstboot.packages", "ca-certificates curl wget nano git less"),
        )
        for ((k, v) in x.map) if (k.startsWith("env.") && k.length > 4) guest[k.substring(4)] = v
        for ((k, v) in guest) args += "$k=$v"
        args += x.str("shell", "/bin/bash --login").split(Regex("\\s+")).filter { it.isNotEmpty() }

        val env = arrayListOf(
            "PROOT_TMP_DIR=${paths.tmp.path}",
            "PROOT_LOADER=${paths.loader.path}",
            "LD_LIBRARY_PATH=${paths.nativeDir}",
            "TMPDIR=${paths.tmp.path}",
            "HOME=${paths.home.path}",
            "PATH=/system/bin:/system/xbin",
        )
        if (x.bool("proot.no_seccomp", false)) env += "PROOT_NO_SECCOMP=1"
        return LaunchSpec(paths.proot.path, paths.home.path, args.toTypedArray(), env.toTypedArray())
    }

    private fun fallback(paths: Paths, cfg: XolConfig, rootfsReady: Boolean): LaunchSpec {
        paths.ensureDirs()
        val why = if (!paths.proot.isFile) {
            "proot is not bundled in this build (libproot.so missing).\r\n" +
                "Run scripts/fetch-proot.sh from the repo, then rebuild the APK."
        } else {
            "Ubuntu is not installed yet."
        }
        val notice = "\u001b[38;2;249;226;175mXol: $why\u001b[0m\r\n" +
            "\u001b[38;2;166;173;200mStarting the plain Android shell instead.\u001b[0m\r\n\r\n"
        val env = arrayOf(
            "HOME=${paths.home.path}",
            "TERM=${cfg.term}",
            "PATH=/system/bin:/system/xbin",
            "TMPDIR=${paths.tmp.path}",
        )
        return LaunchSpec("/system/bin/sh", paths.home.path, arrayOf("sh"), env, notice)
    }
}
