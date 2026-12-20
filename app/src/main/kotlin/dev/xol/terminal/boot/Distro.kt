// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Xol Terminal Authors
package dev.xol.terminal.boot

/** A Linux distribution the app can run rootless. */
enum class Distro(
    val id: String,
    val label: String,
    /** Folder under the app's files dir; Ubuntu keeps the original "rootfs" so existing installs survive. */
    val dirName: String,
    /** assets/rootfs-overlay/<layer> folders applied in order. */
    val overlays: List<String>,
    /** Desktop environments in the order they are offered; the first one is the default. */
    val desktops: List<Desktop>,
) {
    UBUNTU(
        "ubuntu", "Ubuntu", "rootfs", listOf("common", "apt"),
        listOf(Desktop.XFCE, Desktop.GNOME, Desktop.SWAY),
    ),
    DEBIAN(
        "debian", "Debian", "rootfs-debian", listOf("common", "apt"),
        listOf(Desktop.XFCE, Desktop.GNOME, Desktop.SWAY),
    ),
    ARCH(
        "arch", "Arch Linux", "rootfs-arch", listOf("common"),
        listOf(Desktop.HYPRLAND, Desktop.XFCE, Desktop.GNOME, Desktop.SWAY),
    );

    val defaultDesktop: Desktop get() = desktops.first()

    companion object {
        fun of(id: String): Distro = values().firstOrNull { it.id == id.trim().lowercase() } ?: UBUNTU
    }
}

enum class Desktop(val id: String, val label: String) {
    XFCE("xfce", "XFCE (light, recommended)"),
    GNOME("gnome", "GNOME (heavy, experimental)"),
    SWAY("sway", "Sway (Wayland tiling)"),
    HYPRLAND("hyprland", "Hyprland (falls back to XFCE)");

    companion object {
        fun of(id: String): Desktop? = values().firstOrNull { it.id == id.trim().lowercase() }
    }
}
