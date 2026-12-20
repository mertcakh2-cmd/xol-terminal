// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Xol Terminal Authors
package dev.xol.terminal.config

import java.io.File

/**
 * Minimal `key=value` reader. Unlike java.util.Properties it does NOT process backslash
 * escapes, so values such as `\e[A` reach the app untouched. `#` starts a comment line.
 */
class PropFile(val file: File) {
    val map = LinkedHashMap<String, String>()

    fun load() {
        map.clear()
        if (!file.isFile) return
        try {
            file.forEachLine(Charsets.UTF_8) { line ->
                val t = line.trim()
                if (t.isEmpty() || t.startsWith("#") || t.startsWith("!")) return@forEachLine
                val i = t.indexOf('=')
                if (i <= 0) return@forEachLine
                map[t.substring(0, i).trim()] = t.substring(i + 1).trim()
            }
        } catch (ignored: Exception) {
            // unreadable file: behave as if empty, defaults apply
        }
    }

    fun str(key: String, def: String): String = map[key]?.takeIf { it.isNotEmpty() } ?: def
    fun int(key: String, def: Int): Int = map[key]?.toIntOrNull() ?: def
    fun bool(key: String, def: Boolean): Boolean = when (map[key]?.lowercase()) {
        "true", "yes", "on", "1" -> true
        "false", "no", "off", "0" -> false
        else -> def
    }

    /** Rewrites (or appends) a single key while keeping comments and layout intact. */
    fun set(key: String, value: String) {
        val lines = if (file.isFile) file.readLines(Charsets.UTF_8).toMutableList() else mutableListOf()
        var found = false
        for (i in lines.indices) {
            val t = lines[i].trim()
            if (!t.startsWith("#") && t.substringBefore('=').trim() == key && t.contains('=')) {
                lines[i] = "$key=$value"
                found = true
                break
            }
        }
        if (!found) lines.add("$key=$value")
        file.parentFile?.mkdirs()
        file.writeText(lines.joinToString("\n") + "\n", Charsets.UTF_8)
        map[key] = value
    }
}
