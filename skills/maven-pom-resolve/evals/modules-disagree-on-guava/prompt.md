---
tags: [skill-creator]
max_turns: 20
timeout_seconds: 600
allowed_tools: [Read, Glob, Grep, Skill, Write, Edit, Bash]
---

Before we cut the billing 2.0 release I want to make sure all modules are on the same guava. The multi-module project is in app/ (parent + module-a + module-b). Do any modules end up on a different guava version than the others, and if so why and what should I change?

Input files: app/pom.xml, app/module-a/pom.xml, app/module-b/pom.xml
