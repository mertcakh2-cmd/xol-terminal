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
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.util.zip.GZIPInputStream

/**
 * Downloads an official rootfs (Ubuntu Base, Debian docker rootfs or Arch Linux ARM), verifies its
 * checksum, unpacks it without root and applies the Xol overlay layers for that distro.
 */
object Bootstrap {
    /** Bump when assets/rootfs-overlay changes so existing installs pick up the new scripts. */
    private const val OVERLAY_VERSION = "1.1.0-1"

    fun isInstalled(paths: Paths, d: Distro): Boolean =
        paths.installedMarker(d).isFile && File(paths.rootfs(d), "usr/bin/env").exists()

    fun cpuArch(): String = when (Build.SUPPORTED_ABIS.firstOrNull()) {
        "arm64-v8a" -> "arm64"
        "armeabi-v7a" -> "armhf"
        "x86_64" -> "amd64"
        else -> "arm64"
    }

    /** `repo.mirror=auto` -> ports.ubuntu.com for ARM, archive.ubuntu.com for x86_64. */
    fun ubuntuMirror(cfg: XolConfig): String {
        val m = cfg.xol.str("repo.mirror", "auto")
        if (m != "auto") return m.trimEnd('/')
        return if (cpuArch() == "amd64") "http://archive.ubuntu.com/ubuntu"
        else "http://ports.ubuntu.com/ubuntu-ports"
    }

    private class Source(val url: String, val algo: String, val expected: String, val ext: String, val label: String)

    private fun resolve(d: Distro, cfg: XolConfig): Source {
        val arch = cpuArch()
        val x = cfg.xol
        val src: Source = when (d) {
            Distro.UBUNTU -> {
                val version = x.str("ubuntu.version", "24.04")
                var url = x.str("ubuntu.rootfs.url", "")
                var sha = x.str("ubuntu.rootfs.sha256", "")
                if (url.isEmpty()) {
                    val base = "https://cdimage.ubuntu.com/ubuntu-base/releases/$version/release/"
                    val name = latestTarball(base, version, arch)
                    url = base + name
                    if (sha.isEmpty()) sha = lookupSha(base, name)
                }
                Source(url, "SHA-256", sha, "gz", "Ubuntu $version ($arch)")
            }
            Distro.DEBIAN -> {
                val suite = x.str("debian.suite", "trixie")
                var url = x.str("debian.rootfs.url", "")
                var sha = x.str("debian.rootfs.sha256", "")
                if (url.isEmpty()) {
                    val branch = when (arch) {
                        "arm64" -> "dist-arm64v8"
                        "armhf" -> "dist-arm32v7"
                        else -> "dist-amd64"
                    }
                    url = "https://github.com/debuerreotype/docker-debian-artifacts/raw/$branch/$suite/slim/rootfs.tar.xz"
                    if (sha.isEmpty()) sha = firstToken(url + ".sha256")
                }
                Source(url, "SHA-256", sha, "xz", "Debian $suite ($arch)")
            }
            Distro.ARCH -> {
                var url = x.str("arch.rootfs.url", "")
                var md5 = x.str("arch.rootfs.md5", "")
                if (url.isEmpty()) {
                    val name = when (arch) {
                        "arm64" -> "ArchLinuxARM-aarch64-latest.tar.gz"
                        "armhf" -> "ArchLinuxARM-armv7-latest.tar.gz"
                        else -> throw IOException(
                            "Arch Linux ARM has no x86_64 build. Set arch.rootfs.url in xol.properties to use your own rootfs.")
                    }
                    url = "http://os.archlinuxarm.org/os/$name"
                    if (md5.isEmpty()) md5 = firstToken("$url.md5")
                }
                Source(url, "MD5", md5, "gz", "Arch Linux ARM ($arch)")
            }
        }
        return src
    }

    fun install(ctx: Context, paths: Paths, cfg: XolConfig, d: Distro, progress: (String, Int) -> Unit) {
        paths.ensureDirs()
        progress("Looking up ${d.label}…", 0)
        val src = resolve(d, cfg)

        val archive = File(paths.cache, "rootfs-${d.id}.tar.${src.ext}")
        download(src.url, archive, src.algo, src.expected.ifEmpty { null }) { pct ->
            progress("Downloading ${src.label}… $pct%", pct * 40 / 100)
        }

        progress("Unpacking (no root)…", 40)
        val root = paths.rootfs(d)
        root.deleteRecursively()
        root.mkdirs()
        extract(archive, root, src.ext) { pct -> progress("Unpacking… $pct%", 40 + pct * 50 / 100) }
        archive.delete()

        progress("Applying Xol overlay…", 92)
        applyOverlay(ctx, paths, cfg, d)
        for (n in listOf("tmp", "root", "proc", "sys", "dev", "run", "var/lib/xol")) File(root, n).mkdirs()
        Os.chmod(File(root, "tmp").path, "1777".toInt(8))
        paths.installedMarker(d).writeText("${src.label} ${System.currentTimeMillis()}\n")
        progress("Done", 100)
    }

