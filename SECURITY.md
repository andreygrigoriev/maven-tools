# Security policy

## Supported versions

Only the latest release receives fixes. Upgrade with `brew upgrade maven-tools`,
`scoop update maven-tools`, `npx skills update` or by re-running `install.sh` / `install.ps1`.

## Reporting a vulnerability

Please report vulnerabilities privately through
[GitHub private vulnerability reporting](https://github.com/andreygrigoriev/maven-tools/security/advisories/new),
not in a public issue. Include the version (`maven-tools --version`), your OS and steps or a
POM that reproduces the problem.

You can expect an acknowledgement within a few days. Once a fix is released, the advisory is
published with credit to the reporter unless you prefer otherwise.

## Scope

In scope: the `maven-tools` binary and jar, the skill launchers (`scripts/maven-tools.sh`,
`scripts/maven-tools.ps1`), `install.sh` and `install.ps1`. Examples: parsing a hostile POM
(XXE, resource exhaustion past the limits in `PomInputLimits`), path traversal through the cache
directory, or a launcher that runs a binary whose SHA-256 does not match the release.

Out of scope: vulnerabilities in the dependencies a scanned project uses. `maven-tools vulns`
reports those; report them to the affected project.
