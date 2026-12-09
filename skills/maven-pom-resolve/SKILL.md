---
name: maven-pom-resolve
description: Resolve the effective dependency versions of local Maven pom.xml files with the native `maven-tools` executable, applying parent POM inheritance, imported BOMs (Spring Boot, Spring Cloud, Jackson, Quarkus…), properties and dependencyManagement. It answers which version of a library a project or module really uses, which BOM or parent manages it, and where to edit it. Use this skill when the user asks which version of X their Maven build gets, why a module ends up on an unexpected version, whether modules disagree on a version, what a Spring Boot or other BOM upgrade would change, or where to change a version (property, BOM import or explicit version). Also use it before proposing dependency upgrades in a Maven repo, even if the user does not mention the tool. Prefer it to reading pom.xml by hand or running `mvn help:effective-pom`.
---

# Resolving Maven POMs with `maven-tools`

`maven-tools` is a small native binary (from the `cli` module of maven-tools). It
computes what Maven would compute for **declared** dependencies:
- parent chains, with child-wins inheritance;
- `activeByDefault` profiles;
- property interpolation, including `${project.version}` in parents;
- BOM imports, where direct management wins and the first import wins;
- dependency management.

It fetches parents and BOMs from Maven Central (or `--repo`) and starts in milliseconds.
Use it instead of reading POMs by hand: inherited versions are routinely three files
and two BOMs away from the `pom.xml` you are looking at.

## Running it

Always go through the bundled launcher. It finds the native binary
(`$MAVEN_TOOLS_BIN`, `maven-tools` on PATH, a maven-tools checkout), falls back
to the jar, and adds a POM cache at `~/.cache/maven-tools`:

```bash
L=<this skill's directory>/scripts/maven-tools.sh
$L --which                               # check which executable will run
$L resolve --json path/to/pom.xml        # one POM
$L resolve-all --json pom.xml mod-a/pom.xml mod-b/pom.xml   # multi-module
```

If the launcher exits 127, the tool isn't built. Show the user the build command it
printed. Don't fall back to guessing versions from the XML without telling them.

### Choosing the command

- **Single-module project, or one module's question:** use `resolve`. When the module's
  parent is a local file in the same repo (an unreleased `-SNAPSHOT` parent, or the
  reactor root), pass it with `--sideload ../pom.xml`. Otherwise resolution can't fetch
  the parent and reports a warning instead of versions.
- **Multi-module project:** use `resolve-all` and pass *every* module POM. Each POM can
  see the others, so sibling parents and in-repo BOMs resolve. Find them with
  `find . -name pom.xml -not -path '*/target/*' -not -path '*/node_modules/*'`.
  `resolve-all` reports a failing POM in place and continues with the others; the
  exit code is then 1.
- **No network, or a private repository:**
  - Use `--repo https://nexus.example/repository/maven-public/` for the user's mirror.
    The tool doesn't read `settings.xml`, so ask for the URL if Central is wrong for
    them.
  - Use `--offline --cache-dir ~/.m2/repository` to work only from the local Maven
    repository. Only use `~/.m2/repository` together with `--offline`, so the tool
    never writes into it.

Use `--json` whenever you'll interpret the result yourself. Use the default text output
only when the user wants to see the tool's output directly.

### Summarizing many modules

For more than a couple of POMs, pipe the JSON through the summarizer instead of reading
it raw:

```bash
$L resolve-all --json $(find . -name pom.xml -not -path '*/target/*') \
  | python3 <skill dir>/scripts/summarize.py [groupId:artifactId-or-substring]
```

It lists:
- versions that differ between modules;
- explicit overrides of managed versions;
- competing BOM versions;
- properties pinned in a child;
- failed POMs and warnings.

Pass a substring such as `jackson-databind` to focus on one library.

## Reading the result

Each result (`resolve` prints one object; `resolve-all` prints an array) has these fields.

**`dependencies[]`**: one entry per declared dependency, with its `effectiveVersion` and a
`source`:
- `EXPLICIT`: the version is written on the dependency in this POM.
- `MANAGED`: the version comes from `managedBy`, a parent or BOM coordinate. This is
  the normal Spring Boot case.
- `EXPLICIT_OVERRIDE`: written in this POM *and* managed elsewhere to a different
  version. These are worth pointing out, because they silently diverge from the BOM.
- `conflicts[]`: other managed versions that lost (for example a second BOM). Explain
  which one won and why: direct management beats imports, and the first import wins.
- `directlyEditable`: whether this POM's own text holds the version.

**`parentChain`, `rootImportedBoms`**: the ancestry and the BOMs this POM imports itself.

**`rootManagedDeclarations[]`, `rootPluginDeclarations[]`,
`rootPluginDependencyDeclarations[]`**: the versions this POM declares. When
`propertyName` is set, the edit target is that `<properties>` entry, not the version
element.

**`propertyOverrides[]`**: a child POM pins a property its parent also defines. This is
a common reason for "why isn't the Boot upgrade picking up X".

**`warnings[]`**: anything resolution couldn't do. Typical causes:
- a parent or BOM that can't be fetched (a private repo, or a missing `--sideload`);
- a profile with JDK, OS, property or file activation, which isn't evaluated;
- an unresolved `${…}`;
- a property cycle.

Relay warnings that affect the user's question; an unresolved parent makes every
managed version suspect.

Exit codes: 0 ok, 1 a POM failed (invalid XML, budget, timeout), 2 usage error.

## Answering well

- Lead with the answer: the version, and the file plus element that determines it. For
  example: "jackson-databind is 2.19.4, managed by spring-boot-dependencies:3.5.6
  through your parent; to change it, set `<jackson-bom.version>` in your root POM
  rather than adding a version to the dependency."
- When the user wants to change a version, find the right edit point:
  - a `propertyName` in this POM;
  - otherwise the BOM import or parent version;
  - only as a last resort, an explicit version, which becomes an `EXPLICIT_OVERRIDE`.
  After editing, rerun the tool to confirm the new effective version, because the
  first edit is often shadowed by another management entry.
- To preview a BOM or parent upgrade, copy the POM to a temp file, change the version
  there, resolve both, and compare the two `dependencies` lists. Don't modify the
  user's file just to preview.

## Limits (say so when they matter)

- Only declared dependencies are covered, not the transitive graph. For "what ends up
  on my classpath" or transitive CVEs, use `mvn dependency:tree`.
- Only `activeByDefault` profiles apply; there is no `-P`. If the answer hinges on a
  profile, say so, or temporarily mark the profile `activeByDefault` in a copy.
- `settings.xml`, mirrors, credentials and POM-declared `<repositories>` aren't read.
  Use `--repo` or `--offline`.
- Gradle, SBT and Mill builds aren't supported. It reads Maven POM XML only.
