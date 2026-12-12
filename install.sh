#!/usr/bin/env bash
# Installs the maven-tools CLI and links its agent skill (maven-pom-resolve) into the skills
# directory of every coding agent found on this machine: Claude Code, Codex, Cursor, Gemini CLI,
# GitHub Copilot, OpenCode, Windsurf, Goose and Amp.
#
#   curl -fsSL https://raw.githubusercontent.com/andreygrigoriev/maven-tools/main/install.sh | bash
#   curl -fsSL .../install.sh | bash -s -- --agent codex --agent cursor
#
# Run from a checkout, an extracted release or the Homebrew package, it links the skill that
# sits next to it instead of downloading a release.
#
# Options:
#   --agent ID     link the skill for this agent only; repeatable. IDs: claude, codex, cursor,
#                  gemini, copilot, opencode, windsurf, goose, amp, agents (~/.agents/skills)
#   --all-agents   link the skill for every agent above, installed or not
#   --version V    release to download, such as 0.2.0 (default: the latest release)
#   --bin-dir DIR  where to link the maven-tools command (default: ~/.local/bin)
#   --force        replace an existing skill folder that isn't a link
#   --uninstall    remove the skill links, the command link and the downloaded releases
#   -h, --help     show this help
set -euo pipefail

REPO="andreygrigoriev/maven-tools"
SKILL="maven-pom-resolve"
DATA_DIR="${XDG_DATA_HOME:-$HOME/.local/share}/maven-tools"
BIN_DIR="$HOME/.local/bin"
VERSION=""
FORCE=false
UNINSTALL=false
ALL_AGENTS=false
AGENTS=()

ALL_IDS=(claude codex cursor gemini copilot opencode windsurf goose amp agents)

# agent id -> its user-level skills directory
skills_dir() {
  case "$1" in
    claude) echo "$HOME/.claude/skills" ;;
    codex | agents) echo "$HOME/.agents/skills" ;;
    cursor) echo "$HOME/.cursor/skills" ;;
    gemini) echo "$HOME/.gemini/skills" ;;
    copilot) echo "$HOME/.copilot/skills" ;;
    opencode) echo "$HOME/.config/opencode/skills" ;;
    windsurf) echo "$HOME/.codeium/windsurf/skills" ;;
    goose) echo "$HOME/.config/goose/skills" ;;
    amp) echo "$HOME/.config/agents/skills" ;;
    *) return 1 ;;
  esac
}

# agent id -> a directory whose presence means the agent is installed
agent_home() {
  case "$1" in
    claude) echo "$HOME/.claude" ;;
    codex) echo "${CODEX_HOME:-$HOME/.codex}" ;;
    cursor) echo "$HOME/.cursor" ;;
    gemini) echo "$HOME/.gemini" ;;
    copilot) echo "$HOME/.copilot" ;;
    opencode) echo "$HOME/.config/opencode" ;;
    windsurf) echo "$HOME/.codeium/windsurf" ;;
    goose) echo "$HOME/.config/goose" ;;
    amp) echo "$HOME/.config/amp" ;;
    agents) echo "$HOME/.agents" ;;
  esac
}

usage() { sed -n '2,/^set -euo/p' "${BASH_SOURCE[0]}" | sed -e '$d' -e 's/^# \{0,1\}//'; }
say() { printf '%s\n' "$*"; }
die() { printf 'install.sh: %s\n' "$*" >&2; exit 1; }

while [[ $# -gt 0 ]]; do
  case "$1" in
    --agent) [[ $# -ge 2 ]] || die "--agent needs a value"
      skills_dir "$2" >/dev/null || die "unknown agent '$2' (known: ${ALL_IDS[*]})"
      AGENTS+=("$2"); shift 2 ;;
    --all-agents) ALL_AGENTS=true; shift ;;
    --version) [[ $# -ge 2 ]] || die "--version needs a value"; VERSION="${2#v}"; shift 2 ;;
    --bin-dir) [[ $# -ge 2 ]] || die "--bin-dir needs a value"; BIN_DIR="$2"; shift 2 ;;
    --force) FORCE=true; shift ;;
    --uninstall) UNINSTALL=true; shift ;;
    -h | --help) usage 2>/dev/null || say "see https://github.com/$REPO#install"; exit 0 ;;
    *) die "unknown option '$1' (try --help)" ;;
  esac
done

if $ALL_AGENTS; then
  AGENTS=("${ALL_IDS[@]}")
