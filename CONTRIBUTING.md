# Contributing to maven-tools

Thanks for helping. Bug reports, wrong-version reports with a POM that reproduces them, and pull
requests are all welcome.

## Reporting a problem

- **Wrong resolved version:** open a [bug report](https://github.com/andreygrigoriev/maven-tools/issues/new?template=bug_report.yml)
  with the smallest POM (and parent/BOM chain) that shows it, the output of
  `maven-tools resolve --json`, and what `mvn help:effective-pom` reports.
- **Security issues:** don't open a public issue. See [SECURITY.md](SECURITY.md).

## Development setup

Requires JDK 25. The native build needs GraalVM 25.0.2 or later. `make help` lists all targets.

```bash
make verify    # what CI runs: unit tests + format check
make test      # unit tests only
make format    # google-java-format; CI fails on unformatted code
make jar       # cli/target/maven-tools-cli-<version>.jar
make smoke     # resolve this repo's own POMs with the built binary/jar
```

Run a single test:

```bash
./mvnw -pl core -am test -Dtest=VersionComparatorTest -Dsurefire.failIfNoSpecifiedTests=false
```

Read [`docs/architecture.md`](docs/architecture.md) before changing the resolver, and
[`docs/design/custom-pom-resolver.md`](docs/design/custom-pom-resolver.md) for the Maven pitfalls
it must handle.

## Rules a pull request must follow

- **Parity with Maven.** The custom engine in `core` must give the same results as Apache Maven
  Model Builder (`pom-maven`, test oracle only). Add a differential fixture under
  `pom-maven/src/test/resources/differential/` for a resolver change, and run `make fuzz`. A
  deliberate difference goes into "deliberate deviations" in `docs/architecture.md`.
- **No runtime dependencies in `core`,** and no Spring anywhere. The build enforces both.
- **No network in tests.** CLI tests use `FakeWeb` with canned responses. `make corpus` is the
  only network suite and is not part of `make verify`.
- **Native image.** JSON output is hand-written and the binary avoids reflection. New reflective
  or resource access needs an entry in `reachability-metadata.json` under
  `cli/src/main/resources/META-INF/native-image/`.
- **Exit codes stay stable:** 0 success, 1 resolution failure, 2 usage error.
- **Formatting:** run `make format` before committing.
- **Changelog:** add a line under `## [Unreleased]` in [`CHANGELOG.md`](CHANGELOG.md) for a
  user-visible change.

Keep pull requests focused on one change. By contributing you agree that your contribution is
licensed under the project's [MIT License](LICENSE).
