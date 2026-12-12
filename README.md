# maven-tools: Maven dependency CLI and agent skill

**A lightweight alternative to a Maven MCP server.** `maven-tools` gives you, and your AI coding
agent, Maven dependency intelligence from the command line:
- which version of each dependency a `pom.xml` really uses, which parent POM or BOM manages it,
  and where to change it;
- the latest version of any artifact on Maven Central;
- upgrade plans for a POM;
- known CVEs in direct and transitive dependencies;
- release age, release cadence, licenses and project health;
- library documentation.

It's a single native executable plus an agent skill for Claude Code, Codex, Cursor, Gemini CLI,
Copilot and other agents, with no MCP server, Docker or JVM required. Install it with
`npx skills add andreygrigoriev/maven-tools`.

[![CI](https://github.com/andreygrigoriev/maven-tools/actions/workflows/ci.yml/badge.svg)](https://github.com/andreygrigoriev/maven-tools/actions/workflows/ci.yml)
[![License](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)
[![Homebrew](https://img.shields.io/badge/brew-andreygrigoriev%2Ftap%2Fmaven--tools-orange.svg)](https://github.com/andreygrigoriev/homebrew-tap)

```text
$ maven-tools resolve pom.xml
pom.xml
  parents: org.springframework.boot:spring-boot-starter-parent:4.1.2 -> org.springframework.boot:spring-boot-dependencies:4.1.2
  org.springframework.boot:spring-boot-starter-web  4.1.2  (managed by org.springframework.boot:spring-boot-dependencies:4.1.2)
  com.fasterxml.jackson.core:jackson-databind       2.21.7  (managed by com.fasterxml.jackson:jackson-bom:2.21.7)
  org.postgresql:postgresql                         42.7.14  (managed by org.springframework.boot:spring-boot-dependencies:4.1.2)

$ maven-tools latest org.springframework.boot:spring-boot
dependency: org.springframework.boot:spring-boot
status: success
latest: 4.2.0
latestType: stable
latestStable: 4.2.0
totalVersions: 301
stableVersions: 287
```

## Install

Prebuilt native binaries for:

| OS | CPU | Install with | Notes |
|---|---|---|---|
| macOS | Apple silicon, Intel | Homebrew, `install.sh` | |
| Linux | x86_64, arm64 | Homebrew, `install.sh` | Any glibc distribution (glibc 2.28 or older is enough): tested on Debian 10+, Ubuntu 20.04+, RHEL/Rocky 8+ and Amazon Linux 2. No other libraries needed. Not Alpine (musl). |
| Windows 10/11 | x86_64 (ARM64 through emulation) | Scoop, `install.ps1` | |

### The skill, for any coding agent

One command installs the skill for Claude Code, Codex, Cursor, Gemini CLI, GitHub Copilot,
OpenCode, Windsurf, Goose, Amp and the other agents that read the
[Agent Skills](https://agentskills.io) format:

```bash
npx skills add andreygrigoriev/maven-tools
```

Add `-g` to install it for all your projects instead of the current one, and `-a codex` to pick
an agent. `npx skills update` updates it later.

That's all you need: the first time the agent runs the skill, its launcher downloads the
`maven-tools` binary for your OS and CPU from this repository's
[releases](https://github.com/andreygrigoriev/maven-tools/releases), checks its SHA-256 checksum
and keeps it in `~/.local/share/maven-tools` (`%LOCALAPPDATA%\maven-tools` on Windows). If
`maven-tools` is already on `PATH` (Homebrew, Scoop), it uses that instead. Set `MAVEN_TOOLS_NO_DOWNLOAD=1` to turn the download off.

### Without Node.js: macOS and Linux

This script installs the binary and links the skill into every agent it finds on the machine:

```bash
curl -fsSL https://raw.githubusercontent.com/andreygrigoriev/maven-tools/main/install.sh | bash
```

Pass options after `bash -s --`:

| Option | Effect |
|---|---|
| `--agent codex` | Link only for this agent. Repeatable. IDs: `claude`, `codex`, `cursor`, `gemini`, `copilot`, `opencode`, `windsurf`, `goose`, `amp`, `agents` (the shared `~/.agents/skills`) |
| `--version 0.2.0` | Install a specific release |
| `--uninstall` | Remove everything it installed |

Run it again to upgrade.

### Without Node.js: Windows

In PowerShell:

```powershell
irm https://raw.githubusercontent.com/andreygrigoriev/maven-tools/main/install.ps1 | iex
```

It installs `maven-tools.exe` into `%LOCALAPPDATA%\maven-tools`, adds that folder to your user
`PATH`, and links the skill into every agent it finds, using directory junctions, so it needs no
administrator rights. To pass options (`-Agent codex`, `-Version 0.3.0`, `-Uninstall`):

```powershell
& ([scriptblock]::Create((irm https://raw.githubusercontent.com/andreygrigoriev/maven-tools/main/install.ps1))) -Agent codex
```

### Scoop (Windows)

```powershell
scoop bucket add andreygrigoriev https://github.com/andreygrigoriev/homebrew-tap
scoop install maven-tools
maven-tools-install-skill        # links the bundled skill into every agent it finds
```

`scoop update maven-tools` updates the binary and the linked skill together.

### Claude Code plugin

```text
/plugin marketplace add andreygrigoriev/maven-tools
/plugin install maven-tools@maven-tools
```

### Homebrew (macOS, Linux)

```bash
brew install andreygrigoriev/tap/maven-tools
maven-tools-install-skill        # links the bundled skill into every agent it finds
```

The links point at the Homebrew package, so `brew upgrade` updates the binary and the skill
together. `maven-tools-install-skill` takes the same options as `install.sh`. To build from
source instead, see [Build from source](#build-from-source).

### Agents without skill support

An agent that only runs shell commands can call `maven-tools` directly. The `--json` output is
designed to be read by a program, and `maven-tools --help` lists the commands. Point the agent
at [`SKILL.md`](skills/maven-pom-resolve/SKILL.md) (for example from `AGENTS.md`) to give it the
same guidance the skill does.

Then ask your agent something like:
- *"Which Jackson version does this project actually use, and where do I bump it?"*
- *"Add Caffeine at the latest version."*
- *"Upgrade our dependencies, minor and patch only."*
- *"Are any of our dependencies, including transitive ones, vulnerable?"*

## Why a CLI and a skill instead of a Maven MCP server

This project started from [maven-tools-mcp](https://github.com/arvindand/maven-tools-mcp), a
Spring Boot MCP server with 12 tools for Maven Central. `maven-tools` covers all 12 as CLI
commands, with the same thresholds and scores, and delivers them differently:

| | maven-tools (this project) | maven-tools-mcp |
|---|---|---|
| What you run | One native executable (39 MB) | MCP server: Docker image or a Spring Boot jar on a JVM |
| Setup | `npx skills add andreygrigoriev/maven-tools` | MCP client configuration, Docker running |
| Startup | about 6 ms | a JVM and Spring Boot starting for each session |
| Cost to the model's context | The skill's name and description until it's needed | Every tool definition, in clients that load them all at the start |
| How POMs reach it | Read from disk by path, so a whole multi-module project costs no tokens | The model passes each POM's XML as a tool argument |
| Works with | Any agent that can run a shell command, CI scripts, people in a terminal | MCP clients |
| Offline | `--offline --cache-dir ~/.m2/repository` reads your local Maven repository (POM resolution) | Needs Maven Central |
| Runtime dependencies | One small library, for CVSS scores (plain Java compiled to a native image) | Spring Boot, Spring AI, Maven Model Builder and others |

Resolving a Spring Boot 4.1.2 POM, with its parents and BOMs read from `~/.m2`, takes about 50 ms.

Resolution matches Maven. The resolver is a purpose-built engine, so the binary stays small
without Apache Maven Model Builder inside. Differential tests compare it with Maven Model Builder
on every build:
- hand-written fixtures;
- a fuzzer of random parent and BOM graphs, with 20,000 cases in CI;
- a corpus of 37 real POMs (Spring Boot, Spring Cloud, Jakarta EE, Quarkus, Micronaut, Jackson,
  Netty, Apache parents).

The current result is 0 disagreements.

| maven-tools-mcp tool | maven-tools command |
|---|---|
| `get_latest_version`, `check_multiple_dependencies` | `latest G:A...` |
| `check_version_exists` | `exists G:A:V...` |
| `compare_dependency_versions` | `compare G:A:V...` or `compare --pom POM` |
| `analyze_dependency_age` | `age G:A...` |
| `analyze_release_patterns` | `releases G:A` |
| `analyze_project_health` | `health G:A[:V]...` or `health --pom POM` |
| `analyze_pom_dependencies` | `resolve POM`, `resolve-all POM...` |
| `recommend_pom_upgrades` | `upgrades POM` |
| `scan_transitive_vulnerabilities` | `vulns G:A:V...` or `vulns --pom POM` |
| `resolve_library_id`, `query_docs` | `docs search NAME`, `docs get ID --query Q` |

## What it reports

For every dependency a POM declares:
- the effective version;
- whether that version is written in the POM (`EXPLICIT`), managed by a parent or BOM
  (`MANAGED`), or written in the POM and overriding a managed version (`EXPLICIT_OVERRIDE`);
- which parent or BOM manages it, and any competing BOM versions that lost.

For the POM as a whole:
- its parent chain and imported BOMs;
- child properties that pin a value a parent defines (for example `jackson-bom.version`);
- the edit target (version element or property) of every version the POM declares;
- warnings for anything it could not resolve.

Resolution covers declared dependencies, not the transitive graph. For what ends up on the
classpath, use `mvn dependency:tree`.

The other commands answer from public services:
- versions and publish dates from Maven Central (or `--repo`);
- vulnerabilities from [OSV.dev](https://osv.dev), scored from their CVSS vectors, each with a
  fixed version that OSV confirms clean;
- transitive dependency graphs from [deps.dev](https://deps.dev);
- documentation from [Context7](https://context7.com). Set `CONTEXT7_API_KEY` for a higher rate
  limit.

## Usage

```bash
maven-tools resolve [options] POM            # one POM
maven-tools resolve-all [options] POM...     # all modules of a multi-module project
maven-tools upgrades POM                     # upgrade plan: edits to make, entries to review
maven-tools latest G:A...                    # latest version per release stage
maven-tools exists G:A:V...                  # is the version published?
maven-tools compare G:A:V... | --pom POM     # updates available, with CVEs
maven-tools age G:A...                       # fresh, current, aging or stale
maven-tools releases G:A                     # release cadence and next-release estimate
maven-tools health G:A[:V]... | --pom POM    # health score with CVE and license scans
maven-tools vulns G:A:V... | --pom POM       # CVEs in transitive dependencies, with paths
maven-tools docs search NAME                 # find a library on Context7
maven-tools docs get ID --query Q            # fetch its documentation
maven-tools --help                           # every command and option
```

`G:A` is `groupId:artifactId`; `G:A:V` adds a version.

| Option | Meaning |
|---|---|
| `--json` | JSON output (one object for `resolve`, an array for `resolve-all`) |
| `--stability S` | `latest`, `compare`, `health`: `prefer-stable` (default), `stable` or `all` |
| `--pom POM` | `compare`, `health`, `vulns`: use the POM's dependencies at their effective versions |
| `--no-security` | `compare`, `health`, `upgrades`: skip the vulnerability scan |
| `--mode M`, `--min-release-age DAYS` | `upgrades`: `minor-patch` (default) or `all`; skip versions newer than DAYS |
| `--repo URL` | Repository for parents and BOMs. Default: Maven Central, or `$MAVEN_TOOLS_REPOSITORY`. |
| `--cache-dir DIR` | Keep downloaded release POMs in `DIR` (`$MAVEN_TOOLS_CACHE_DIR`) |
| `--offline` | Never contact a repository; use `--sideload` and the cache only. `--offline --cache-dir ~/.m2/repository` reads your local Maven repository. |
| `--sideload FILE` | Make an unpublished POM (a sibling module, an unreleased parent) available; repeatable |
| `--timeout SECONDS` | Network timeout per request (default 30) |

Exit status: 0 on success, 1 when a POM or dependency could not be resolved, 2 on a usage error.
`resolve-all` and the multi-coordinate commands report a failure in place and continue with the
others.

Limits:
- only `activeByDefault` profiles apply (no `-P`);
- `settings.xml`, mirrors and POM-declared repositories are not read (use `--repo`);
- POM resolution reads Maven POMs only. For Gradle, SBT or Mill builds, use the coordinate-based
  commands.

## What the skill does

[`skills/maven-pom-resolve`](skills/maven-pom-resolve/SKILL.md) teaches the agent to:
- find the binary (through `$MAVEN_TOOLS_BIN`, `PATH`, a checkout or the jar), or download the
  release binary on first use;
- resolve single and multi-module projects;
- summarize version differences across modules (`scripts/summarize.py`);
- explain where a version comes from;
- edit the right place (property, BOM import or parent) and check the result;
- look up latest versions instead of recalling stale ones from training data;
- plan and apply upgrades, check CVEs (including transitive ones), and fetch migration docs.

It triggers on questions about dependency versions, adding dependencies, BOM and Spring Boot
upgrades, vulnerabilities, outdated or abandoned libraries, and modules that disagree on a
version. Its evaluation cases are in
[`skills/maven-pom-resolve/evals`](skills/maven-pom-resolve/evals).

## Build from source

Requires JDK 25. For the native executable you also need GraalVM 25.0.2 or later.

```bash
make jar                                     # cli/target/maven-tools-cli-<version>.jar
make native GRAALVM_HOME=/path/to/graalvm    # cli/target/maven-tools
make install GRAALVM_HOME=/path/to/graalvm   # native build, copied to ~/.local/bin
make skill                                   # link this checkout's skill into every detected agent
make help                                    # all targets: tests, fuzzing, the real-POM corpus
```

Without `make`, use `./mvnw -pl cli -am package -DskipTests` (jar) or
`./mvnw -pl cli -am -Pnative-cli package -DskipTests` (native).

## How it works

See [`docs/architecture.md`](docs/architecture.md). In short:
- the resolver is a purpose-built engine that follows Maven 3.10's order of operations: parent
  inheritance, then interpolation, then BOM import, then dependency management;
- it parses POMs with a hardened StAX reader (no DTDs) and keeps every input within fixed
  budgets;
- differential tests hold it to Apache Maven Model Builder's results.

Releases are cut by pushing a `v*` tag. The release workflow builds native binaries for four
platforms, publishes a GitHub release and updates the Homebrew formula in
[andreygrigoriev/homebrew-tap](https://github.com/andreygrigoriev/homebrew-tap).

## FAQ

**Is this an MCP server?** No. It's a command-line tool plus an agent skill. Agents call it
through their shell tool, so there's no server to configure or keep running. If your client
supports only MCP tools, use [maven-tools-mcp](https://github.com/arvindand/maven-tools-mcp).

**How is it different from `mvn help:effective-pom`?** That prints the whole merged POM and needs
Maven and a build environment. `maven-tools` answers the question you usually have, "which
version, set where?", in milliseconds and without Maven.

**Does it work with Gradle?** POM resolution and `upgrades` read Maven POMs only. The
coordinate-based commands (`latest`, `compare`, `vulns`, `health` and the rest) work for any JVM
build.

## Acknowledgements

This project started from, and was inspired by,
[maven-tools-mcp](https://github.com/arvindand/maven-tools-mcp) by Arvind Menon
([@arvindand](https://github.com/arvindand)), an MCP server for Maven dependency intelligence.
Its POM parser and resolver facade are the base this CLI grew from, and the dependency
intelligence commands port its tools' logic.

The resolver's algorithm shape follows [maxxq-org/maxxq-maven](https://github.com/maxxq-org/maxxq-maven)
(MIT, Guy Chauliac), scoped here to declared-dependency resolution. See [`NOTICE`](NOTICE).

## License

MIT. See [`LICENSE`](LICENSE) and [`NOTICE`](NOTICE). Release history is in
[`CHANGELOG.md`](CHANGELOG.md).

## Author

Andrey Grigoriev
