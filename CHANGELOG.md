# Changelog

All notable changes to this project are documented in this file. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project uses
[Semantic Versioning](https://semver.org/).

## [0.3.0] - 2026-12-12

### Added

- Windows x86_64 binaries (`maven-tools-<version>-windows-x86_64.zip`). Install with Scoop (`scoop bucket add andreygrigoriev https://github.com/andreygrigoriev/homebrew-tap`, then `scoop install maven-tools`) or with `install.ps1`, which links the skill into every detected agent through directory junctions, with no administrator rights.
- `scripts/maven-tools.ps1`, a PowerShell launcher for the skill. The bash launcher also works in Git Bash on Windows.
- The release workflow tests the Windows package on Windows (install, both launchers, uninstall), and runs the Linux binaries on Debian 10, Ubuntu 20.04, Amazon Linux 2 and Rocky Linux 8.

### Changed

- Linux binaries are built in an Oracle Linux 8 container with everything but glibc linked statically. They used to need glibc 2.34 and a system zlib. They now need glibc 2.28 at most, which the release workflow checks, and no zlib. That covers RHEL 8, Debian 10 and 11, Ubuntu 20.04 and Amazon Linux 2.

## [0.2.1] - 2026-12-12

### Added

- `npx skills add andreygrigoriev/maven-tools` installs the skill for Claude Code, Codex, Cursor, Gemini CLI, GitHub Copilot, OpenCode and other Agent Skills agents.
- `install.sh`, a one-line installer without Node.js. It installs the binary and links the skill into every agent it detects; `--agent`, `--version` and `--uninstall` adjust it.
- A Claude Code plugin marketplace: `/plugin marketplace add andreygrigoriev/maven-tools`.
- `maven-tools-install-skill` in the Homebrew package links the bundled skill into every detected agent. The links follow `brew upgrade`.

### Changed

- The skill's launcher downloads the release binary, verified by SHA-256, on first use when none is installed. Set `MAVEN_TOOLS_NO_DOWNLOAD=1` to turn this off.
- The launcher resolves symlinks, so a linked skill finds the binary of the release or checkout it belongs to.
- The skill description fits the Agent Skills limit of 1024 characters, and the skill declares its requirements in `compatibility`.
- `make skill` links the skill into every detected agent (`AGENT=codex` for one); `make unskill` removes the links.

## [0.2.0] - 2026-12-12

### Added

- Dependency intelligence commands that cover all of maven-tools-mcp's tools, with the same thresholds and scores:
  - `latest`: the latest version per release stage, with relocations;
  - `exists`: whether versions are published;
  - `compare`: available updates and their type, with a same-major fallback;
  - `age`: fresh, current, aging or stale;
  - `releases`: release cadence and a next-release estimate;
  - `health`: health scores with vulnerability and license scans;
  - `upgrades`: a POM upgrade plan, with release cooldown and security annotations;
  - `vulns`: transitive vulnerability scans through deps.dev, with dependency paths;
  - `docs search` and `docs get`: library documentation from Context7.
- `compare`, `health` and `vulns` take `--pom` to analyze a POM's effective dependencies.
- Vulnerability data from OSV.dev, scored from CVSS vectors, with verified fixed versions.
- The agent skill covers the new commands and tells the agent to look up versions instead of recalling them.

### Changed

- `compare` defaults to `--stability prefer-stable`: a stable current version is compared only with stable releases.

## [0.1.0] - 2026-12-09

First release as a standalone project. It started from
[maven-tools-mcp](https://github.com/arvindand/maven-tools-mcp) 3.3.1 by Arvind Menon; see
`NOTICE` for what derives from it.

### Added

- `maven-tools` CLI: `resolve` and `resolve-all` print the effective dependency versions of local POMs as text or JSON. It supports sideloaded POMs, a disk cache, offline mode and a custom repository, and builds as a shaded jar and a GraalVM native executable.
- A custom effective-POM engine in `core` with no runtime dependencies. It follows Maven 3.10's order of operations. Fixtures, a fuzzer and a real-POM corpus hold it to Apache Maven Model Builder's results.
- `maven-tools --version`.
- A Homebrew formula (`brew install andreygrigoriev/tap/maven-tools`) and a release workflow that builds native binaries for macOS and Linux (arm64 and x86_64) and updates the tap. The package includes the agent skill.
- A `Makefile` for the common build, test, install and skill tasks.
- The `maven-pom-resolve` agent skill, with a launcher, a multi-module summarizer and evaluation cases.
