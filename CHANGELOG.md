# Changelog

All notable changes to this project are documented in this file. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project uses
[Semantic Versioning](https://semver.org/).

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