    /** Re-copies the overlay when the app shipped newer scripts. Cheap no-op otherwise. */
    fun refreshOverlay(ctx: Context, paths: Paths, cfg: XolConfig, d: Distro) {
        val marker = paths.overlayMarker(d)
        if (marker.isFile && marker.readText().trim() == OVERLAY_VERSION) return
        applyOverlay(ctx, paths, cfg, d)
    }

    /** Called before every launch: DNS, tmp dir, and package sources that follow xol.properties. */
    fun prepareRuntime(paths: Paths, cfg: XolConfig, d: Distro) {
        val root = paths.rootfs(d)
        val etc = File(root, "etc")
        etc.mkdirs()
        val dns = cfg.xol.str("dns", "1.1.1.1,8.8.8.8").split(',').map { it.trim() }.filter { it.isNotEmpty() }
        deleteQuietly(File(etc, "resolv.conf"))
        File(etc, "resolv.conf").writeText(dns.joinToString("\n") { "nameserver $it" } + "\n")
        File(root, "tmp").mkdirs()
        paths.tmp.mkdirs()
        writeSources(root, cfg, d)
    }

    private fun writeSources(root: File, cfg: XolConfig, d: Distro) {
        val dir = File(root, "etc/apt/sources.list.d")
        when (d) {
            Distro.UBUNTU -> if (dir.isDirectory) File(dir, "ubuntu.sources").writeText(ubuntuSources(cfg))
            Distro.DEBIAN -> if (dir.isDirectory || File(root, "etc/apt").isDirectory) {
                dir.mkdirs()
                File(dir, "debian.sources").writeText(debianSources(cfg))
                // older suites use a classic sources.list which would double every entry
                File(root, "etc/apt/sources.list").delete()
            }
            Distro.ARCH -> Unit // pacman keeps its own mirrorlist
        }
    }

    private fun ubuntuSources(cfg: XolConfig): String {
        val suite = cfg.xol.str("ubuntu.suite", "noble")
        val comps = cfg.xol.str("repo.components", "main universe restricted multiverse")
        return """
            Types: deb
            URIs: ${ubuntuMirror(cfg)}
            Suites: $suite $suite-updates $suite-backports $suite-security
            Components: $comps
            Signed-By: /usr/share/keyrings/ubuntu-archive-keyring.gpg
        """.trimIndent() + "\n"
    }

    private fun debianSources(cfg: XolConfig): String {
        val suite = cfg.xol.str("debian.suite", "trixie")
        val mirror = cfg.xol.str("debian.mirror", "http://deb.debian.org/debian").trimEnd('/')
        val security = cfg.xol.str("debian.security", "http://deb.debian.org/debian-security").trimEnd('/')
        val comps = cfg.xol.str("debian.components", "main contrib non-free non-free-firmware")
        // plain http on purpose: a fresh Debian rootfs has no CA bundle yet (apt verifies signatures itself)
        return """
            Types: deb
            URIs: $mirror
            Suites: $suite $suite-updates
            Components: $comps
            Signed-By: /usr/share/keyrings/debian-archive-keyring.gpg

            Types: deb
            URIs: $security
            Suites: $suite-security
            Components: $comps
            Signed-By: /usr/share/keyrings/debian-archive-keyring.gpg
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

    /** First whitespace-separated token of a small checksum file, or "" when it can't be fetched. */
    private fun firstToken(url: String): String = try {
        fetchText(url).trim().split(Regex("\\s+")).firstOrNull().orEmpty()
    } catch (ignored: Exception) {
        ""
    }

    private fun lookupSha(base: String, name: String): String = try {
        fetchText(base + "SHA256SUMS").lineSequence()
            .map { it.trim().split(Regex("\\s+")) }
            .firstOrNull { it.size >= 2 && it[1].trimStart('*') == name }?.get(0) ?: ""
    } catch (ignored: Exception) {
        ""
    }

    private fun download(url: String, dest: File, algo: String, expected: String?, onPct: (Int) -> Unit) {
        val c = open(url)
        try {
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode} for $url")
            val total = c.contentLengthLong
            val md = MessageDigest.getInstance(algo)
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
            if (expected != null) {
                val got = md.digest().joinToString("") { "%02x".format(it) }
                if (!got.equals(expected, ignoreCase = true)) {
                    dest.delete()
                    throw IOException("$algo mismatch for ${dest.name}: expected $expected, got $got")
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

    private fun extract(archive: File, root: File, ext: String, onPct: (Int) -> Unit) {
        val rootCanon = root.canonicalPath
        val total = archive.length().coerceAtLeast(1)
        val counting = Counting(archive.inputStream().buffered(256 * 1024))
        var last = -1
        val deferredLinks = ArrayList<Pair<File, String>>()
        val decompressed: InputStream =
            if (ext == "xz") XZCompressorInputStream(counting) else GZIPInputStream(counting, 256 * 1024)
        TarArchiveInputStream(decompressed).use { tar ->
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

    private fun applyOverlay(ctx: Context, paths: Paths, cfg: XolConfig, d: Distro) {
        val root = paths.rootfs(d)
        for (layer in d.overlays) copyOverlay(ctx, "rootfs-overlay/$layer", root, "")
        writeSources(root, cfg, d)
        paths.overlayMarker(d).writeText(OVERLAY_VERSION + "\n")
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