elif [[ ${#AGENTS[@]} -eq 0 ]]; then
  for id in "${ALL_IDS[@]}"; do
    [[ -d "$(agent_home "$id")" ]] && AGENTS+=("$id")
  done
  # no agent found: the shared location that Codex and several other agents read
  [[ ${#AGENTS[@]} -eq 0 ]] && AGENTS=(agents)
fi

# Skill directories, without duplicates (codex and agents share one).
TARGETS=()
for id in "${AGENTS[@]}"; do
  dir="$(skills_dir "$id")"
  [[ " ${TARGETS[*]-} " == *" $dir "* ]] || TARGETS+=("$dir")
done

if $UNINSTALL; then
  for id in "${ALL_IDS[@]}"; do
    link="$(skills_dir "$id")/$SKILL"
    if [[ -L "$link" ]]; then rm "$link" && say "removed $link"; fi
  done
  if [[ -L "$BIN_DIR/maven-tools" && "$(readlink "$BIN_DIR/maven-tools")" == "$DATA_DIR"/* ]]; then
    rm "$BIN_DIR/maven-tools" && say "removed $BIN_DIR/maven-tools"
  fi
  if [[ -d "$DATA_DIR" ]]; then rm -rf "$DATA_DIR" && say "removed $DATA_DIR"; fi
  exit 0
fi

# A skill next to this script: a checkout, an extracted release, or the Homebrew package
# (bin/maven-tools-install-skill with share/maven-tools/skills beside it).
local_skill=""
src="${BASH_SOURCE[0]:-}"
if [[ -n "$src" && -f "$src" ]]; then
  # logical paths: under Homebrew, share/maven-tools is a link that brew upgrade moves along
  here="$(cd "$(dirname "$src")" && pwd)"
  for candidate in "$here/skills/$SKILL" "$here/../share/maven-tools/skills/$SKILL"; do
    if [[ -f "$candidate/SKILL.md" ]]; then
      local_skill="$(cd "$candidate" && pwd)"
      break
    fi
  done
fi

sha256() {
  if command -v shasum >/dev/null 2>&1; then shasum -a 256 "$1" | cut -d' ' -f1
  elif command -v sha256sum >/dev/null 2>&1; then sha256sum "$1" | cut -d' ' -f1
  else die "need shasum or sha256sum to verify the download"; fi
}

download_release() {
  command -v curl >/dev/null 2>&1 || die "need curl"
  command -v tar >/dev/null 2>&1 || die "need tar"
  local os arch
  case "$(uname -s)" in
    Darwin) os=macos ;; Linux) os=linux ;;
    MINGW* | MSYS* | CYGWIN*) die "on Windows, use install.ps1 in PowerShell: irm https://raw.githubusercontent.com/$REPO/main/install.ps1 | iex" ;;
    *) die "no prebuilt binary for $(uname -s); build from source: https://github.com/$REPO#build-from-source" ;;
  esac
  case "$(uname -m)" in
    arm64 | aarch64) arch=arm64 ;; x86_64 | amd64) arch=x86_64 ;;
    *) die "no prebuilt binary for $(uname -m)" ;;
  esac
  if [[ -z "$VERSION" ]]; then
    local latest
    latest="$(curl -fsSLI -o /dev/null -w '%{url_effective}' "https://github.com/$REPO/releases/latest")" \
      || die "could not look up the latest release"
    VERSION="${latest##*/v}"
    [[ "$VERSION" =~ ^[0-9][0-9A-Za-z.+-]*$ ]] || die "could not read the latest release from $latest"
  fi
  local name="maven-tools-$VERSION-$os-$arch"
  local url="https://github.com/$REPO/releases/download/v$VERSION/$name.tar.gz"
  tmp="$(mktemp -d)"
  trap 'rm -rf "$tmp"' EXIT
  say "downloading $name"
  curl -fsSL -o "$tmp/$name.tar.gz" "$url" || die "download failed: $url"
  curl -fsSL -o "$tmp/$name.tar.gz.sha256" "$url.sha256" || die "download failed: $url.sha256"
  [[ "$(sha256 "$tmp/$name.tar.gz")" == "$(cut -d' ' -f1 "$tmp/$name.tar.gz.sha256")" ]] \
    || die "checksum mismatch for $name.tar.gz"
  tar -xzf "$tmp/$name.tar.gz" -C "$tmp"
  mkdir -p "$DATA_DIR"
  rm -rf "${DATA_DIR:?}/$VERSION"
  mv "$tmp/$name" "$DATA_DIR/$VERSION"
  ln -sfn "$VERSION" "$DATA_DIR/current"
}

if [[ -n "$local_skill" ]]; then
  skill_src="$local_skill"
else
  download_release
  skill_src="$DATA_DIR/current/skills/$SKILL"
  mkdir -p "$BIN_DIR"
  ln -sfn "$DATA_DIR/current/maven-tools" "$BIN_DIR/maven-tools"
  say "installed maven-tools $VERSION: $BIN_DIR/maven-tools"
  case ":$PATH:" in
    *":$BIN_DIR:"*) ;;
    *) say "note: $BIN_DIR is not on PATH; the skill finds the binary anyway, but add it to use maven-tools from a shell" ;;
  esac
fi

for dir in "${TARGETS[@]}"; do
  link="$dir/$SKILL"
  if [[ -e "$link" && ! -L "$link" ]] && ! $FORCE; then
    say "skipped $link: a folder that isn't a link is already there (use --force to replace it)"
    continue
  fi
  mkdir -p "$dir"
  rm -rf "$link"
  ln -s "$skill_src" "$link"
  say "linked $link"
done

say "done. Ask your agent, for example: \"Add Caffeine to this project at the latest version.\""
