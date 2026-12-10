# maven-tools: Maven dependency resolver CLI and agent skill

**A lightweight alternative to a Maven MCP server.** `maven-tools` tells you, and your AI coding
agent, which version of each dependency a Maven `pom.xml` really uses, which parent POM or BOM
manages it, and where to change it. It's a single native executable plus an agent skill for
Claude Code and other agents, with no MCP server, Docker or JVM required.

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
```

## Install

### 1. The CLI

```bash
brew install andreygrigoriev/tap/maven-tools
```

This installs a native executable for macOS or Linux (arm64 or x86_64). Check it with
`maven-tools --version`. To build from source instead, see [Build from source](#build-from-source).

### 2. The agent skill

The Homebrew package includes the skill. Link it into Claude Code's skills directory:

```bash
mkdir -p ~/.claude/skills
ln -sfn "$(brew --prefix)/opt/maven-tools/share/maven-tools/skills/maven-pom-resolve" \
  ~/.claude/skills/maven-pom-resolve
```

The link points at the installed package, so `brew upgrade` updates the skill along with the
binary.

Without Homebrew, copy the skill folder from the repository:

```bash
git clone --depth 1 https://github.com/andreygrigoriev/maven-tools.git
cp -R maven-tools/skills/maven-pom-resolve ~/.claude/skills/   # or: cd maven-tools && make skill
```

Other agents that read the Agent Skills format (a folder with a `SKILL.md`) can use the same
folder. An agent that only runs shell commands can call `maven-tools` directly: the `--json`
output is designed to be read by a program.

Then ask your agent something like *"Which Jackson version does this project actually use, and
where do I bump it?"* or *"Do our modules disagree on the Guava version?"*.

## Why a CLI and a skill instead of a Maven MCP server

This project started from [maven-tools-mcp](https://github.com/arvindand/maven-tools-mcp), a
Spring Boot MCP server with 12 tools for Maven Central. `maven-tools` keeps the part that agents
get wrong most often, effective-POM resolution, and delivers it differently:

| | maven-tools (this project) | maven-tools-mcp |
|---|---|---|
| What you run | One native executable (35 MB) | MCP server: Docker image or a Spring Boot jar on a JVM |
| Setup | `brew install`, link the skill | MCP client configuration, Docker running |
| Startup | about 6 ms | a JVM and Spring Boot starting for each session |
| Cost to the model's context | The skill's name and description until it's needed | Every tool definition, in clients that load them all at the start |
| How POMs reach it | Read from disk by path, so a whole multi-module project costs no tokens | The model passes each POM's XML as a tool argument |
| Works with | Any agent that can run a shell command, CI scripts, people in a terminal | MCP clients |
| Offline | `--offline --cache-dir ~/.m2/repository` reads your local Maven repository | Needs Maven Central |
| Runtime dependencies | None (plain Java compiled to a native image) | Spring Boot, Spring AI, Maven Model Builder and others |

Resolving a Spring Boot 4.1.2 POM, with its parents and BOMs read from `~/.m2`, takes about 50 ms.

Resolution matches Maven. The resolver is a purpose-built engine, so the binary stays small
without Apache Maven Model Builder inside. Differential tests compare it with Maven Model Builder
on every build:
- hand-written fixtures;
- a fuzzer of random parent and BOM graphs, with 20,000 cases in CI;
- a corpus of 37 real POMs (Spring Boot, Spring Cloud, Jakarta EE, Quarkus, Micronaut, Jackson,
  Netty, Apache parents).

The current result is 0 disagreements.

**When to use maven-tools-mcp instead:** if you need the latest versions on Maven Central, CVE
and license checks, dependency age and release-cadence analysis, transitive vulnerability
scans, or library documentation lookups, which `maven-tools` deliberately leaves out.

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

It covers declared dependencies, not the transitive graph. For what ends up on the classpath,
use `mvn dependency:tree`.

## Usage

```bash
maven-tools resolve [options] POM          # one POM
maven-tools resolve-all [options] POM...   # all modules of a multi-module project
maven-tools --version
```

| Option | Meaning |
|---|---|
| `--json` | JSON output (one object for `resolve`, an array for `resolve-all`) |
| `--repo URL` | Repository for parents and BOMs. Default: Maven Central, or `$MAVEN_TOOLS_REPOSITORY`. |
| `--cache-dir DIR` | Keep downloaded release POMs in `DIR` (`$MAVEN_TOOLS_CACHE_DIR`) |
| `--offline` | Never contact a repository; use `--sideload` and the cache only. `--offline --cache-dir ~/.m2/repository` reads your local Maven repository. |
| `--sideload FILE` | Make an unpublished POM (a sibling module, an unreleased parent) available; repeatable |
| `--timeout SECONDS` | Network timeout per request (default 30) |

Exit status: 0 on success, 1 when a POM could not be resolved, 2 on a usage error. `resolve-all`
reports a failing POM in place and continues with the others.

Limits:
- only `activeByDefault` profiles apply (no `-P`);
- `settings.xml`, mirrors and POM-declared repositories are not read (use `--repo`);
- Gradle, SBT and Mill builds are not supported.

## What the skill does

[`skills/maven-pom-resolve`](skills/maven-pom-resolve/SKILL.md) teaches the agent to:
- find the binary (through `$MAVEN_TOOLS_BIN`, `PATH`, a checkout, or the jar);
- resolve single and multi-module projects;
- summarize version differences across modules (`scripts/summarize.py`);
- explain where a version comes from;
- edit the right place (property, BOM import or parent) and check the result.

It triggers on questions about Maven dependency versions, BOM and Spring Boot upgrades, and
modules that disagree on a version. Its evaluation cases are in
[`skills/maven-pom-resolve/evals`](skills/maven-pom-resolve/evals).

## Build from source

Requires JDK 25. For the native executable you also need GraalVM 25.0.2 or later.

```bash
make jar                                     # cli/target/maven-tools-cli-<version>.jar
make native GRAALVM_HOME=/path/to/graalvm    # cli/target/maven-tools
make install GRAALVM_HOME=/path/to/graalvm   # native build, copied to ~/.local/bin
make skill                                   # link the skill into ~/.claude/skills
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

**Does it work with Gradle?** No, only Maven POMs.

## Acknowledgements

This project started from, and was inspired by,
[maven-tools-mcp](https://github.com/arvindand/maven-tools-mcp) by Arvind Menon
([@arvindand](https://github.com/arvindand)), an MCP server for Maven dependency intelligence.
Its POM parser and resolver facade are the base this CLI grew from.

The resolver's algorithm shape follows [maxxq-org/maxxq-maven](https://github.com/maxxq-org/maxxq-maven)
(MIT, Guy Chauliac), scoped here to declared-dependency resolution. See [`NOTICE`](NOTICE).

## License

MIT. See [`LICENSE`](LICENSE) and [`NOTICE`](NOTICE). Release history is in
[`CHANGELOG.md`](CHANGELOG.md).

## Author

Andrey Grigoriev
