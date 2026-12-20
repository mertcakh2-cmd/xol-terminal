# ~/.xol/hooks

Drop shell scripts here and Xol runs them on events. A script must end in `.sh`; files are run in
alphabetical order with bash. Remove or rename a script (for example to `.sh.off`) to disable it.

| Folder              | Runs when                                   | Arguments        |
|---------------------|---------------------------------------------|------------------|
| `session-start.d/`  | every interactive shell starts              |                  |
| `theme-change.d/`   | `xol theme <name>` switches the theme       | theme name       |
| `desktop-start.d/`  | `xol-desktop start` finished starting       | desktop name     |
| `desktop-stop.d/`   | the desktop stopped                         |                  |
| `first-boot-done.d/`| first-run package setup completed           |                  |

Environment inside a hook: `XOL_EVENT`, `XOL_DISTRO` (ubuntu, debian or arch), plus your normal `$HOME`.

Create the folder for an event yourself, for example `mkdir -p ~/.xol/hooks/desktop-stop.d`.
Run an event by hand with `xol hook run theme-change dracula`; list installed hooks with `xol hook list`.
The `*.sample` files are examples: copy one to a name ending in `.sh` to enable it.
