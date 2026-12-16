# Project Context — Servoy Copilot (Eclipse-OSGi Java bundles)

This project is **Servoy Copilot** — the AI assistant integration for the Servoy Developer
IDE. It is a multi-module Maven/Tycho build whose Java side is a set of Eclipse-OSGi plugin
bundles. It also contains one Angular frontend (`com.servoy.eclipse.opencode/webui`) which is
handled by the separate `/sdd-angular` command.

## SDD variant

The Java/Eclipse bundles use the **sdd-java-eclipse-next** shared skill (Eclipse-OSGi/Tycho,
the current Java test rules). Invoke it with the `/sdd-java` command. (The Angular `webui`
frontend uses `sdd-angular` via `/sdd-angular`.)

## Technology stack

| Aspect | Value |
|--------|-------|
| Java version | 21 |
| Build system | Maven + Eclipse Tycho |
| Module system | OSGi (each bundle has `META-INF/MANIFEST.MF`) |
| Deps | Target platform + MANIFEST `Require-Bundle`/`Import-Package` (NOT plugin pom.xml) |

## Bundles (bundles/)

| Bundle | Purpose |
|--------|---------|
| `com.servoy.eclipse.opencode` | Embedded OpenCode integration (Java side; its `webui/` Angular frontend uses /sdd-angular) |
| `com.servoy.eclipse.developer.mcp` | MCP server exposing Eclipse/Servoy tools |
| `com.servoy.eclipse.opencode.skilltest` | Skill-test runner: runs the skill scenarios against a real LLM (own Jenkins job) |
| `org.eclipse.jface` | Patched/repackaged JFace bundle |

Not used: the `com.servoy.eclipse.servoypilot*` bundles and `tests/com.servoy.eclipse.servoypilot.assistenttests`
(not built, not shipped, not tested). Never change them and never keep them in sync with the bundles above.

Tests live under `tests/` (e.g. `com.servoy.eclipse.developer.mcp.tests`).

## Eclipse plugin development essentials

You are writing **OSGi bundles**, not plain Java:
- Dependencies via `META-INF/MANIFEST.MF` (`Require-Bundle` / `Import-Package`), resolved from
  the active target platform. If a dependency is missing from the target, add it to the
  `.target` file's Maven dependencies and reload the target — then reference it in MANIFEST.MF.
- Export public API packages in MANIFEST.MF; keep internal packages unexported.
- Register extension-point contributions in `plugin.xml`.
- Prefer OSGi Declarative Services over a `BundleActivator` for service registration.
- **Plugin pom.xml is NOT for dependencies** — only build config; runtime deps come from
  MANIFEST.MF + target platform.

## Code conventions

- Follow existing patterns in neighboring files.
- try-with-resources for all `Closeable`; `volatile`/proper synchronization for shared state.
- Log via the plugin's `ILog` or SLF4J — no `System.out.println`.
- SWT threading: UI code must run on the SWT display thread (`Display.getDefault().asyncExec/syncExec`).
- Servoy has its own `com.servoy.j2db.util.UUID` — do not use `java.util.UUID` where the Servoy type is expected.

## Testing

Tests are separated by **project**, not by package or by class-name suffix. In both kinds the test
class is in the package of the class it tests (an integration test in `<that package>.integration`).
The build hands every class of a test project to JUnit, which runs the classes that carry Jupiter
test annotations: nothing selects tests by package or by name, and nothing is registered anywhere.

- **Unit tests** (pure logic, mocks): in the plugin's fragment `<bundle>.tests`
  (`com.servoy.eclipse.opencode.tests`, `com.servoy.eclipse.developer.mcp.tests`,
  `com.servoy.eclipse.opencode.skilltest.tests`), in the package of the class under test. Run with
  `eclipse-ide_runJUnitTests`. They run in every build, on a flat classpath without an OSGi runtime.
  Use package-private constructor injection / seams + mocks, minimal reflection, never set `final`
  fields by reflection (see `project-context.md` "Test class rules").
- **Integration tests** (need the OSGi container / the workbench): in the plugin's
  `<bundle>.integration.tests` project (`com.servoy.eclipse.opencode.integration.tests`,
  `com.servoy.eclipse.developer.mcp.integration.tests`), package `<package of the class>.integration`,
  public API only (no reflection, no package-private access). Run with `eclipse-pde_runJUnitPluginTests`
  and `-Pintegration`. Only for a complete flow or the bindings between components; a unit test with
  mocks comes first (see `project-context.md` "Test class rules").
- **The real skill-test scenarios** (`com.servoy.eclipse.opencode.skilltest.integration.tests`) need
  a running workbench and a real LLM: they run only in their own Jenkins job (`Jenkinsfile.skilltest`),
  never in the main build.
- **Shared infrastructure** of the integration tests: this repo has no support project;
  `developer.mcp.integration.tests` keeps the `*Copy` classes in `...developer.mcp.integration.utils`
  (mirrors of servoy-eclipse's, kept in sync, see `AGENTS.md`).
- **A new integration project** is added to `integration.test.projects` in the root `pom.xml`
  (`integration.test.projects.own.job` if a job of its own runs it); the Jenkinsfile stage "Integration
  Tests" fails when a `tests/*.integration.tests` project is in neither list.
- Class names end in `Test`; helper and base classes do not. The name says nothing about unit or
  integration, the project does.
- Details and the catalogue: `AGENTS.md` "1b. Test Projects & How to Run Tests" (the test sections).
  How the build is wired: `project-context.md` "How Maven/Tycho runs tests".

## AGENTS.md

Always read `AGENTS.md` at the repo root at the start — tool policy, workflow, post-edit
checklist, and the `[ai]` + Jira-key commit-subject convention.

## Gotchas

- **MANIFEST.MF:** strict 72-byte line-length limits — use eclipse-coder tools / `formatFile`.
- **Target platform is the source of truth for deps** — not Maven Central; not the plugin pom.
- **build.properties:** new folders must be listed in `bin.includes` or they won't ship in the JAR.
- **This repo also has an Angular frontend** at `bundles/com.servoy.eclipse.opencode/webui` —
  do NOT treat that as a Java bundle; it is handled by `/sdd-angular`.
- **No JUnit in production MANIFEST:** test deps belong only in test bundles.
