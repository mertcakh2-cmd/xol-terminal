<p align="center">
  <img src="docs/logo-wordmark.png" alt="xol" width="520">
</p>

<p align="center">
  <b>A rootless Ubuntu terminal for Android.</b><br>
  Catppuccin Mocha and Nova themes · real Ubuntu ports packages · everything configurable from <code>~/.xol</code>
</p>

<p align="center">
  <a href="LICENSE">Apache-2.0</a> · Kotlin · C / C++ · Go · Python · Shell
</p>

---

## What it is

Xol Terminal runs a real **Ubuntu 24.04 (noble)** userland on your phone **without root**. The first launch
downloads the official `ubuntu-base` image from `cdimage.ubuntu.com`, verifies its SHA256 and unpacks it into the
app's private storage. After that `apt` works against the real Ubuntu repositories, which for ARM is the
**ports** archive (`ports.ubuntu.com/ubuntu-ports`).

| Piece | Language | Where |
|---|---|---|
| Terminal emulator (xterm, 256 + truecolor, alt screen, scrollback) and UI | Kotlin | `app/src/main/kotlin` |
| PTY / process spawning | C + C++ (JNI) | `app/src/main/cpp` |
| Package browser and verified `.deb` fetcher (`xolpkg`) | Go | `tools/xolpkg` |
| In-Ubuntu helpers (`xol`, first-boot setup, prompt) | Shell | `app/src/main/assets/rootfs-overlay` |
| Logo / icon generator, config validator | Python | `tools/` |

## Customize it: the `.xol` folder

On first launch the app creates `~/.xol` (inside Ubuntu; it is `/root/.xol`). Edit the files with `nano`, then run
`xol reload`. Nothing needs a rebuild.

```
~/.xol/
├── xol.properties      font size, cursor, scrollback, shell, Ubuntu mirror, DNS, proot options
├── colors.properties   theme=mocha | nova | custom, and every color of every theme
├── keypad.properties   the extra-keys bar: rows, labels, custom keys that send any escape sequence
└── font.ttf            any monospace TTF; replace the file, then xol reload
```

```sh
xol theme nova        # Catppuccin Mocha is the default
xol size 16
xol edit keypad
```

Example custom key in `keypad.properties`:

```properties
row.2=- / | ~ CLEAR QUIT KEYBOARD
key.CLEAR.label=clr
key.CLEAR.send=\x0c
key.QUIT.label=:q
key.QUIT.send=\e:q!\r
```

Check your files any time with `python3 tools/xolcfg.py ~/.xol`.

## Distros and desktops

Menu → **New session…** opens Ubuntu, Debian or Arch Linux ARM (each is downloaded on first use,
rootless, via proot). Menu → **Default distro…** picks what the **+** button opens.
Home (`~/.xol`, dotfiles) is shared between all of them.

Menu → **Desktop…** starts a desktop inside the app (VNC + noVNC in a WebView on `127.0.0.1`):

| Distro | Choices | Default |
|---|---|---|
| Ubuntu | XFCE, GNOME, Sway | XFCE |
| Debian | XFCE, GNOME, Sway | XFCE |
| Arch | Hyprland, XFCE, GNOME, Sway | Hyprland, falls back to XFCE |

Chromium is installed with the desktop and has internet through the phone (`chromium` runs with the
flags proot needs). On Ubuntu it comes from the `xtradeb/apps` PPA because Ubuntu's own package is a snap.
Inside any distro: `xol desktop`, `xol-desktop start xfce`, `xol-desktop theme list`.

## Themes, hooks and libs

- **Terminal themes:** mocha, nova plus macchiato, tokyonight, dracula, gruvbox, nord, onedark,
  solarized. Menu → **Theme…**, or `xol theme <name>`. Drop your own `*.properties` into `~/.xol/themes/`.
- **Desktop themes:** `desktop.theme=mocha|nova|greybird|adwaita-dark` (Papirus icons, wallpaper included).
- **Hooks:** scripts in `~/.xol/hooks/<event>.d/*.sh` run on `session-start`, `theme-change`,
  `desktop-start` and `first-boot-done`. See `~/.xol/hooks/README.md`. `xol hook list`.
- **Libs:** `xol-lib list` / `xol-lib install build python go rust node gl net media` (or `all`),
  mapped to the right packages for apt and pacman.

## Packages

Inside the app it is plain Ubuntu:

```sh
apt update
apt install python3 golang gcc g++ git
```

The mirror comes from `repo.mirror` in `xol.properties` (`auto` = ports.ubuntu.com on ARM, archive.ubuntu.com on
x86_64). `xolpkg` reads the same indexes without apt: `xolpkg search ripgrep`, `xolpkg show ripgrep`,
`xolpkg get ripgrep`. It checks SHA256 and size but not the Release signature, so use apt for signed installs.

## Build

You need JDK 17, the Android SDK (platform 34, build-tools 34, NDK 26.1, CMake 3.22), Go 1.21+ and Python 3.

```sh
bash scripts/build-tools.sh     # builds xolpkg (arm64) into the Ubuntu overlay
bash scripts/fetch-proot.sh     # fetches proot + loader + talloc into jniLibs (needs network)
./gradlew assembleDebug         # app/build/outputs/apk/debug/app-debug.apk
```

GitHub Actions does all three on every push and uploads the APK as an artifact (`.github/workflows/build.yml`).

**Why `fetch-proot.sh`?** The rootless runtime is [proot](https://github.com/proot-me/proot) (GPL-2.0). It is a
separate program, so it is fetched at build time and kept out of this repository. If you build without it, the app
still starts and falls back to the plain Android shell with instructions on how to fix it.

**Why `targetSdk 28`?** Like Termux, the app executes programs it unpacked into its own storage, which newer target
SDKs forbid. This means the app is for sideloading (GitHub releases, F-Droid style), not Google Play.

## Publish to GitHub from Termux

```sh
pkg install -y git gh
cd xol-terminal
bash scripts/publish.sh
```

The script installs `git` and `gh` if missing, runs `gh auth login` (browser flow), sets a git identity, commits,
creates the repository with `gh repo create ... --push` and prints the URL. Re-running it pushes new commits.
Use `REPO=name VISIBILITY=private bash scripts/publish.sh` to change the defaults.

## Status and limits

- Built for **arm64** phones, Android 7.0+ (API 24).
- The native code, `xolpkg`, the shell helpers and the Python tools are tested on a Linux host. The Kotlin app and the
  proot/Ubuntu bootstrap have **not been run on a device yet**: expect to fix small things on the first build.
- proot is slower than native for heavy syscall workloads and cannot do everything a real root can (no real
  `mount`, no kernel modules, `/proc` is partial). It is the price of not needing root.
- Selecting text: long-press and drag, release to copy. Pinch to zoom. Volume-down acts as Ctrl by default.

Known limits of the new features (not tested on a real device when written):

- Hyprland needs GPU/DRM access that proot does not give; it runs on software rendering and
  usually fails, in which case `xol-desktop` falls back to XFCE after about 25 s.
- GNOME over VNC is heavy and experimental. XFCE is the recommended choice.
- The Wayland desktops (Sway, Hyprland) use wayvnc without a password, bound to loopback only,
  so other apps on the same phone could connect. X11 desktops use a random per-launch password.
- Arch Linux ARM has no x86_64 build. The Debian/Arch download URLs can be overridden in `xol.properties`.

## License

Apache License 2.0, see [LICENSE](LICENSE) and [NOTICE](NOTICE). Third-party components keep their own licenses.
