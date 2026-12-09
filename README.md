# maven-tools

[![Java](https://img.shields.io/badge/Java-25-orange.svg)](https://openjdk.java.net/)
[![License](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

`maven-tools` resolves the **effective dependency versions** of local Maven `pom.xml` files. It
follows parent POMs, imported BOMs (Spring Boot, Spring Cloud, Jackson, Quarkus and others),
properties and `dependencyManagement` the way Maven does, without running a build. It ships as a
native executable that starts in milliseconds, plus an agent **skill** so that models can answer
"which version do we actually use, and where do I change it?" reliably.

```text
$ maven-tools resolve --sideload ../pom.xml pom.xml
pom.xml
  parents: com.acme:parent:2.0.0 -> org.springframework.boot:spring-boot-starter-parent:3.4.1 -> org.springframework.boot:spring-boot-dependencies:3.4.1
  com.fasterxml.jackson.core:jackson-databind  2.18.2  (managed by com.fasterxml.jackson:jackson-bom:2.18.2)
  com.google.guava:guava                       32.1.3-jre  (declared, overrides managed)
  org.postgresql:postgresql                    42.7.4  (managed by org.springframework.boot:spring-boot-dependencies:3.4.1)
```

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

## Build

Requires JDK 25. For the native executable you also need GraalVM 25.0.2 or later.

```bash
./mvnw -pl cli -am package -DskipTests                # cli/target/maven-tools-cli-<version>.jar
./mvnw -pl cli -am -Pnative-cli package -DskipTests   # cli/target/maven-tools (native)
```

Put `cli/target/maven-tools` on your `PATH`, or run the jar with `java -jar`.

## Use

```bash
maven-tools resolve [options] POM          # one POM
maven-tools resolve-all [options] POM...   # all modules of a multi-module project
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

## Agent skill

[`skills/maven-pom-resolve`](skills/maven-pom-resolve/SKILL.md) teaches a model to use the
executable. It covers:
- locating the binary (native, on `PATH`, in a checkout, or the jar);
- resolving single and multi-module projects;
- summarizing version differences across modules (`scripts/summarize.py`);
- explaining where a version comes from;
- editing the right place (property, BOM import or parent) and re-checking.

Install it by copying or linking the folder into your agent's skills directory, for example:

```bash
ln -s "$PWD/skills/maven-pom-resolve" ~/.claude/skills/maven-pom-resolve
```

The skill's evaluation cases live in `skills/maven-pom-resolve/evals/`.

## How it works

See [`docs/architecture.md`](docs/architecture.md). In short:
- the resolver is a purpose-built engine that follows Maven 3.10's order of operations;
- it parses POMs with a hardened StAX reader and keeps every input within fixed budgets;
- differential tests hold it to Apache Maven Model Builder's results: fixtures, a fuzzer, and a
  corpus of real POMs from Spring, Jakarta EE, Quarkus, Apache and others.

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
