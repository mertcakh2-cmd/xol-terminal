// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Xol Terminal Authors
package dev.xol.terminal.boot

import android.content.Context
import android.os.Build
import android.system.Os
import dev.xol.terminal.Paths
import dev.xol.terminal.config.XolConfig
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * Downloads the official ubuntu-base rootfs from cdimage.ubuntu.com, verifies its SHA256,
 * unpacks it without root and applies the files from assets/rootfs-overlay.
 */
object Bootstrap {
    fun isInstalled(paths: Paths): Boolean =
        paths.installedMarker.isFile && File(paths.rootfs, "usr/bin/env").exists()

    fun ubuntuArch(): String = when (Build.SUPPORTED_ABIS.firstOrNull()) {
        "arm64-v8a" -> "arm64"
        "armeabi-v7a" -> "armhf"
        "x86_64" -> "amd64"
        else -> "arm64"
    }

    /** `repo.mirror=auto` -> ports.ubuntu.com for ARM, archive.ubuntu.com for x86_64. */
    fun mirror(cfg: XolConfig): String {
        val m = cfg.xol.str("repo.mirror", "auto")
        if (m != "auto") return m.trimEnd('/')
        return if (ubuntuArch() == "amd64") "http://archive.ubuntu.com/ubuntu"
        else "http://ports.ubuntu.com/ubuntu-ports"
    }

    fun install(ctx: Context, paths: Paths, cfg: XolConfig, progress: (String, Int) -> Unit) {
        paths.ensureDirs()
        val version = cfg.xol.str("ubuntu.version", "24.04")
        val arch = ubuntuArch()

        progress("Looking up Ubuntu $version ($arch)…", 0)
        var url = cfg.xol.str("ubuntu.rootfs.url", "")
        var expectedSha = cfg.xol.str("ubuntu.rootfs.sha256", "")
        if (url.isEmpty()) {
            val base = "https://cdimage.ubuntu.com/ubuntu-base/releases/$version/release/"
            val name = latestTarball(base, version, arch)
            url = base + name
            if (expectedSha.isEmpty()) expectedSha = lookupSha(base, name)
        }

        val archive = File(paths.cache, "ubuntu-base.tar.gz")
        download(url, archive, expectedSha.ifEmpty { null }) { pct ->
            progress("Downloading Ubuntu base… $pct%", pct * 40 / 100)
        }

        progress("Unpacking (no root)…", 40)
        paths.rootfs.deleteRecursively()
        paths.rootfs.mkdirs()
        extract(archive, paths.rootfs) { pct -> progress("Unpacking… $pct%", 40 + pct * 50 / 100) }
        archive.delete()

        progress("Applying Xol overlay…", 92)
        applyOverlay(ctx, paths, cfg)
        for (d in listOf("tmp", "root", "proc", "sys", "dev", "run", "var/lib/xol")) File(paths.rootfs, d).mkdirs()
        Os.chmod(File(paths.rootfs, "tmp").path, "1777".toInt(8))
        paths.installedMarker.writeText("$version $arch ${System.currentTimeMillis()}\n")
        progress("Done", 100)
    }

    /** Called before every launch: DNS, tmp dir, and sources that follow xol.properties. */
    fun prepareRuntime(paths: Paths, cfg: XolConfig) {
        val etc = File(paths.rootfs, "etc")
        etc.mkdirs()
        val dns = cfg.xol.str("dns", "1.1.1.1,8.8.8.8").split(',').map { it.trim() }.filter { it.isNotEmpty() }
        File(etc, "resolv.conf").writeText(dns.joinToString("\n") { "nameserver $it" } + "\n")
        File(paths.rootfs, "tmp").mkdirs()
        paths.tmp.mkdirs()
        val sources = File(etc, "apt/sources.list.d/ubuntu.sources")
        if (sources.parentFile?.isDirectory == true) {
            sources.writeText(renderSources(cfg))
        }
    }

    private fun renderSources(cfg: XolConfig): String {
        val suite = cfg.xol.str("ubuntu.suite", "noble")
        val comps = cfg.xol.str("repo.components", "main universe restricted multiverse")
        return """
            Types: deb
            URIs: ${mirror(cfg)}
            Suites: $suite $suite-updates $suite-backports $suite-security
            Components: $comps
            Signed-By: /usr/share/keyrings/ubuntu-archive-keyring.gpg
        """.trimIndent() + "\n"
    }

