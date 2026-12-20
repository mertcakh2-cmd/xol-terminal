#!/data/data/com.termux/files/usr/bin/bash
# Publish this repo to GitHub from Termux using the `git` and `gh` packages.
#
#   bash scripts/publish.sh                 # creates <you>/xol-terminal (public)
#   REPO=my-name VISIBILITY=private bash scripts/publish.sh
#
# Re-running is safe: it commits any new changes and pushes them.
set -euo pipefail

REPO="${REPO:-xol-terminal}"
VISIBILITY="${VISIBILITY:-public}"          # public | private
BRANCH="${BRANCH:-main}"
DESCRIPTION="${DESCRIPTION:-Rootless Ubuntu terminal for Android: Catppuccin Mocha + Nova themes, editable ~/.xol config, real Ubuntu ports packages. Apache-2.0.}"

cd "$(dirname "$0")/.."

say() { printf '\033[38;2;137;180;250m==>\033[0m %s\n' "$*"; }
die() { printf '\033[38;2;243;139;168merror:\033[0m %s\n' "$*" >&2; exit 1; }

# 1. tools -------------------------------------------------------------------
if ! command -v git >/dev/null 2>&1 || ! command -v gh >/dev/null 2>&1; then
    say "Installing git and gh (pkg)"
    command -v pkg >/dev/null 2>&1 || die "pkg not found: run this inside Termux"
    pkg update -y
    pkg install -y git gh
fi

# 2. GitHub login ------------------------------------------------------------
if ! gh auth status >/dev/null 2>&1; then
    say "Logging in to GitHub (choose HTTPS, then 'Login with a web browser')"
    gh auth login --hostname github.com --git-protocol https --web
fi
gh auth setup-git >/dev/null 2>&1 || true
OWNER="$(gh api user --jq .login)"
say "Signed in as $OWNER"

# 3. git identity ------------------------------------------------------------
if [ -z "$(git config --global user.name || true)" ]; then
    git config --global user.name "$OWNER"
fi
if [ -z "$(git config --global user.email || true)" ]; then
    ID="$(gh api user --jq .id)"
    git config --global user.email "${ID}+${OWNER}@users.noreply.github.com"
fi

# 4. local repository --------------------------------------------------------
if [ ! -d .git ]; then
    say "Initialising git repository"
    git init -b "$BRANCH"
fi
git add -A
if ! git diff --cached --quiet; then
    git commit -m "Xol Terminal: rootless Ubuntu terminal for Android" \
               -m "Kotlin app, C/C++ PTY core, Go package tool, shell + Python helpers. Apache-2.0."
else
    say "Nothing new to commit"
fi

# 5. create the GitHub repo and push -----------------------------------------
if gh repo view "$OWNER/$REPO" >/dev/null 2>&1; then
    say "Repo $OWNER/$REPO exists, pushing"
    git remote get-url origin >/dev/null 2>&1 || git remote add origin "https://github.com/$OWNER/$REPO.git"
    git push -u origin "$BRANCH"
else
    say "Creating $VISIBILITY repo $OWNER/$REPO"
    gh repo create "$OWNER/$REPO" "--$VISIBILITY" --description "$DESCRIPTION" --source=. --remote=origin --push
fi

gh repo edit "$OWNER/$REPO" --add-topic android --add-topic terminal --add-topic ubuntu \
    --add-topic proot --add-topic catppuccin --add-topic kotlin >/dev/null 2>&1 || true

say "Published: https://github.com/$OWNER/$REPO"
say "GitHub Actions will now build the APK (Actions tab -> latest run -> Artifacts)."
