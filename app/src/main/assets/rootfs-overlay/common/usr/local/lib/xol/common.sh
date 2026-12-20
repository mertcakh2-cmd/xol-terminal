# Shared helpers for the Xol shell tools. Source it: . /usr/local/lib/xol/common.sh
# Works on Ubuntu, Debian and Arch Linux (ARM).

c_mauve=$'\033[38;2;203;166;247m'; c_blue=$'\033[38;2;137;180;250m'; c_green=$'\033[38;2;166;227;161m'
c_red=$'\033[38;2;243;139;168m'; c_yellow=$'\033[38;2;249;226;175m'; c_dim=$'\033[38;2;108;112;134m'; c_off=$'\033[0m'

say()  { printf '%s==>%s %s\n' "$c_blue" "$c_off" "$*"; }
warn() { printf '%swarning:%s %s\n' "$c_yellow" "$c_off" "$*" >&2; }
die()  { printf '%serror:%s %s\n' "$c_red" "$c_off" "$*" >&2; exit 1; }

# ubuntu | debian | arch | unknown
xol_distro() {
    local id="" like=""
    if [ -r /etc/os-release ]; then
        # shellcheck disable=SC1091
        id="$(. /etc/os-release; echo "${ID:-}")"
        like="$(. /etc/os-release; echo "${ID_LIKE:-}")"
    fi
    case "$id" in
        ubuntu) echo ubuntu ;;
        debian) echo debian ;;
        arch|archarm|manjaro|endeavouros) echo arch ;;
        *)
            case "$like" in
                *ubuntu*) echo ubuntu ;;
                *debian*) echo debian ;;
                *arch*) echo arch ;;
                *) echo unknown ;;
            esac ;;
    esac
}

pm_update() {
    case "$(xol_distro)" in
        arch) pacman -Sy --noconfirm ;;
        *) apt-get update ;;
    esac
}

pm_install() {
    case "$(xol_distro)" in
        arch) pacman -S --needed --noconfirm "$@" ;;
        *) DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends "$@" ;;
    esac
}

# Install each package on its own so one missing name does not abort the whole list.
pm_install_each() {
    local p failed=0
    for p in "$@"; do
        pm_install "$p" >/dev/null 2>&1 || { warn "could not install $p"; failed=1; }
    done
    return $failed
}

# Arch Linux ARM under proot: pacman's disk-space check and sandbox cannot work, so switch them off.
arch_prepare_pacman() {
    [ "$(xol_distro)" = arch ] || return 0
    local conf=/etc/pacman.conf
    sed -i 's/^CheckSpace/#CheckSpace/' "$conf"
    grep -q '^DisableSandbox' "$conf" || sed -i '/^\[options\]/a DisableSandbox' "$conf"
    grep -q '^ParallelDownloads' "$conf" || sed -i '/^\[options\]/a ParallelDownloads = 5' "$conf"
    if [ ! -d /etc/pacman.d/gnupg ] || [ -z "$(ls -A /etc/pacman.d/gnupg 2>/dev/null)" ]; then
        pacman-key --init && pacman-key --populate archlinuxarm
    fi
}

hook_run() { # event [args...]
    local ev="$1" dir="$HOME/.xol/hooks/$1.d" f
    shift
    [ -d "$dir" ] || return 0
    for f in "$dir"/*.sh; do
        [ -f "$f" ] || continue
        XOL_EVENT="$ev" XOL_DISTRO="$(xol_distro)" bash "$f" "$@" || warn "hook $(basename "$f") failed"
    done
}
