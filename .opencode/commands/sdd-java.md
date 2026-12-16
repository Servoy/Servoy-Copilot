---
description: Run the SDD pipeline for the Servoy Copilot Eclipse-OSGi Java bundles.
agent: build
---

Run the full Spec-Driven Development pipeline for the **Java / Eclipse-OSGi bundles** of this
repository (`bundles/com.servoy.eclipse.servoypilot*`, `com.servoy.eclipse.opencode` Java side,
`com.servoy.eclipse.developer.mcp`, etc.).

These are **Eclipse-OSGi/Tycho plugin** bundles whose Java tests follow the current Java test
rules (unit tests in the plugin's `.tests` fragment, integration tests in its
`.integration.tests` project), so load and follow the **sdd-java-eclipse-next** skill (do NOT use the `skill` tool, this skill is hidden from the model: read `<skills-dir>/sdd-java-eclipse-next/SKILL.md` with the `read` tool, where `<skills-dir>` is the entry of `skills` in `~/.config/opencode/opencode.json` that contains `sdd-java-eclipse-next/SKILL.md`; relative paths inside the skill resolve against that file's directory). That skill is the orchestrator; it defines every
phase and the human approval gates.

As the skill's `PROJECT_CONTEXT`, read the repository-local file
`.opencode/sdd/project-context-java.md` (relative to the current working directory) with the
`read` tool. Pass its full contents into every phase subagent — the phase subagents start with
fresh context and cannot see the repo otherwise. If that file is missing, tell the user this
repo has not been onboarded to SDD and stop.

Note: the Angular web UI at `bundles/com.servoy.eclipse.opencode/webui` is NOT covered here —
use `/sdd-angular` for that.

User input (Jira issue key/URL, optionally followed by extra context): $ARGUMENTS
