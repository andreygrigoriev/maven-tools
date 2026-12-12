#!/usr/bin/env bash
# Runs the maven-tools CLI: the native executable when available, else the jar.
# Lookup order:
#   1. $MAVEN_TOOLS_BIN
#   2. `maven-tools` on PATH (Homebrew, install.sh)
#   3. the folder this skill was shipped in: a checkout's cli/target build, or a release
#      (an extracted archive, or a download by install.sh or by this script)
#   4. ~/.local/share/maven-tools/current, where install.sh and this script put downloads
#   5. the CLI jar of a checkout, with java on PATH
#   6. otherwise, download the latest release for this OS and CPU from GitHub, verify its
#      SHA-256 checksum and use it from then on. Set MAVEN_TOOLS_NO_DOWNLOAD=1 to prevent this.
# On Windows (Git Bash), the download goes through install.ps1 into %LOCALAPPDATA%\maven-tools.
# `--which` prints the executable that would run; `--update` downloads the latest release.
# Adds a default --cache-dir (~/.cache/maven-tools) to resolve commands unless one is given.
set -euo pipefail

REPO="andreygrigoriev/maven-tools"
script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
repo_home="${MAVEN_TOOLS_HOME:-$(cd "$script_dir/../../.." 2>/dev/null && pwd -P)}"
data_dir="${XDG_DATA_HOME:-$HOME/.local/share}/maven-tools"
exe=""
case "$(uname -s)" in
  MINGW* | MSYS* | CYGWIN*) # Git Bash on Windows: install.ps1's location and maven-tools.exe
    exe=.exe
    [[ -n "${LOCALAPPDATA:-}" ]] && data_dir="$(cygpath -u "$LOCALAPPDATA")/maven-tools" ;;
esac

find_cmd() {
  cmd=()
  if [[ -n "${MAVEN_TOOLS_BIN:-}" && -x "${MAVEN_TOOLS_BIN}" ]]; then
    cmd=("$MAVEN_TOOLS_BIN")
  elif command -v maven-tools >/dev/null 2>&1; then
    cmd=("$(command -v maven-tools)")
  elif [[ -x "$repo_home/cli/target/maven-tools$exe" ]]; then
    cmd=("$repo_home/cli/target/maven-tools$exe")
  elif [[ -f "$repo_home/maven-tools$exe" && -x "$repo_home/maven-tools$exe" ]]; then
    cmd=("$repo_home/maven-tools$exe")
  elif [[ -x "$data_dir/current/maven-tools$exe" ]]; then
    cmd=("$data_dir/current/maven-tools$exe")
  else
    local jar
    jar="$(ls "$repo_home"/cli/target/maven-tools-cli-*.jar 2>/dev/null | grep -v original- | head -1 || true)"
    if [[ -n "$jar" ]] && command -v java >/dev/null 2>&1; then
      cmd=(java -jar "$jar")
    fi
  fi
}

sha256() {
  if command -v shasum >/dev/null 2>&1; then shasum -a 256 "$1" | cut -d' ' -f1
  elif command -v sha256sum >/dev/null 2>&1; then sha256sum "$1" | cut -d' ' -f1
  else return 1; fi
}

# On Windows, install.ps1 downloads and unpacks the release (zip, junctions).
download_windows() {
  local ps="powershell.exe -NoProfile -ExecutionPolicy Bypass"
  echo "maven-tools: downloading the latest release from github.com/$REPO (one time)" >&2
  if [[ -f "$repo_home/install.ps1" ]]; then
    $ps -File "$(cygpath -w "$repo_home/install.ps1")" -BinaryOnly -NoPath >/dev/null
  else
    $ps -Command "& ([scriptblock]::Create((irm https://raw.githubusercontent.com/$REPO/main/install.ps1))) -BinaryOnly -NoPath" >/dev/null
  fi
}

# Downloads the latest release into $data_dir/<version> and points $data_dir/current at it.
download() {
  [[ -n "$exe" ]] && { download_windows; return; }
  local os arch latest version name url
  command -v curl >/dev/null 2>&1 && command -v tar >/dev/null 2>&1 || return 1
  case "$(uname -s)" in Darwin) os=macos ;; Linux) os=linux ;; *) return 1 ;; esac
  case "$(uname -m)" in arm64 | aarch64) arch=arm64 ;; x86_64 | amd64) arch=x86_64 ;; *) return 1 ;; esac
  latest="$(curl -fsSLI -o /dev/null -w '%{url_effective}' "https://github.com/$REPO/releases/latest")" || return 1
  version="${latest##*/v}"
  [[ "$version" =~ ^[0-9][0-9A-Za-z.+-]*$ ]] || return 1
  name="maven-tools-$version-$os-$arch"
  url="https://github.com/$REPO/releases/download/v$version/$name.tar.gz"
  tmp="$(mktemp -d)"
  trap 'rm -rf "$tmp"' EXIT
  echo "maven-tools: downloading $name from github.com/$REPO (one time)" >&2
  curl -fsSL -o "$tmp/a.tar.gz" "$url" && curl -fsSL -o "$tmp/a.sha256" "$url.sha256" || return 1
  if [[ "$(sha256 "$tmp/a.tar.gz")" != "$(cut -d' ' -f1 "$tmp/a.sha256")" ]]; then
    echo "maven-tools: checksum mismatch for $name.tar.gz, not installing it" >&2
    return 1
  fi
  tar -xzf "$tmp/a.tar.gz" -C "$tmp" && mkdir -p "$data_dir" || return 1
  rm -rf "${data_dir:?}/$version"
  mv "$tmp/$name" "$data_dir/$version" && ln -sfn "$version" "$data_dir/current"
}

if [[ "${1:-}" == "--update" ]]; then
  download && echo "maven-tools: installed the latest release in $data_dir" >&2
  exit $?
fi

find_cmd
if [[ ${#cmd[@]} -eq 0 && "${MAVEN_TOOLS_NO_DOWNLOAD:-}" != 1 ]]; then
  download || echo "maven-tools: download failed" >&2
  find_cmd
fi

if [[ ${#cmd[@]} -eq 0 ]]; then
  cat >&2 <<MSG
maven-tools executable not found. Install it with one of:
  brew install andreygrigoriev/tap/maven-tools                                       # macOS, Linux
  curl -fsSL https://raw.githubusercontent.com/$REPO/main/install.sh | bash          # macOS, Linux
  irm https://raw.githubusercontent.com/$REPO/main/install.ps1 | iex                 # Windows PowerShell
or build it from a checkout of https://github.com/$REPO:
  ./mvnw -pl cli -am -Pnative-cli package -DskipTests   # native, needs GraalVM 25.0.2+
  ./mvnw -pl cli -am package -DskipTests                 # jar, any JDK 25
then put cli/target/maven-tools on PATH, or set MAVEN_TOOLS_BIN / MAVEN_TOOLS_HOME.
MSG
  exit 127
fi

if [[ "${1:-}" == "--which" ]]; then
  printf '%s\n' "${cmd[*]}"
  exit 0
fi

args=("$@")
[[ ${#args[@]} -gt 0 ]] || exec "${cmd[@]}"
has_cache=false
for arg in "${args[@]}"; do [[ "$arg" == "--cache-dir" ]] && has_cache=true; done
if ! $has_cache && [[ -z "${MAVEN_TOOLS_CACHE_DIR:-}" && ${#args[@]} -gt 0 && "${args[0]}" == resolve* ]]; then
  args=("${args[0]}" --cache-dir "$HOME/.cache/maven-tools" "${args[@]:1}")
fi
exec "${cmd[@]}" "${args[@]}"