    // ------------------------------------------------------------------ network

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 30_000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "XolTerminal/1.0")
        return c
    }

    private fun fetchText(url: String): String {
        val c = open(url)
        try {
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode} for $url")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    private fun latestTarball(base: String, version: String, arch: String): String {
        val html = fetchText(base)
        val re = Regex("ubuntu-base-" + Regex.escape(version) + "(\\.\\d+)?-base-" + arch + "\\.tar\\.gz")
        return re.findAll(html).map { it.value }.distinct()
            .maxByOrNull { Regex("\\.(\\d+)-base").find(it)?.groupValues?.get(1)?.toIntOrNull() ?: 0 }
            ?: throw IOException("No ubuntu-base $version $arch tarball listed at $base")
    }

    private fun lookupSha(base: String, name: String): String = try {
        fetchText(base + "SHA256SUMS").lineSequence()
            .map { it.trim().split(Regex("\\s+")) }
            .firstOrNull { it.size >= 2 && it[1].trimStart('*') == name }?.get(0) ?: ""
    } catch (ignored: Exception) {
        ""
    }

    private fun download(url: String, dest: File, sha256: String?, onPct: (Int) -> Unit) {
        val c = open(url)
        try {
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode} for $url")
            val total = c.contentLengthLong
            val md = MessageDigest.getInstance("SHA-256")
            dest.parentFile?.mkdirs()
            var done = 0L
            var last = -1
            c.inputStream.use { input ->
                dest.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        md.update(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pct = (done * 100 / total).toInt()
                            if (pct != last) { last = pct; onPct(pct) }
                        }
                    }
                }
            }
            if (sha256 != null) {
                val got = md.digest().joinToString("") { "%02x".format(it) }
                if (!got.equals(sha256, ignoreCase = true)) {
                    dest.delete()
                    throw IOException("SHA256 mismatch for ${dest.name}: expected $sha256, got $got")
                }
            }
        } finally {
            c.disconnect()
        }
    }

    // ------------------------------------------------------------------ unpacking

    private class Counting(i: InputStream) : FilterInputStream(i) {
        var count = 0L
        override fun read(): Int = super.read().also { if (it >= 0) count++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also { if (it > 0) count += it }
    }

    private fun extract(archive: File, root: File, onPct: (Int) -> Unit) {
        val rootCanon = root.canonicalPath
        val total = archive.length().coerceAtLeast(1)
        val counting = Counting(archive.inputStream().buffered(256 * 1024))
        var last = -1
        val deferredLinks = ArrayList<Pair<File, String>>()
        TarArchiveInputStream(GZIPInputStream(counting, 256 * 1024)).use { tar ->
            while (true) {
                val e = tar.nextEntry ?: break
                val rel = e.name.removePrefix("./").trimStart('/')
                if (rel.isEmpty() || rel == ".") continue
                val target = File(root, rel)
                // path traversal guard: never write outside the rootfs
                val parentCanon = (target.parentFile ?: root).canonicalPath
                if (parentCanon != rootCanon && !parentCanon.startsWith("$rootCanon/")) continue

                when {
                    e.isDirectory -> {
                        target.mkdirs()
                        Os.chmod(target.path, (e.mode and "777".toInt(8)) or "700".toInt(8))
                    }
                    e.isSymbolicLink -> {
                        target.parentFile?.mkdirs()
                        deleteQuietly(target)
                        Os.symlink(e.linkName, target.path)
                    }
                    e.isLink -> deferredLinks.add(target to e.linkName.removePrefix("./").trimStart('/'))
                    e.isFile -> {
                        target.parentFile?.mkdirs()
                        deleteQuietly(target)
                        target.outputStream().use { out -> tar.copyTo(out, 64 * 1024) }
                        Os.chmod(target.path, (e.mode and "777".toInt(8)) or "600".toInt(8))
                    }
                    else -> { /* device nodes, fifos: proot provides /dev */ }
                }
                val pct = (counting.count * 100 / total).toInt()
                if (pct != last) { last = pct; onPct(pct) }
            }
        }
        // hard links become copies (proot is run with --link2symlink anyway)
        for ((link, src) in deferredLinks) {
            val from = File(root, src)
            if (from.isFile) {
                link.parentFile?.mkdirs()
                deleteQuietly(link)
                from.copyTo(link, overwrite = true)
            }
        }
    }

    private fun deleteQuietly(f: File) {
        try { Os.remove(f.path) } catch (ignored: Exception) { f.delete() }
    }

    // ------------------------------------------------------------------ overlay

    private fun applyOverlay(ctx: Context, paths: Paths, cfg: XolConfig) {
        copyOverlay(ctx, "rootfs-overlay", paths.rootfs, "")
        File(paths.rootfs, "etc/apt/sources.list.d/ubuntu.sources").also {
            it.parentFile?.mkdirs()
            it.writeText(renderSources(cfg))
        }
    }

    private fun copyOverlay(ctx: Context, assetDir: String, destRoot: File, rel: String) {
        val am = ctx.assets
        val here = if (rel.isEmpty()) assetDir else "$assetDir/$rel"
        for (n in am.list(here) ?: return) {
            val childRel = if (rel.isEmpty()) n else "$rel/$n"
            val sub = "$assetDir/$childRel"
            val out = File(destRoot, childRel)
            if ((am.list(sub) ?: emptyArray()).isNotEmpty()) {
                out.mkdirs()
                copyOverlay(ctx, assetDir, destRoot, childRel)
            } else {
                out.parentFile?.mkdirs()
                deleteQuietly(out)
                am.open(sub).use { i -> out.outputStream().use { o -> i.copyTo(o) } }
                val exec = childRel.startsWith("usr/local/bin/") || childRel.endsWith(".sh")
                Os.chmod(out.path, if (exec) "755".toInt(8) else "644".toInt(8))
            }
        }
    }
}
