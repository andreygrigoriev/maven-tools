#!/usr/bin/env bash
# Runs the maven-tools POM resolver: the native executable when available, else the jar.
# Lookup order: $MAVEN_TOOLS_BIN, `maven-tools` on PATH, a maven-tools checkout
# ($MAVEN_TOOLS_HOME, or the repository this skill lives in), then the CLI jar.
# Adds a default --cache-dir (~/.cache/maven-tools) unless one is given or set.
set -euo pipefail

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
repo_home="${MAVEN_TOOLS_HOME:-$(cd "$script_dir/../../.." 2>/dev/null && pwd)}"

cmd=()
if [[ -n "${MAVEN_TOOLS_BIN:-}" && -x "${MAVEN_TOOLS_BIN}" ]]; then
  cmd=("$MAVEN_TOOLS_BIN")
elif command -v maven-tools >/dev/null 2>&1; then
  cmd=("$(command -v maven-tools)")
elif [[ -x "$repo_home/cli/target/maven-tools" ]]; then
  cmd=("$repo_home/cli/target/maven-tools")
else
  jar="$(ls "$repo_home"/cli/target/maven-tools-cli-*.jar 2>/dev/null | grep -v original- | head -1 || true)"
  if [[ -n "$jar" ]] && command -v java >/dev/null 2>&1; then
    cmd=(java -jar "$jar")
  fi
fi

if [[ ${#cmd[@]} -eq 0 ]]; then
  cat >&2 <<MSG
maven-tools executable not found. Install it with Homebrew (macOS, Linux):
  brew install andreygrigoriev/tap/maven-tools
or build it from a checkout of https://github.com/andreygrigoriev/maven-tools:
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
has_cache=false
for arg in "${args[@]}"; do [[ "$arg" == "--cache-dir" ]] && has_cache=true; done
if ! $has_cache && [[ -z "${MAVEN_TOOLS_CACHE_DIR:-}" && ${#args[@]} -gt 0 && "${args[0]}" == resolve* ]]; then
  args=("${args[0]}" --cache-dir "$HOME/.cache/maven-tools" "${args[@]:1}")
fi
exec "${cmd[@]}" "${args[@]}"
