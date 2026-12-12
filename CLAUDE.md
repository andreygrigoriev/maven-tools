# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

`maven-tools`: a plain-Java CLI (compiled to a GraalVM native image) that resolves effective
dependency versions of Maven POMs and queries Maven Central, OSV.dev, deps.dev and Context7, plus
an agent skill (`skills/maven-pom-resolve`) that drives it. No framework. `docs/architecture.md`
is the authoritative design doc; `docs/design/custom-pom-resolver.md` lists the Maven pitfalls
the resolver must handle.

## Commands

Requires JDK 25 (enforced). Native build needs GraalVM 25.0.2+. `make help` lists all targets.

```bash
make verify          # what CI runs: ./mvnw clean verify -Pci (unit tests + format check)
make test            # unit tests only
make format          # google-java-format via fmt-maven-plugin; CI fails on unformatted code
make jar             # cli/target/maven-tools-cli-<version>.jar (shaded)
make native GRAALVM_HOME=/path/to/graalvm   # cli/target/maven-tools
make smoke           # resolve this repo's own POMs with the built binary/jar
make fuzz            # differential fuzzer (FUZZ_CASES, FUZZ_SEED)
make corpus          # PomCorpusIT: real POMs through both engines (network)
make parity          # CI parity job: fixtures + extended fuzz + corpus
```

Single test (`-am` builds upstream modules; the flag stops other modules failing for lack of a match):

```bash
./mvnw -pl core -am test -Dtest=VersionComparatorTest -Dsurefire.failIfNoSpecifiedTests=false
./mvnw -pl cli -am test -Dtest='UpgradesTest#someMethod' -Dsurefire.failIfNoSpecifiedTests=false
```

Run the CLI from source: `java -jar cli/target/maven-tools-cli-*.jar resolve pom.xml`.

## Architecture

Three Maven modules plus the skill:

- **`core`** — no runtime dependencies (the build bans Maven's model builder; the root POM bans
  Spring everywhere). `PomResolver` takes a `ModelEngine` and a `PomFetcher`. The production
  engine is `pom/custom/CustomModelEngine`, which follows Maven 3.10's order: parent chain →
  interpolation → BOM import (direct management wins, then first import, keyed by
  `groupId:artifactId:type:classifier`) → management injection. `EffectivePomAssembler`
  classifies each dependency as `EXPLICIT` / `MANAGED` / `EXPLICIT_OVERRIDE` and records edit
  targets and property overrides. `raw/RawPomParser` is a hardened StAX parser; all input limits
  live in `PomInputLimits` (see architecture.md for the budgets). `version/ComparableVersion` is
  a vendored copy of Maven's.
- **`pom-maven`** — `MavenModelEngine` wrapping Apache Maven Model Builder 3.10.1. **Test oracle
  only**; the CLI never depends on it. Resolver test suites here run against both engines via
  the `Engine` enum. Differential fixtures in `src/test/resources/differential/*.txt` and
  `DifferentialFuzzTest` require identical results. A behavior change in the custom engine must
  keep parity, or be added to the documented "deliberate deviations" in architecture.md.
- **`cli`** — `MavenToolsCli` is the entry point and argument parser. Network commands share
  `Web` (HTTP client with retry/limits), `Batch` (virtual threads, 10 at a time, order kept),
  `JsonReader` and `Tree` (ordered output map printed as JSON or text outline). Commands:
  `Insights` (latest/exists/compare/age/releases/health), `Upgrades`, `TransitiveScan` (vulns),
  `Security` (OSV; a failed query is `UNKNOWN`, never clean), `Context7` (docs). Thresholds and
  output fields intentionally mirror maven-tools-mcp's tools.
- **`skills/maven-pom-resolve`** — `SKILL.md`, launchers (`scripts/maven-tools.sh`/`.ps1`, which
  find or download the release binary), `scripts/summarize.py` (multi-module summary, exercised
  in CI smoke) and eval cases under `evals/`.

Constraints that are easy to break:
- JSON output is hand-written, and the native image avoids reflection. New reflective or
  resource access needs an entry in
  `cli/src/main/resources/META-INF/native-image/.../reachability-metadata.json`.
- CLI tests use `FakeWeb` with canned responses and must never touch the network.
- Exit codes: 0 success, 1 resolution failure, 2 usage error. Multi-coordinate commands and
  `resolve-all` report failures in place and continue.

## Releases

Push a `v*` tag matching the POM version (the release workflow checks it). The version lives in
the root `pom.xml` and the three module `<parent>` blocks; `--version` reads it via
`version.properties` filtering. Update `CHANGELOG.md` (Keep a Changelog format). The release
workflow builds native binaries for macOS, Linux (glibc ≤ 2.28, built with the
`native-static-nolibc` profile via `packaging/linux/build-native.sh`) and Windows, and updates
the Homebrew formula and Scoop manifest in andreygrigoriev/homebrew-tap.
