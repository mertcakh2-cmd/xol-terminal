# Xol Terminal prompt: Catppuccin-friendly truecolor, falls back to plain on dumb terminals.
if [ -n "${BASH_VERSION:-}" ] && [ "${TERM:-dumb}" != "dumb" ]; then
    _xol_mauve='\[\e[38;2;203;166;247m\]'
    _xol_blue='\[\e[38;2;137;180;250m\]'
    _xol_teal='\[\e[38;2;148;226;213m\]'
    _xol_peach='\[\e[38;2;250;179;135m\]'
    _xol_dim='\[\e[38;2;108;112;134m\]'
    _xol_off='\[\e[0m\]'
    PS1="${_xol_mauve}\u${_xol_dim}@${_xol_blue}${XOL_DISTRO:-xol}${_xol_off} ${_xol_teal}\w${_xol_off}\n${_xol_peach}❯${_xol_off} "
    unset _xol_mauve _xol_blue _xol_teal _xol_peach _xol_dim _xol_off

    # ~/.xol/hooks/session-start.d/*.sh run once per interactive shell
    if [ -z "${XOL_HOOK_DONE:-}" ] && command -v xol >/dev/null 2>&1; then
        export XOL_HOOK_DONE=1
        xol hook run session-start
    fi
fi
export EDITOR="${EDITOR:-nano}"
