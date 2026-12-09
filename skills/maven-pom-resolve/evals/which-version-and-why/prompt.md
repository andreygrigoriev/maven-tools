---
tags: [skill-creator]
max_turns: 20
timeout_seconds: 600
allowed_tools: [Read, Glob, Grep, Skill, Write, Edit, Bash]
---

we're chasing a deserialization bug in orders-service and someone asked which jackson-databind version we actually run. the pom doesn't say a version anywhere. can you figure out what version we get and where it comes from? also postgres driver while you're at it

Input files: pom.xml
