#!/usr/bin/env python3
"""Summarizes `maven-tools resolve-all --json` (or `resolve --json`) output read from stdin.

Prints, across all modules:
  * dependencies whose effective version differs between modules
  * explicit versions that override a managed one (EXPLICIT_OVERRIDE)
  * dependencies with competing managed versions (conflicts)
  * child properties that pin a value inherited from a parent (propertyOverrides)
  * POMs that failed, and warnings
Optional argument: a groupId:artifactId (or substring) to show only matching dependencies.
"""
import json
import sys
from collections import defaultdict


def main() -> int:
    data = json.load(sys.stdin)
    results = data if isinstance(data, list) else [data]
    needle = sys.argv[1] if len(sys.argv) > 1 else None

    versions = defaultdict(lambda: defaultdict(list))  # ga -> version -> [pom]
    overrides, conflicts, pins, failures, warnings = [], [], [], [], []
    for result in results:
        pom = result.get("pom", "?")
        if "error" in result:
            failures.append(f"{pom}: {result['error']}")
            continue
        for dep in result.get("dependencies", []):
            ga = f"{dep['groupId']}:{dep['artifactId']}"
            if needle and needle not in ga:
                continue
            version = dep.get("effectiveVersion", "?")
            managed = dep.get("managedBy")
            source = dep.get("source", "")
            if source == "MANAGED" and managed:
                origin = f"managed by {managed['groupId']}:{managed['artifactId']}:{managed['version']}"
            elif source == "EXPLICIT_OVERRIDE":
                origin = "explicit version, overrides managed"
            else:
                origin = "explicit version"
            versions[ga][version].append(f"{pom} ({origin})")
            if dep.get("source") == "EXPLICIT_OVERRIDE":
                overrides.append(f"{ga} {version} in {pom}")
            for alt in dep.get("conflicts", []):
                if alt.get("version") == version:
                    continue  # another BOM agrees; not a conflict worth reporting
                by = alt["managedBy"]
                conflicts.append(
                    f"{ga}: uses {version}, also managed as {alt['version']} by "
                    f"{by['groupId']}:{by['artifactId']}:{by['version']} ({pom})")
        for pin in result.get("propertyOverrides", []):
            pins.append(
                f"{pom}: {pin['propertyName']}={pin['pinnedValue']} "
                f"(inherited {pin.get('inheritedValue')} from {pin.get('definedIn')}; "
                f"affects {pin.get('affectedCount', 0)})")
        warnings.extend(f"{pom}: {w}" for w in result.get("warnings", []))

    def section(title, lines):
        if lines:
            print(f"## {title}")
            for line in lines:
                print(f"- {line}")
            print()

    divergent = []
    for ga in sorted(versions):
        if len(versions[ga]) > 1:
            parts = [f"{v}: {', '.join(poms)}" for v, poms in sorted(versions[ga].items())]
            divergent.append(f"{ga} -> " + " | ".join(parts))
    print(f"Resolved {len(results) - len(failures)} of {len(results)} POM(s); "
          f"{len(versions)} distinct dependencies{' matching ' + needle if needle else ''}.\n")
    if needle:
        section("Matches", [f"{ga} {v}: {', '.join(p)}"
                            for ga in sorted(versions) for v, p in versions[ga].items()])
    section("Version differs between modules", divergent)
    section("Explicit versions overriding a managed version", overrides)
    section("Competing managed versions", conflicts)
    section("Properties pinned in a child", pins)
    section("Failed POMs", failures)
    section("Warnings", warnings)
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
