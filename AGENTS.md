# Agent Guidelines for Servoy Copilot Codebase

Welcome, AI Agent! This repository contains the **Servoy AI Copilot** plugin for the Servoy Developer IDE. It is an Eclipse PDE (Plugin Development Environment) project built with Tycho/Maven. There are two **actively developed** bundles: `com.servoy.eclipse.developer.mcp` (the Eclipse IDE MCP server) and `com.servoy.eclipse.opencode` (the opencode AI wrapper and lifecycle manager). Several other bundles exist in the repository but are no longer actively developed; they are kept for reference only. To ensure safety, consistency, and proper integration with the Eclipse workspace environment, you must adhere strictly to the following developer and automation workflows.

---

## 1. Repository Projects Analysis

This Git repository contains the following core projects/plugins:

### 1. `com.servoy.eclipse.developer.mcp` ⬅ ACTIVE
- **Type:** Eclipse Plugin / OSGi Bundle (`eclipse-plugin`)
- **Main Role:** Eclipse IDE MCP server (AssistAI) — exposes IDE tools to AI agents.
- **Key Focus:** Implements the MCP server that runs inside the Eclipse JVM and exposes Eclipse IDE operations (file read/write, search, compilation, git, PDE tests) as MCP tools callable by external AI agents.
- **Crucial Detail:** Two-JVM architecture — this bundle runs inside Eclipse; the MCP client runs in the agent's JVM. Changes here affect what tools are available to all AI agents working in this workspace.

### 2. `com.servoy.eclipse.opencode` ⬅ ACTIVE
- **Type:** Eclipse Plugin / OSGi Bundle (`eclipse-plugin`)
- **Main Role:** Opencode AI wrapper — installs, configures, and manages the lifecycle of the [opencode](https://opencode.ai) CLI tool embedded in the Servoy Developer IDE, **and hosts a custom Angular chat UI** (`webui/`) that talks to the opencode HTTP + SSE API through a same-origin BFF servlet.
- **Key Focus:** Installs a PINNED exact version of the `@opencode/cli` npm package (currently `2.6.7`; since 2.6 opencode adds weak `ETag`/`304` handling to the catalog `GET`s (`/api/provider`, `/api/agent`, `/api/model`, `/api/config`, ...), which the BFF passes through unchanged; since 2.4.1 the `subagent` tool always runs in the background — its tool part completes immediately and the child's result arrives as a synthetic `<background-result ...>` message; a failed tool is the `session.tool.failed` bus event), starts the opencode HTTP server on a free port, serves the bundled Angular app in the embedded browser view, and merges MCP endpoint contributions from other bundles into `opencode.json`.
- **Custom chat UI, not opencode's own web:** The embedded browser no longer points at opencode's built-in web UI. It loads the Angular app served by `OpencodeChatServlet` at `/servoy_ai/`, which proxies opencode's API under `/servoy_ai/rest_api/**` (see the Angular frontend section below). The BFF injects the active project directory server-side and centralises the readiness gate, so the front-end never carries directory state and `EventSource` (SSE) works same-origin.
- **Crucial Detail:** Requires two system properties to activate: `GENAI_API_KEY` and `SERVOY_SKILLS_ZIP`. Without them the setup job skips entirely and the view shows a "not configured" page.
- **Key classes:**

  | Class | Role |
  |---|---|
  | `Activator` | Plugin lifecycle — schedules setup, tracks server-ready state, shuts down process tree on stop |
  | `OpencodeFolderCreatorJob` | One-shot Job: installs/updates opencode via npm, extracts skills zip, merges MCP config, starts server |
  | `RunOpencodeCommand` | Long-running Job: finds free port (from 4096), launches `npm exec -- opencode serve`, watchdog-polls HTTP until ready |
  | `OpencodeServerState` | Latch + port holder used to signal and wait for server readiness |
  | `OpenCodeView` | Eclipse ViewPart hosting the embedded browser; state machine handles login / config; no "no solution" state: without an active solution the chat runs against the fallback working directory. A persistent `IActiveProjectListener` (registered once in `createPartControl`, removed in `dispose`) switches the chat UI to the new working directory on solution activation/deactivation via `ActiveSolutionSwitcher` (package-private decision logic: reloads only when the resolved directory changed, runs the per-solution setup AGENTS.MD + `OpencodeIndexIgnorer` in a background Job only for a real solution) |
  | `OpencodePerspective` | Perspective factory for the "Servoy AI" layout |
  | `McpConfigWriter` | Collects `IMcpEndpointProvider` contributions via extension point and merges them into `opencode.json` using Jackson: into `mcp.servers` (V2) or directly under `mcp` (V1) depending on the block's shape (absent/empty block → `mcp.servers`); matches on URL (not server name) in both positions to avoid duplicates |
  | `IMcpEndpointProvider` | Extension point interface — implementors return MCP endpoint URLs and optional auth token |
  | `ProviderConfigWriter` | Writes `GENAI_API_KEY` env var and ensures `$schema` in `opencode.json` |
  | `SkillsZipExtractor` | Extracts `SERVOY_SKILLS_ZIP` into `~/.servoy/opencode/`; updates `AGENTS.MD` in project root with runtime Servoy/Postgres versions and database names |
  | `OpenCodeUtil` | Static helpers: `getActiveProjectPath()` (solution-only: active project path, walks up to git root, `null` without a solution) and `resolveWorkingDirectory()` (active solution path, else the Eclipse workspace root returned as is, not git-walked; `null` only if the workspace is unavailable). Fallback caveats: the codebase-index plugin may write `.opencode/index` into the workspace root; no `AGENTS.MD` is written and `OpencodeIndexIgnorer` is not run for it (`applyPerSolutionSetup` only takes a solution path). All fallback logic sits in `fallbackWorkingDirectory()` so it can be changed in one place |
  | `OpencodeChatServlet` (`.tomcat`) | Backend-for-frontend (BFF) servlet mounted at `/servoy_ai/*` on the embedded Tomcat. Serves the built Angular app from `/webui-dist/` (with SPA fallback + hashed-asset caching) and proxies opencode's HTTP + SSE API under `/servoy_ai/rest_api/**`, always overwriting the directory with the working directory supplier's value (active solution path, else the workspace-root fallback; the 409 "no active solution" guards remain only as a last resort when even the fallback cannot be resolved) (client `directory` query param, `x-opencode-directory`/`authorization` headers and body `location` never reach opencode) and holding requests behind a readiness gate while opencode starts. Refuses every `rest_api/**/fs/**` path with 403 (`isBlockedApiPath`). Also serves the read-only workspace file reader `GET /servoy_ai/file?path=<relative>` (GET/HEAD only, loopback Host / same-origin checks, JSON contract 200/400/403/404/409/413/415/500) via `WorkspaceFileReader`, the security boundary: real-path containment in the working directory (git root of the active project, else the workspace root), denylist `.git`, `.metadata` (the Eclipse workspace metadata folder, readable otherwise when the root is the workspace-root fallback) and `~/.servoy`, lexical Windows/UNC/ADS/device-name rules, 2 MiB text-only limit. Honest limit: the local proxy as a whole (including the prompt/shell API) has no authentication of its own; only `/file` gets the extra Host/Origin/Sec-Fetch-Site checks, so any local process can still use the proxy |
  | `ServicesProvider` (`.tomcat`) | Registers the servlet instance mapped to `/servoy_ai/*` on the Servoy web server |

- **State directory:** `{eclipse-state}/opencode/` — contains `package.json`, `node_modules/`, `package_copy.json` (version sentinel), `.fullygenerated` (install marker).
- **Config directory:** `~/.servoy/opencode/` — contains `opencode.json` (MCP + provider config) and extracted skills zip content.
- **Update strategy:** The `@opencode/cli` version is PINNED to an exact version in `opencode/package.json` (no `^`/`~`) on purpose — opencode ships breaking API changes in patch releases, so there is **no** auto-`npm update`. On startup, if the bundle's `package.json` changed (i.e. the pin moved) → full clean `npm install`; otherwise the existing install is left as-is. Both steps are non-fatal. Moving the pin forward is done only via the `update-opencode` skill, which diffs the opencode HTTP API between the old and new version and break-checks every endpoint the Angular chat UI calls before committing.
- **Tests:** `com.servoy.eclipse.opencode.tests` - fragment of the opencode bundle, the unit tests (plain JUnit, no OSGi runtime): `McpConfigWriter`, `OpencodeFolderCreatorJob` helpers (incl. `isPlaceholderBinary`), the SVY-21679 guard `OpencodePnpmApprovalTest` (asserts `opencode/pnpm-workspace.yaml`'s `allowBuilds` key is exactly `@opencode/cli@<pinned>: true` matching the version pinned in `opencode/package.json`, with no stale `@opencode/cli@*` entry - fails on drift, so a version bump must update the approval config in lock-step), plus the `com.servoy.eclipse.opencode.tomcat` BFF (`OpencodeChatServletTest`, `OpencodeChatServletGuardTest`, `WorkspaceFileReaderTest` - the security matrix: traversal, UNC/device/ADS/reserved names, links/junctions, `.git`, `~/.servoy`, size/binary -, `OpencodeChatServletProxyHardeningTest`, `ServicesProviderTest`). The tests that need the OSGi container or a real opencode are in `com.servoy.eclipse.opencode.integration.tests` (`SkillsZipExtractorIntegrationTest`, `OpencodeChatServletPromptTest`, `OpencodeChatServletRealOpencodeTest`). See "1b. Test Projects & How to Run Tests".

#### Angular chat frontend — `com.servoy.eclipse.opencode/webui/`

The chat UI is a standalone **Angular application** living inside the opencode bundle. It is **not** part of the Eclipse/JDT/OSGi world — treat it as an ordinary Angular project.

- **Stack:** Angular 22, standalone components, **zoneless** change detection (`provideZonelessChangeDetection`), **signals** everywhere, `ChangeDetectionStrategy.OnPush`, SCSS, `marked` + `DOMPurify` + `highlight.js` for markdown, **Vitest** for unit tests.
- **Package manager:** pnpm (lockfile `pnpm-lock.yaml`, no `package-lock.json`). The Maven build installs a pinned node, then runs `npx pnpm@${pnpm.version}` (property `pnpm.version` in the bundle pom; keep it in step with servoy-eclipse's bundled pnpm). frontend-maven-plugin's `install-node-and-pnpm` goal does not work with pnpm 12 (it cannot find the executable), hence npx.
- **Build output:** `ng build` writes to `../webui-dist` (the folder `OpencodeChatServlet` serves). `baseHref` is `/servoy_ai/`; all API calls are relative (`rest_api/...`) so the app is location-independent. `webui-dist`, `.angular`, and `node_modules` are **not** committed / not indexed.
- **Key structure (`webui/src/app/`):**
  - `services/chat-store.service.ts` — central signal store: active session, messages, streaming state, session tree (with nested subagent children), live updates from the `/event` bus, and `exportSession` (JSON export).
  - `services/opencode-api.service.ts` — typed wrappers over `rest_api/**`.
  - `services/event-stream.service.ts` — `EventSource` on `rest_api/event`, parses opencode bus events.
  - `services/status.service.ts` — health / mcp / provider status endpoints.
  - `services/part-utils.ts` — decides which message parts render and how (text/reasoning/tool), friendly tool names + argument subtitles, filters synthetic `[system: ...]` / `<system-reminder>` parts.
  - `services/session-export.ts` — serializes a session to the exact `{ info, messages: [{ info, parts }] }` shape produced by `opencode export`.
  - `services/theme.service.ts` — reads the `darkmode` query param and applies the light/dark palette before first render.
  - `components/` — `message-list`, `message-item` (flowing transcript), `session-list` (sidebar tree + context menu), `composer`, `status-panel`, `markdown-renderer`.
- **Theme:** `OpenCodeView.resolveChatUiUrl()` appends `?darkmode=<true|false>` from the IDE theme; the app mirrors it. No light-to-dark flash because the theme is applied in `main.ts` before bootstrap.
- **Tools to use in this subtree:** the Eclipse JDT/PDE MCP tools are Java-only and do **not** apply here. For `webui/` use the **Angular CLI MCP tools** (`angular-cli_*`), the generic `read`/`write`/`edit`/`grep`/`glob` file tools, and `pnpm`/`vitest` via `bash`.

#### Quick debugging of the Angular frontend

Fastest inner loop when iterating on the chat UI:

1. Start a **development watch build** into the served folder (unminified, sourcemaps on, **unhashed** `main.js` so reloads always pick up changes and the browser can show real sources):
   ```
   ng build --watch --configuration development
   ```
   (run from `bundles/com.servoy.eclipse.opencode/webui`; output lands in `../webui-dist`). Each save rebuilds in ~1 s; the watch log shows compile errors without a full `pnpm run build`.
2. Make sure **Servoy Developer is running** and the **Servoy AI view/part is open** (this starts the embedded Tomcat + opencode server on their ports).
3. In OpenChamber, open the browser to the live app:
   ```
   http://127.0.0.1:8183/servoy_ai/
   ```
   (Port `8183` is the Servoy web server / Tomcat port shown for that instance — confirm the actual port if it differs.) Reload after each rebuild to see changes; use `browser.snapshot` / `browser.inspect` to read the DOM and computed styles when debugging layout or state.
4. Run unit tests with `pnpm test` (Vitest) from the `webui/` folder.
5. **Before committing**, replace the dev watch output with a clean production build: stop the watch and run `pnpm run build` (production, hashed, optimized) so `webui-dist` isn't left as a dev bundle. Note `webui-dist` is not committed, but the production build is what ships in the packaged plugin.

#### Debug view / SSE timing overlay (`?debug_view=true`)

The chat UI ships an opt-in, on-screen trace overlay for diagnosing live event
timing — especially the SSE bus (`rest_api/event`) → signal store → sidebar
render path. It is **off by default** and adds no runtime cost unless the flag
is set, so it can safely stay in the production build.

- **Enable it** by appending `?debug_view=true` (or `=1`) to the app URL, e.g.
  `http://127.0.0.1:8183/servoy_ai/?debug_view=true`. Anything else (or absent)
  leaves it fully disabled.
- **Why it exists:** the app is zoneless, and the raw `EventSource` callback
  fires *outside* Angular. Signal writes made there only render when a tick
  happens to run, which made bug symptoms (e.g. a lazily-generated session
  title appearing many seconds late) hard to reason about. The overlay makes the
  exact arrival/dispatch/render timeline visible without a debugger — and,
  crucially, readable from a DOM snapshot when using the OpenChamber browser
  tools, which have no console access.
- **How it works:**
  - `services/debug-log.ts` exposes a `debugEnabled` boolean (read once from the
    URL) and a `dbg(tag, msg)` function backed by a small ring buffer. When the
    flag is off, `dbg` is a cheap no-op and nothing is buffered or logged.
  - Traced points (all guarded by `debugEnabled`): `EventStreamService` logs
    every bus event's raw arrival time, whether it arrived inside the Angular
    zone, and the dispatch delta; `ChatStore.applySessionUpdate` logs when a
    `session.updated` reaches the store and the title it carries; the
    `SessionListComponent` `effect` logs whenever the rendered session tree
    actually changes.
  - `components/debug-overlay.component.ts` renders the ring buffer as a fixed
    bottom-right panel (`[data-debug-overlay]`), polling every 250 ms. It is
    only added to the DOM when `debugEnabled` is true.
- **Reading it with the browser tools:** `browser.snapshot` with selector
  `[data-debug-overlay]` returns the visible log lines (timestamped, tagged
  `[sse]` / `[store]` / `[sidebar]`). Poll it repeatedly (e.g. every ~0.5–2 s)
  after sending a prompt to catch the exact moment a title/idle event lands —
  the browser tooling exposes no console, so this overlay is the way to read the
  timeline.
- **Adding a trace:** import `dbg` from `services/debug-log` and call
  `dbg('<tag>', '<message>')`. Keep new heavy work behind `if (debugEnabled)` so
  the disabled path stays free.

---

> **Not used: the `servoypilot` bundles.** `bundles/com.servoy.eclipse.servoypilot`, `bundles/com.servoy.eclipse.servoypilot.langchain4j`, `bundles/com.servoy.eclipse.servoypilot.knowledgebase` and `tests/com.servoy.eclipse.servoypilot.assistenttests` are no longer used: they are not Maven modules, not in the feature and not tested. Never change them, and never keep them in sync with the active bundles: several classes of `com.servoy.eclipse.developer.mcp` started as copies of servoypilot classes, but a change goes into the active bundle only. The name `servoypilot` that is still in the feature, the target and the parent pom (below) is a historical name of those active artifacts.

The following are the build and distribution artifacts:

### 3. `com.servoy.eclipse.servoypilot.feature`
- **Type:** Eclipse Feature (`eclipse-feature`)
- **Main Role:** Feature packaging — contains the plugins `com.servoy.eclipse.developer.mcp` and `com.servoy.eclipse.opencode` for distribution (the name is historical: it contains no servoypilot bundle).

### 4. `repository.site_aiplugin`
- **Type:** Eclipse Repository (`eclipse-repository`)
- **Main Role:** P2 update site for distribution of the Servoy Copilot feature.

### 5. `launch_target_aiplugin`
- **Type:** Target Definition
- **Main Role:** Target platform definition for building and running the plugin.
- **Crucial Detail:** Resolves against `https://build.servoy.com/latest/servoy_release/update_site/` plus Maven Central and the Servoy Maven repo. Dependencies already provided by the Servoy target must NOT be duplicated here.
- **Cross-repo mirror — `eclipse_local.target` in servoy-eclipse:** Whenever you add a Maven dependency to this Servoy-Copilot target (`launch_target_aiplugin/com.servoy.eclipse.servoypilot..target`), you MUST add the **same** `<dependency>` (same groupId/artifactId/version) to **servoy-eclipse's `launch_targets/eclipse_local.target`** as well — and to **every supported Servoy branch** of that file (`master`, `lts_2026`/26.3, `release`, ...), since the dependency lists differ per branch. The two targets serve different purposes: `launch_target_aiplugin` is what the Tycho/Jenkins build and the PDE launches resolve against (so it makes CI and the build work), while `eclipse_local.target` is the target an interactive developer workspace is set to (so a fresh checkout whose active target is `eclipse_local` can resolve the new dependency and the bundle does not show unresolved). A dependency present in only one of them means either CI passes but developers see red, or vice-versa. This is a **servoy-eclipse** commit, separate from the Servoy-Copilot change, and must carry the same Jira case number. Example: `org.xerial:sqlite-jdbc` (added for the skilltest `KiroCreditReader`) lives in both targets for exactly this reason.

---

## 1b. Test Projects & How to Run Tests

The Java tests of a bundle live in two kinds of projects, separated by **project**, not by package and not by class-name suffix. In both, a test class is in the **package of the class it tests**:

| Test type | Project | Package | Runner | Needs |
|-----------|---------|---------|--------|-------|
| Unit test (the default) | `<bundle>.tests`, a fragment of the bundle (`Fragment-Host:`) | the package of the class under test | `eclipse-ide_runJUnitTests` | Nothing - no OSGi container, no live workspace; what the code reaches of those is mocked |
| Integration test | `<bundle>.integration.tests` | `<package of the class under test>.integration` | `eclipse-pde_runJUnitPluginTests` + a saved launcher | Eclipse workbench + OSGi container: a test Servoy Developer is started (`ResourcesPlugin`, `Display`, `ServoyModelManager`, extension points) |

The projects (`tests/`):
- `com.servoy.eclipse.opencode.tests` and `com.servoy.eclipse.opencode.integration.tests`;
- `com.servoy.eclipse.developer.mcp.tests` and `com.servoy.eclipse.developer.mcp.integration.tests`;
- `com.servoy.eclipse.opencode.skilltest.tests` (the skill-test logic: no workbench, no LLM) and `com.servoy.eclipse.opencode.skilltest.integration.tests` (the real skill-test scenarios: a running workbench and a real LLM; run only by `Jenkinsfile.skilltest`, never by the main build);
- `com.servoy.eclipse.servoypilot.assistenttests` is not used (see the servoypilot note in section 1): it is not built and not run; do not add tests there.

- e.g. `com.servoy.eclipse.opencode.ShutdownDiagnostics` is tested by `com.servoy.eclipse.opencode.ShutdownDiagnosticsTest` in `com.servoy.eclipse.opencode.tests`; the integration tests of the opencode bundle are in `com.servoy.eclipse.opencode.integration.tests`, e.g. package `com.servoy.eclipse.opencode.integration`.
- A unit test sits in the fragment of the bundle that **contains the class under test**, so it reaches package-private members without reflection (a fragment shares the classloader of its own host only).
- **Unit test with mocks first.** When the code under test reaches OSGi, the workspace or the model (also transitively, e.g. `Activator.getInstance()`, which is `null` outside OSGi), mock that dependency. An integration test is for a complete flow or the bindings between components, never for the behaviour of one class, and uses the public API only. The detailed rules (reflection, structural tests, allowed production changes for testability) are in the SDD skill `sdd-java-eclipse` (`phases/test-gen.md`).
- **Selection by annotation:** the build hands every class of a test project to JUnit (`**/*.java`), which runs the classes with Jupiter test annotations; a class name selects nothing. Name a test class after its class with the suffix `Test` (convention). Shared helpers and base classes carry no test annotation.
- **suite classes are not used**: there are no `@Suite`/`AllXxxTests` aggregator classes - so that they don't go out of date & running a package or the whole project directly executes each test class exactly once.
- all tests use **JUnit 6 (Jupiter) APIs**; no `plainjunit` / `integrationpde` packages any more (the old layout).
- if you want to run **all the tests** of a bundle, run its two projects: the unit tests with the plain runner, the integration tests with the PDE runner.

**Polling:** Tests could take a long time to run. If the tool times out saying the tests are still running, poll with `eclipse-pde_getOperationStatus` using increasing wait times (e.g. 5 s, 10 s, 20 s, you decide) to reduce token usage between checks. While an operation is still running, `getOperationStatus` also surfaces intermediate `summary` and `results` — you can request those to see if everything is ok using `includeResults` to see how many tests have passed/failed so far, without waiting for the whole run. You can also check console output and the progress of what was already tested.

### Unit tests - the bundle's `<bundle>.tests` fragment

These tests use no live Eclipse workspace or OSGi container - pure Java and mocking.

**Runner:** Plain JUnit tool (`eclipse-ide_runJUnitTests`). When you want to run only the unit tests, it is much faster to use the plain JUnit runner.
**Coverage while writing tests:** add `withCoverage: "true"` to `runJUnitTests` (also accepted by `eclipse-pde_runJUnitPluginTests`). The result's `coverage.report` lists per source file the uncovered and partly covered lines (EclEmma, current workspace source) in seconds; use it to find untested branches and to check that a test reaches the path it claims. It covers only the classes you ran, so its "Overall" figure is not the bundle coverage: that comes from the Maven recipe in "JaCoCo code coverage" below.
**Target to test** give it the `projectName` and the `packageName` or `className` or ... that you want to test, according to the available parameters. The package is the production package of the classes under test, e.g. project `com.servoy.eclipse.developer.mcp.tests` + package `com.servoy.eclipse.developer.mcp.servers`. Don't give it a package that only holds helpers: it has no tests.

#### Troubleshooting: JUnit 6 `NoSuchMethodError` (e.g. `Namespace.getParts()`)

If a JUnit 6 (Jupiter) test fails at runtime with:
```
java.lang.NoSuchMethodError: 'java.util.List org.junit.jupiter.api.extension.ExtensionContext$Namespace.getParts()'
```

**Root cause:** The `org.eclipse.dltk.javascript.rhino` workspace project (or others) used to bundle an older `junit-jupiter-api-5.x.jar` in its `test-libs/` folder. When PDE builds the flat classpath for a plain JUnit launch, it includes all workspace project dependencies — including rhino's test-libs. The older 5.x API jar appears earlier on the classpath than the target platform's 6.x jar, causing version conflicts.
**Fix:** Open `org.eclipse.dltk.javascript.rhino` → Java Build Path → Libraries tab → remove or uncheck the `test-libs/junit-jupiter-api-*.jar`, `test-libs/junit-4.*.jar`, and `test-libs/hamcrest-*.jar` entries. Alternatively, remove the `test-libs` folder from rhino's `.classpath` entirely. The test sources can also be removed from the Source tab if rhino tests are not being developed.

### Integration tests - the bundle's `<bundle>.integration.tests` project

These tests require a full Eclipse workbench (Servoy Developer, that also includes the Servoy App Server). They use `ResourcesPlugin`, `Display`, `ServoyModelManager`, etc.

**Runner:** Plugin PDE JUnit tool (`eclipse-pde_runJUnitPluginTests`).

**Parameters:**
- **Use the existing launch configuration matching the Servoy branch your workspace is built against as `launcherName`: `/com.servoy.eclipse.developer.mcp.integration.tests/PDEIntegrationTestsBaseCopy-release.launch` (Servoy `release` branch) or `/com.servoy.eclipse.developer.mcp.integration.tests/PDEIntegrationTestsBaseCopy-lts_2026.launch` (Servoy `lts_2026` branch)** (or a copy of it from the same place that targets the correct OS you are running); that should start-up correctly a test Servoy Developer. Pick the launcher whose suffix matches the branch checked out in the other Servoy repos (servoy-eclipse, server, servoy-client, ...) in your workspace - a launcher for a different branch will select the wrong bundles/target platform. It takes a while to start, but then it should have all that is needed for plugin PDE intgration JUnit tests operational. You can use `eclipse-runner_listLaunchConfigurations` (with `typeFilter="junit-plugin"`) to discover the available saved launch configurations. On Windows, use the configuration **without** a `_mac` suffix.
- **Target to test** give it the `projectName` to run all tests in that integration project, or the `projectName` and the `packageName` (a `<package>.integration` package) or `className`. When you only need to verify a specific class after a code change, pass `launcherName` + `projectName` + `className`.
- There are other parameters that can be used to tweak the launcher if needed.

**Polling:** these tests start the Servoy Developer & typically take 60-120 s or more due to a long time starting it up - and the initial MCP call will likely time out before they finish. So use the polling mechanism described above.

#### Cross-repo shared launchers: `PDEIntegrationTestsBaseCopy-<servoy-branch>`

The old `AllDeveloperMcpIntegrationTests.launch` / `AllDeveloperMcpIntegrationTests_mac.launch` files have been **deleted** from this project, along with the `AllDeveloperMcpTests`, `AllDeveloperMcpIntegrationTests`, `AllWpmTests`, and `AllDeveloperMcpJupiterUnitTests` suite classes themselves — this project no longer has any `@Suite`/`AllXxxTests` aggregator classes.

The canonical shared JUnit Plug-in Test launch config for full-workbench PDE integration-test runs lives in **servoy-eclipse**: on its `master` branch at `com.servoy.eclipse.integration.support/PDEIntegrationTestsBase.launch`, on the older branches where that branch keeps it (`com.servoy.eclipse.core.tests/PDEIntegrationTestsBase.launch`) - one file per servoy-eclipse branch.

Servoy-Copilot's `master` branch is built against several branches of the other Servoy repos (`release`, `lts_2026`, ...), and the bundle/target-platform selections (and e.g. the JRE) differ between them. So this project keeps **one copy of the launcher per supported Servoy branch**, in `com.servoy.eclipse.developer.mcp.integration.tests/`, named `PDEIntegrationTestsBaseCopy-<servoy-branch>.launch`:

| Launcher here | Servoy branch it works with | Counterpart in servoy-eclipse (on that branch) |
|---|---|---|
| `PDEIntegrationTestsBaseCopy-release.launch` | `release` | `PDEIntegrationTestsBase.launch` on `release` |
| `PDEIntegrationTestsBaseCopy-lts_2026.launch` | `lts_2026` | `PDEIntegrationTestsBase.launch` on `lts_2026` |

Each copy has the same shape as its servoy-eclipse counterpart (full `selected_workspace_bundles`/`selected_target_bundles` sets, VM args), but its `-Dproperty-file` points at this repo's own `testresources/servoy.properties` instead of servoy-eclipse's. **Keep each launcher in sync with the servoy-eclipse `PDEIntegrationTestsBase.launch` of the matching branch** when you change bundle selections, VM args, or structure — the target project/package and the property-file path are the only parts expected to differ. The per-branch launchers here are *not* meant to be merged into one: when a change applies to every supported Servoy branch, apply it to every `PDEIntegrationTestsBaseCopy-*.launch`; when it is specific to one Servoy version (e.g. a bundle that only exists there), change only that branch's launcher. When support for a new Servoy branch is added, create a new `PDEIntegrationTestsBaseCopy-<servoy-branch>.launch` from the closest existing one, and when a branch is dropped, delete its launcher.

### Maven/Tycho wiring

The test configuration is written **once, in the root `pom.xml`**; a test project repeats none of it.
- **Unit tests:** `maven-surefire-plugin` in the root's `pluginManagement` - execution `unit-tests`, `**/*.java` (JUnit finds the tests by their annotations), `-ea`, the JaCoCo agent, and the host bundle's `target/classes` on the classpath instead of its signed jar (a test class in a production package is unsigned; mixing it with the signed classes of that package fails with `signer information does not match`). A `.tests` `pom.xml` only sets `<test.host>` to its host bundle and names `maven-surefire-plugin`: copy `tests/com.servoy.eclipse.opencode.tests/pom.xml`. They run in every build (`mvn clean verify`; Jenkins' "Build with Tycho" stage).
- **Integration tests:** the workbench run (`tycho-surefire-plugin`, `useUIHarness`, product/application, argLine), the extraction of a real Servoy install from `${servoy.install.tarball.for.appserver}` into `testresources/servoy_lts_extracted` (only when that tarball exists on disk - a no-op locally), the JaCoCo agent and the platform node.js bundle (`arch.extension.plugin`) are configured in the root and skipped by default (`servoy.pde.tests.skip`). A `.integration.tests` `pom.xml` only has an `integration` profile that sets it to `false` and adds what is its own (its bundles, a different argLine): copy `tests/com.servoy.eclipse.opencode.integration.tests/pom.xml` (no application server) or `tests/com.servoy.eclipse.developer.mcp.integration.tests/pom.xml` (with the application server).
- **Which integration projects run:** the root `pom.xml` lists them in the property `integration.test.projects`; the ones a job of their own runs (the skill-test scenarios, `Jenkinsfile.skilltest`) are in `integration.test.projects.own.job`. The Jenkinsfile stage "Integration Tests" reads the list and runs `mvn verify -Pintegration -pl <the bundles>,<the list> -am`; it fails when a `tests/*.integration.tests` project of the repository is in neither list. A **new integration project** goes in the `<modules>` **and** in `integration.test.projects`.
- **Reports:** both surefire runs use `JUnit5Xml30StatelessReporter` with the physical class name (`package.Class$Nested`), and keep the `@DisplayName` on the test names. Jenkins then groups the tests by package and class; with the display name as class name, the `@Nested` tests landed under `(root)`.

Run unit tests: `mvn clean verify -pl tests/<project> -am`.
Run integration tests: `mvn verify -Pintegration -pl bundles/<the bundle>,tests/<the integration project> -am` (needs the Servoy update site with the node.js bundles, which Jenkins passes with `-Dservoy.url`; run them from Eclipse with the launcher above when developing).
But when developing, use the eclipse MCP tools for running tests as described above instead.

### No cross-repo test-project dependency; "Copy"-suffixed duplicated utility classes

This project's integration tests were meant to depend on servoy-eclipse's shared PDE test-infra base classes (`TestUtilitiesClass`, `ServoyRunnerTestBase`, `DialogGuardRule`, `AbstractTitaniumIntegrationTest`, etc.) via OSGi `Require-Bundle`, instead of duplicating them. **That cross-repo dependency idea has been abandoned for now.** It only ever resolved in a live combined Eclipse workspace (both repos open together); this repo's actual Jenkins/Tycho build has no path to those bundles, since servoy-eclipse's test projects are correctly excluded from `com.servoy.eclipse.feature`'s p2 update site, and standing up a proper publish/consume pipeline for test-only bundles was judged not worth the extra Jenkins infrastructure.

Instead, this project keeps its own duplicate of each shared base class, in `com.servoy.eclipse.developer.mcp.integration.tests`, package `com.servoy.eclipse.developer.mcp.integration.utils`, with a **`Copy` suffix** on every class name:

| Copy (here) | Original (servoy-eclipse) |
|---|---|
| `TestUtilitiesClassCopy` | `com.servoy.eclipse.integration.support.TestUtilitiesClass` |
| `ServoyRunnerTestBaseCopy` | `com.servoy.eclipse.integration.support.ServoyRunnerTestBase` |
| `DialogGuardRuleCopy` | `com.servoy.eclipse.integration.support.DialogGuardRule` |
| `DialogGuardBaseCopy` | `com.servoy.eclipse.integration.support.DialogGuardBase` |
| `DialogExpectationCopy` | `com.servoy.eclipse.integration.support.DialogExpectation` |
| `TestDialogInterceptorCopy` | `com.servoy.eclipse.integration.support.TestDialogInterceptor` |
| `AbstractTitaniumIntegrationTestCopy` | `com.servoy.eclipse.ngclient.ui.integration.AbstractTitaniumIntegrationTest` |

The `Copy` suffix is intentional and permanent - it's not a TODO to remove, it's how both repos' agents recognize "this class must be kept behaviorally identical to its non-`Copy` counterpart in the other repo." **Whenever you change one of these classes, make the matching edit to its counterpart in servoy-eclipse** (same method bodies, same lifecycle behavior) - each class's Javadoc cross-references its counterpart and says so explicitly (some Javadocs still name the counterpart's old package; the class name is the reliable key).

### Convention: where shared PDE integration-test infrastructure lives

Within servoy-eclipse, the shared helpers (event-pump utilities, app-server wait, dialog guard, solution-activation base classes, etc.) live in the plain plugin `com.servoy.eclipse.integration.support` (no tests of its own), and the `.integration.tests` projects **within that repo** depend on it via `Require-Bundle`. That convention does not cross the repo boundary - see "No cross-repo test-project dependency" above for why this repo keeps `Copy`-suffixed duplicates instead, and has no support project of its own. See servoy-eclipse's `AGENTS.md` ("Integration test infrastructure" section) for the rationale before adding new shared infra there.

### Conventions for new Jupiter tests

- `@DisplayName` is allowed on test classes, `@Nested` classes and test methods: it only changes how a test is shown (the reports use the physical class name, see "Maven/Tycho wiring").
- No `public` modifier needed on classes/methods.
- No silent skips (`Assumptions`/`assumeXxx`) - fix setup or fail loudly.
- `@Test(expected=...)` -> `assertThrows(...)`; `@Rule`/`ExternalResource` -> a JUnit 5 extension registered with `@ExtendWith`.
- No structural tests (that a class, method, field or modifier exists or has a signature) and no brittle tests (counting tools, methods or parameters): see `sdd-java-eclipse` `phases/test-gen.md`. For an MCP server, one invariant test over ALL `@Tool` methods (every tool registered, unique names, a description and `@ToolParam` descriptions) instead of counting them.

### SWT dialog guard (JUnit 5 extension)

`DialogGuardRule` is a JUnit 5 extension (`BeforeEachCallback`/`AfterEachCallback`) that fails a test if an unexpected SWT dialog appears (instead of hanging). It is applied via `@ExtendWith(DialogGuardRule.class)` on `DialogGuardBase`; `TestUtilitiesClass` extends `DialogGuardBase`, so every integration test inherits the guard automatically (annotations are inherited by subclasses). Tests that intentionally open a dialog push a `DialogExpectation` via `TestDialogInterceptor.expect(...)` first.

#### Troubleshooting

> **Two-file result + format coverage (SVY-21577 follow-up):** `getFormLayout` never inlines the two heavy parts of a render. The rendered `html` is **always** written to an `htmlFile` (pretty-printed by jsoup, one element per indented line) and the computed-appearance map to an `appearanceFile` (pretty JSON, one node per line); the tool result is only a small envelope of metadata (`form`/`selector`/`viewport`/`window`/`elementCount`), the two absolute file paths and a `guidance` string. This keeps every call cheap in the model's context regardless of form size and lets the agent grep/ranged-read only the element it needs. jsoup (`org.jsoup`, already on the target platform) is imported in `com.servoy.eclipse.developer.mcp`'s `MANIFEST.MF` for the HTML pretty-printer (`FormLayoutInspectionService.prettyPrintHtml`, which falls back to the raw HTML on a parse failure). `FormLayoutToolIntegrationTest`'s `envelopeOf` helper reads both files back, folds them under the `html`/`appearance` keys the assertions use, and asserts: neither part is inlined; both files exist and are pretty-printed (`assertHtmlIsPrettyPrinted` / `assertJsonIsPrettyPrinted` — multiple physical lines + newline-anchored indentation); and the inline `guidance` names both files and carries the required points — absolute paths, pass unchanged (no `../`), pretty-printed/greppable (`assertGuidance`). `FormLayoutStyledRenderIntegrationTest`'s own `envelopeOf` folds just `appearanceFile` back under `appearance`. These fire on every successful render, so they catch a revert of the two-file split or the pretty-printer without being green-for-green. The classes are PDE/Servoy integration and run with `eclipse-pde_runJUnitPluginTests` (or `mvn verify -Pintegration`); still gated by the `/formtemplate` render prerequisite described in their Javadoc.

### JaCoCo code coverage

JaCoCo covers the unit tests (the `.tests` fragments, plain surefire) and the integration tests (the `.integration.tests` projects, the forked workbench). The recipe is a **capture** step (in each test project, configured once in the root `pom.xml`) and a **report** step (in the production bundle), run as two Maven invocations.

**1. Capture - the root `pom.xml`.**
- `jacoco-prepare-agent` writes the `-javaagent:...` string into the property `jacocoArgLine` and sets `destFile` to `target/jacoco.exec`. The plain-surefire `<argLine>` of `pluginManagement` references it as `@{jacocoArgLine}`. This late-evaluation reference is the whole trick: `prepare-agent` only *computes* the string, and surefire adds the agent to the fork only if its own `<argLine>` references that property (a `${...}` reference would be resolved when the pom is loaded, before `prepare-agent` runs, and stay empty). The root declares an empty default (`<jacocoArgLine></jacocoArgLine>`) so a run that does not go through `prepare-agent` still has a valid token.
- `jacoco-prepare-agent-it` (skipped unless `servoy.pde.tests.skip` is `false`) is the agent of the integration tests: for an `eclipse-test-plugin` `prepare-agent` sets **`tycho.testArgLine`** by default, and only the `destFile` is redirected to `target/jacoco-it.exec`. The tycho/jacoco **double indirection** is required: the root defines `<additionalTestArgLine>${tycho.testArgLine}</additionalTestArgLine>` and the `tycho-surefire` `<argLine>` references `${additionalTestArgLine}`. `additionalTestArgLine` holds the *literal* string `${tycho.testArgLine}`, expanded only when the argLine is dereferenced at mojo-execution time, by which point the agent string exists. A direct reference to `${tycho.testArgLine}` is resolved too early and freezes an empty value (the agent never reaches the fork, no exec file is written).
- **Flush caveat.** The agent is in the default `output=file`/`dumponexit=true` mode, so the exec is written when the workbench JVM shuts down **cleanly**. A fork that is hard-killed (e.g. `forkedProcessTimeoutInSeconds` fires) leaves `jacoco-it.exec` at 0 bytes; `merge` skips it harmlessly. If CI ever shows an empty `jacoco-it.exec`, escalate the agent to `output=tcpserver` plus a `jacoco:dump` goal bound to `post-integration-test` rather than relying on the shutdown hook. (The real skill-test scenarios carry no agent: `jacoco.skip` is set in their project.)

**2. Report - the `coverage-report` profile of the root `pom.xml`.** The `report` goal has **no** `classDirectories`/`sourceDirectories` parameters: it only analyzes *the current module's own* `target/classes` + source roots. So the report runs in the module that **owns the production classes** (`-pl bundles/...`). One plugin-level `<configuration>` serves two direct goals: `merge` reads `<fileSets>` (every `tests/*.tests/target/jacoco.exec` and `tests/*.integration.tests/target/jacoco-it.exec`; a missing file is skipped) and writes `target/jacoco-merged.exec`; `report` reads `<dataFile>` (the merged exec) and writes `target/site/jacoco/jacoco.xml` (+ html/csv). A test of one project often exercises classes of another bundle; the exec data for classes that are not in the bundle's `target/classes` is simply ignored by its report. It is a separate step because the production bundle builds *before* the test projects in the reactor order, so the exec files do not exist yet during its own lifecycle.

**3. Run it (from the repo root).** Use `-Dmaven.test.failure.ignore=true` so a pre-existing local-only test failure still lets the build reach the exec-write, and always `-Dtycho.localArtifacts=ignore`:

```
mvn clean verify -Dtycho.localArtifacts=ignore -Dmaven.test.failure.ignore=true \
    -pl bundles/com.servoy.eclipse.opencode,tests/com.servoy.eclipse.opencode.tests,bundles/com.servoy.eclipse.developer.mcp,tests/com.servoy.eclipse.developer.mcp.tests -am
mvn -Pcoverage-report org.jacoco:jacoco-maven-plugin:merge org.jacoco:jacoco-maven-plugin:report -pl bundles/com.servoy.eclipse.opencode     -Dtycho.localArtifacts=ignore -o
mvn -Pcoverage-report org.jacoco:jacoco-maven-plugin:merge org.jacoco:jacoco-maven-plugin:report -pl bundles/com.servoy.eclipse.developer.mcp -Dtycho.localArtifacts=ignore -o
```
For the integration data add a `mvn verify -Pintegration -pl bundles/<the bundle>,tests/<its integration project> -am` run between the first and the second command. Output per bundle: `target/site/jacoco/jacoco.xml` with real covered/missed numbers.

**The report always runs in the production bundle, which is always the `Fragment-Host`** of its `.tests` project (all the unit test projects are fragments): `com.servoy.eclipse.opencode`, `com.servoy.eclipse.developer.mcp` and (no report yet) `com.servoy.eclipse.opencode.skilltest`.

**On CI (Jenkinsfile).** The unit tests run in the main `clean verify` build with the agent attached, so `target/jacoco.exec` is written per `.tests` project. The stage **`Integration Tests`** then runs the integration projects (`-Pintegration`), which write `target/jacoco-it.exec`. The stage **`Coverage Report`** runs *after* it, on purpose, and runs `merge` + `report` in both production bundles (`-Pcoverage-report`), so the published number is **unit + integration** coverage; it publishes the result with `recordCoverage`:

```groovy
sh 'mvn -B -s "$MAVEN_SETTINGS" -t "$TOOLCHAIN" -Pcoverage-report org.jacoco:jacoco-maven-plugin:merge org.jacoco:jacoco-maven-plugin:report -pl bundles/com.servoy.eclipse.opencode,bundles/com.servoy.eclipse.developer.mcp $Dproperties'
// post { always { recordCoverage(tools: [[parser: 'JACOCO', pattern: '**/target/site/jacoco/jacoco.xml']], ...) } }
```

- `recordCoverage` needs the Jenkins **Coverage plugin** on the controller (a "No such DSL method 'recordCoverage'" error means it is missing). It gives the coverage column, trend graph and per-build diff.
- Each stage sits inside the same `when { SKILLTEST_ONLY != 'true' }` guard as the rest and is wrapped in `catchError(buildResult: 'UNSTABLE')`, so a coverage hiccup never fails the whole build.

### Angular webui coverage (Vitest / V8)

The chat UI (`bundles/com.servoy.eclipse.opencode/webui/`) has its own coverage, separate from the Java JaCoCo recipe. It follows the servoy-eclipse Angular pattern (e.g. `com.servoy.eclipse.designer.wpm`): Vitest with the V8 provider (`@vitest/coverage-v8`, already a devDependency), emitting a **Cobertura** report that Jenkins' Coverage plugin reads.

- **`webui/vitest.config.ts`** — referenced from `angular.json` → `test.options.runnerConfig`. It only sets `coverage.reportsDirectory: '../target/coverage'` and `coverage.reporter: ['text-summary','json-summary','lcov','cobertura']`, so the `@angular/build:unit-test` builder keeps providing its own TestBed environment. `reportsDirectory` lands under the **Maven bundle's** `target/` so the build and Jenkins can find `target/coverage/cobertura-coverage.xml`.
- **`webui/package.json`** — a `test:coverage` script: `ng test --no-watch --coverage --coverage-include "src/**/*.ts" --coverage-exclude "**/*.spec.ts" --coverage-exclude "**/*.d.ts" --coverage-exclude "**/main.ts" --coverage-exclude "**/environments/**"`. The include/exclude go on the **CLI**, not in the vitest config — the Angular unit-test builder does not read them from the config file.
- **`bundles/com.servoy.eclipse.opencode/pom.xml`** — a 4th `frontend-maven-plugin` execution (`webui vitest coverage`, `pnpm run test:coverage` run through `npx pnpm@${pnpm.version}`) bound to the `test` phase, `<skip>${maven.test.skip}</skip>`. So a normal `mvn clean install`/`verify` runs the 287 webui tests with coverage; `-Dmaven.test.skip=true` skips them. It also sets `<testFailureIgnore>true</testFailureIgnore>` — the webui equivalent of the Java side's `-Dmaven.test.failure.ignore`: a webui test problem (including `ng test` exiting non-zero on stray unhandled async errors even when every test passes, as seen on CI but not locally) must not fail the whole product build, so the coverage is still produced and the Coverage Report stage still publishes it.
- **`Jenkinsfile`** — a **second** `recordCoverage` in the `Coverage Report` stage's `post`, `parser: 'COBERTURA'`, its **own** `id`/`name` (`vitest-webui`), `ignoreParsingErrors: true`, `sourceCodeRetention: 'EVERY_BUILD'`. It is a separate `recordCoverage` call from the JaCoCo one on purpose: one `recordCoverage` listing mixed/duplicate reports makes the last-parsed one overwrite the others (a lesson from servoy-eclipse), so each project gets its own call with a unique id. `ignoreParsingErrors` guards against istanbul's cobertura reporter emitting duplicate `<method>` elements the parser rejects.

Run it locally from `webui/`: `pnpm run test:coverage` (writes `../target/coverage/`), or through Maven: `mvn test -pl bundles/com.servoy.eclipse.opencode -am -Dtycho.localArtifacts=ignore`. Current coverage is ~72% statements / ~72% lines over the 12 spec files.

### Test-project shape

Every unit test project is a **fragment** of the bundle it tests (`Fragment-Host:`), so it shares the host's classloader, inherits its dependencies and reaches package-private members; the report always runs in the host (see the JaCoCo section). An integration project is a normal bundle (`Require-Bundle:` the bundle under test) that uses the public API only. A fragment cannot be `Require-Bundle`d by another bundle: a helper that two projects share is exported by the fragment that owns it (`Export-Package`) and imported by the other (`Import-Package`), and the importing project's pom puts the owner's `target/classes` on the classpath instead of its signed jar (see the root `pom.xml`, `classpathDependencyExcludes`).

History: `com.servoy.eclipse.developer.mcp.tests` was once a plain bundle (commit `1f3dd4f`, SVY-21284), so that `assistenttests` could `Require-Bundle` the shared `Copy` classes. Those classes now live in `developer.mcp.integration.tests` and `developer.mcp.tests` is a fragment again, with a lean manifest and package-private access.

### Test strategy — prefer plain JUnit + Mockito, keep integration tests for real core collaboration

**Default: test OUR code as a plain-JUnit unit test, mocking the Servoy/Eclipse core at the boundary. Use a full-workbench integration test (the `.integration.tests` project) only when the test genuinely needs the real core.** The forked workbench is slow (minutes to boot) and every integration test pays that cost, so each one must earn it. Crucially: **the behaviour of Servoy/Eclipse core (the persistence model, DLTK, the renderer, JSUnit, the workspace) is tested in servoy-eclipse, not here.** A test in this repo that drives the real core only to re-assert core behaviour is testing the wrong thing in the wrong place — and slowly.

**What "our code" is (unit-test it):** the MCP service/server layer's own logic — parameter validation, active-solution / null guards, name resolution, dispatch/routing, result formatting (the markdown/JSON a tool returns), error and "not found" messages, and pure helpers (offsets, path logic, parsing). This is reachable with a mocked model and no workbench.

**The seam + Mockito pattern (pilot: `CodeAnalysisService` / `CodeAnalysisServiceTest`).** Services grab the model via the static `ServoyModelManager.getServoyModelManager().getServoyModel()`. To make that injectable, extract a tiny protected seam and call it instead:
```java
protected IDeveloperServoyModel getServoyModel() {
    return ServoyModelManager.getServoyModelManager().getServoyModel();
}
```
The test subclasses the service, overrides `getServoyModel()` to return a Mockito mock of `IDeveloperServoyModel` (an interface), and stubs the core objects it hands back (`ServoyProject`, `Solution`, `Form`, …) to return empty/null **at the boundary** — just enough to drive our branches. We never assert on core behaviour; we assert on what our code does with it. Mockito is on the target platform (`mockito-core`, `mockito-junit-jupiter`, `objenesis`, `byte-buddy`, `byte-buddy-agent`, mirrored from the servoy-eclipse master target); the `.tests` MANIFEST imports `org.mockito`, `org.mockito.stubbing`. Mockito 5's default inline mock-maker can stub the concrete core classes (it self-attaches its agent; a harmless JDK-21 warning). Keep this a small, behaviour-preserving production change (a getter). Adding a package-scoped constructor so a test can inject a mock, or making a member package-private when the test cannot reach the code through the public method, IS allowed and preferred over reflection; see "Test classes: same package, mocks, minimal reflection" below. Reflection is the last resort only: first package access / constructor injection / a seam + mock, then the public API (also one or two classes up); when reflection remains, the reflective helper carries a comment justifying why none of those worked. Do not copy reflection from existing tests — many of them predate this rule. Never use reflection on a member that is already accessible, and NEVER set a `final` field by reflection.

#### Test classes: same package, mocks, minimal reflection

Rules for every new or changed test (all Java test bundles):

1. **Put the test class in the SAME package as the class under test** (the `.tests` fragment shares the host's classloader), so it can use package-private members directly: `ShutdownDiagnosticsTest` is in `com.servoy.eclipse.opencode`. NOT in a `plainjunit` subpackage and NOT behind a `...Access` bridge class. An integration test goes in `<that package>.integration` of the bundle's `.integration.tests` project. The project decides which run a test belongs to; the build runs every class of the project that carries Jupiter test annotations, so nothing needs to be registered and no `includes` need to be kept in step.
2. **Make production code testable instead of reflecting into it.** Prefer, in this order: a package-private constructor / factory that takes the collaborators (constructor injection of mocks), a `protected`/package-private seam method that wraps a static call, then package-private visibility on a method/field/nested type, only when the test cannot reach the code through the public method (`private` stays the default). These three are the closed list of the SDD test-gen phase: they need no approval, and anything else (moving logic into a new method, a changed signature) means stop and ask. Never widen anything to `public` just for a test.
3. **Reflection only as a last resort, and never to set `final` fields** (it breaks on newer Java). If you think you need it, first try 2. A remaining reflective helper carries a comment saying why constructor injection / seam / package access did not work.
4. **Mock aggressively.** Many integration tests can be unit tests with mocks (Mockito); see the test strategy above. Only keep an integration test for a real render, runtime, DLTK, database or workspace path.
5. **Test against compiled classes, not jars.** The parent pom signs every module jar (`maven-jarsigner-plugin`). A test class in a production package is unsigned, and the JVM refuses to load an unsigned class into a package whose other classes come from a signed jar (`SecurityException: signer information does not match signer information of other classes in the same package`). The root `pom.xml` therefore makes every `.tests` project load the host bundle's `target/classes` and exclude its jar (`classpathDependencyExcludes` + `additionalClasspathElements`); a `.tests` pom only sets `test.host`.

**When a test MUST stay an integration test** — it needs at least one of these *real* things, which cannot be honestly mocked without rebuilding the core:
- a real `FlattenedSolution` / persistence model walked or mutated (form inheritance, relations, valuelists, rename/duplicate that lands on disk/model and is then asserted);
- a real render / embedded browser (`/formtemplate`, FormLayout, FormPreview, show-form-in-browser);
- a real JSUnit / SmartClient / debug runtime launch;
- real DLTK resolution against real `.js` sources (script context, call-hierarchy offsets, script resolver);
- a real database / app-server, real workspace resources, Eclipse markers/quick-fixes, local history.

**When to split a test:** if an integration test today asserts BOTH a guard/validation/formatting detail AND the real end-to-end result, move the former to a unit test (mock seam) and keep a thin integration happy-path for the latter. Net effect: far fewer workbench starts, much faster CI, same real coverage (unit + integration are merged into one JaCoCo report — see the JaCoCo section).

**Heuristic inventory of the `developer.mcp` integration tests** (confirm per class when you actually tackle it — the final call is made by reading the test body, not the name):
- *Stay integration (real render / runtime / model-mutation / DLTK / db):* `FormLayout*`, `FormPreviewServiceTest`, `ShowFormInBrowserIntegrationTest`, `FormInteractiveElementsIntegrationTest`, `FormSpecBehaviourIntegrationTest`, `JSUnitRunner*` / `RunTestMethodIntegrationTest` / `AddTestMethodIntegrationTest` / `CreateTestFileIntegrationTest`, `CypressFormTestingIntegrationTest`, `CreateArtifactsIntegrationTest` / `CreateSolutionIntegrationTest` / `CreateFormEventsWiringIntegrationTest`, `RenamePersistIntegrationTest`, `PersistDuplicateIntegrationTest`, `DatabaseToolsIntegrationTest`, `SecurityToolsIntegrationTest`, `MenuToolsIntegrationTest`, `ScriptContextServiceIntegrationTest` / `CodeContextServiceIntegrationTest` / `ServoyScriptResolverIntegrationTest`, `CodeAnalysisIntegrationTest`, `FormNavigationGraphServiceIntegrationTest` / `GetNavigationPathIntegrationTest`, `ServoyMediaServer*IntegrationTest`, `ServoyWpmServerIntegrationTest`, `ServoyI18nServerIntegrationTest`, `ServoyGitServerIntegrationTest`, `ContextServerHistoryIntegrationTest`, `RunningClientExecutionIntegrationTest`, `E2EToolsIntegrationTest`, `ServoyIdeServer*IntegrationTest`.
- *Split — move guards/validation/dispatch/formatting to unit, keep a thin real happy-path:* the `*Server*` wrappers (`ServoyDevServer*`, `ServoyCoderServerIntegrationTest`, `ServoySolutionServiceIntegrationTest`, `ValidationToolsIntegrationTest`, `DocumentationToolsIntegrationTest`), and the own-logic portions of the services above (as done for `CodeAnalysisService`).
- *Already has the pure parts as plain JUnit* (leave the integration test for the real path): `GitService*` (temp-repo), `CodeEditingService*`, `FormNavigationGraph`/`NavigationGraph` algorithm, `FormSpecModelBuilder*`, `HandlerEffectRecognizer`, `ResolvedElementsProcessor`, the `*ValidatorService` classes, `FormLocatorService`.

Roll this out per service/server as its own reviewed change (production seam + unit tests), not in one sweep — each needs the seam + a mock and a check that the integration test still covers the real path.

#### The governing principle: here we test Copilot, not Servoy core

This repository's tests exist to test **Copilot's own code** — the MCP service/server layer: parameter parsing, dispatch/routing, validation and guards, result/JSON/markdown formatting, error and "not found" messages, and pure helpers. **Servoy core is a mocked dependency, not a thing we test here.** The persistence model, DLTK, the renderer, JSUnit, the workspace, the spec providers — their real behaviour is tested in **servoy-eclipse**. A call this repo makes against Servoy core inside an integration test is, conceptually, a test that *should live in servoy-eclipse*, not here: if you find yourself asserting what the core did (the column really got the right type, the relation really resolved), that assertion belongs in core's own suite.

So the balance is deliberate and lopsided: **the large majority of tests are plain-JUnit unit tests with Servoy core mocked at the boundary, and only a small, hand-picked set of happy-flow integration tests exercise the genuinely-unmockable end-to-end paths** (one real render, one real solution activation, one real table create, one real git working tree, one JSUnit launch — enough to prove the wiring, not to re-test core). When you add coverage, the default question is "can I reach this branch by mocking core?", and the answer is usually yes.

#### The mock boundary is WIDE — do not stamp a class "integration" too early

The costly mistake is to look at a class, see "debug" / "render" / "workspace" / "DLTK", and declare it integration-only. **Before concluding that, check one thing: are the core objects the code touches Java *interfaces*, reached through a *static or a lookup* you can seam?** If yes — and they almost always are — the class is unit-testable: seam the static, hand back a Mockito mock of the interface, and drive every own-logic branch. What Copilot does *with* the console/editor/marker/thread/variable is our code; whether Eclipse really produced them is core's.

Nearly everything Copilot reaches is an interface and therefore mockable — proven on these classes that first *looked* like integration:
- **Workspace/resources:** `IWorkspaceRoot`/`IProject`/`IResource`/`IContainer`/`IFolder`/`IFile`/`IMarker` → seam `getWorkspaceRoot()`/`findMarkers()` (ProjectService 0→74%, WorkspaceService 19→64%, IdeStateService 0→82%).
- **Console/editor:** `IConsoleManager`/`IConsole`/`TextConsole`/`IEditorPart`/`ITextEditor`/`ITextSelection` → seam `getConsoleManager()`/`getActiveEditor()` (IdeStateService).
- **Debug + DLTK:** `IThread`/`IStackFrame`/`IVariable`/`IBreakpoint` and the DLTK script-debug interfaces `IScriptThread`/`IScriptStackFrame`/`IScriptEvaluationEngine`/`IScriptValue` → seam `findFirstSuspendedThread()` (+ make `sleep()`/the poll-timeout getters overridable so the async observation loops resolve on the first poll with no real waiting). A *faked suspended thread* unit-tests resume/step/eval/setVariable end to end — **no running debugger needed** (DebugInspectionService 1→48%).
- **Model/registry/spec:** `IDeveloperServoyModel`, `IServerManagerInternal`/`IServerInternal`, `WebObjectSpecification`/`PropertyDescription`/`SpecProviderState` (ServoyDevServer, the artifact/persist services, FormPreviewService).

The only things that genuinely stay integration are where the *behaviour itself is the thing* and cannot be faked without rebuilding it: the real browser render pixels, the live DBGP evaluate against a running VM, the real workspace file I/O and the `TextSearchEngine` run. Even then, the class's *own* parse/dispatch/format/guard logic around those calls is unit-covered; only the one live call stays out.

#### New tests default to unit; integration shrinks to a thin drift canary

For any NEW work: write the plain-JUnit-with-mocks test FIRST and make it cover as much own logic as the seams allow — that is where coverage comes from. Then ask whether a *single, simple* integration test is still warranted, and keep it deliberately minimal: its job is no longer coverage, it is a **canary** that one real end-to-end path still works, so we notice if Eclipse/DLTK/Servoy core drifts from what the unit tests mock (a changed `getEvaluationEngine()` signature, a different `IScriptEvaluationResult` shape, a renderer or marker-API change). One happy path per concern is enough; the exhaustive branch/option/error matrix belongs in the unit tests. This means the integration suite should get **smaller and simpler over time**, not larger — as own logic moves to units, delete or thin the integration tests that only re-assert core behaviour, leaving one canary each. When a class is blocked from mocking because a core type is `final`/unmockable, that is a servoy-core Jira case to make it mockable (see below), not a reason to write more integration.

#### The seam is the default, not a special case

Every place Copilot code reaches into Servoy core through a **static** — `ServoyModelManager.getServoyModelManager().getServoyModel()`, `ApplicationServerRegistry.get...()`, `ResourcesPlugin.getWorkspace()` — is a wall between the tool body and a unit test. The default fix is to put that static behind a tiny overridable `protected` seam that returns the core interface, and call the seam everywhere instead:

```java
protected IDeveloperServoyModel getServoyModel() {
    return ServoyModelManager.getServoyModelManager().getServoyModel();
}
```

**Canonical example: `ServoyDevServer`** — its 18 `ServoyModelManager.getServoyModelManager().getServoyModel()` grabs were replaced by one `getServoyModel()` seam (behaviour-preserving; the default impl returns the real active model, so runtime and the integration tests are unaffected). A plain-JUnit test then subclasses the server, overrides `getServoyModel()` to return a Mockito-mocked `IDeveloperServoyModel`, stubs the `ServoyProject`/`Solution`/`UserManager`/modules it hands back, and drives the **model-side** of every tool body (`createRelation` join-type/auto-detect, `createValueList` type variants, the security and menu model walks) without a workbench. Before the seam those branches were "integration only"; after it they are ordinary unit tests. Add the same kind of seam for the other core statics (`ApplicationServerRegistry`, `ResourcesPlugin`) whenever a tool body needs one; For a collaborator the server creates itself (e.g. `artifactService`), add a constructor that takes it or a `protected` method the test can override. Never set a `private final` field by reflection (it stops working on newer Java). Keep it a small, behaviour-preserving production change.

#### Making Servoy core more mockable (raise a case, don't contort the test)

Sometimes core can't be mocked cleanly: a `final` class (e.g. `FormSpecModel`), `final` getters (e.g. `DefaultProblem`), or an awkwardly-typed accessor (`PropertyDescription.getType()`). When that blocks a unit test, the right move is **not** to hack around it here (no bytecode tricks, no contorted real-instance construction just to satisfy a mock) — it is to **raise a Jira case against Servoy core** to make the type mockable (an interface, a non-final method, a factory seam). Until then, cover what you can with the mockable part and leave the rest to the thin integration happy-path, and note the limitation in the test. The goal is that core becomes progressively easier to mock, so this repo's tests stay fast and core-free.

#### Running the integration tests locally

The full-workbench integration tests need a real Servoy **application server** (Tomcat + drivers + solution activation); on CI the Jenkinsfile extracts one from a tarball, but locally you must supply one. Point the integration profile's expected location at a real install with a junction, then run Maven (or the Eclipse PDE runner):

```
# one-time: junction the extract dir the integration profile expects at a real install
mklink /J tests\com.servoy.eclipse.developer.mcp.integration.tests\testresources\servoy_lts_extracted  D:\installs\<version>

# mvn — MUST list the production bundle in -pl (not just -am) so the tests compile against the
# reactor bundle, not the older published one; scope with -Dtest to one class while iterating
mvn clean verify -Pintegration -pl bundles/com.servoy.eclipse.developer.mcp,tests/com.servoy.eclipse.developer.mcp.integration.tests -am \
    -Dtycho.localArtifacts=ignore -Dmaven.test.failure.ignore=true -Dtest=<SomeIntegrationTest>
```

The junction (`servoy_lts_extracted`) is a local build-artifact path — do **not** commit it (CI makes its own). The Eclipse PDE runner (`eclipse-pde_runJUnitPluginTests`, launcher `PDEIntegrationTestsBaseCopy-lts_2026`) is faster for a single class once warm, but the launcher must have `automaticValidate=false` (otherwise a modal validation dialog about optional OS-specific target fragments blocks every headless launch) and an empty `TESTNAME` (otherwise a stale single-method selector baked into the launcher makes the runner look for that method in whatever class you pass and find nothing). Both base launchers here (`-lts_2026`, `-release`) carry those two settings; keep the servoy-eclipse `PDEIntegrationTestsBase.launch` in sync.

---

## 1c. Resolving solution objects — ALWAYS use the flattened solution

When a tool (or any feature code) needs to look up a **root object of the active solution** — a
form, relation, valuelist, menu, media, scope/global, etc. — it MUST resolve it against the
active project's **editing flattened solution**, NOT the active solution's own editing solution.
A Servoy solution is almost always a main solution plus **modules**, and most of a project's
forms/relations/valuelists live in those modules. Looking up only in the active solution's own
objects wrongly reports things as "not found" whenever they live in a module — and the Servoy
runtime, the designer, and the `/formtemplate` render route all operate on the flattened
solution, so a tool that doesn't will be inconsistent with everything else.

**Do this:**
```java
ServoyProject activeProject = ServoyModelManager.getServoyModelManager().getServoyModel().getActiveProject();
FlattenedSolution fs = activeProject.getEditingFlattenedSolution(); // includes all modules
Form form = fs.getForm(formName);          // and fs.getRelation(...), fs.getValueList(...), fs.getMedia(...), etc.
```

**Not this:**
```java
activeProject.getEditingSolution().getForm(formName);   // active solution ONLY — misses module objects
activeProject.getSolution().getForm(formName);          // same problem, and not the editing copy
```

Notes:
- `ServoyProject.getEditingFlattenedSolution()` (no-arg) is the direct call — do not route back
  through `ServoyModelManager...getServoyModel().getEditingFlattenedSolution(editingSolution)`
  when you already hold the `ServoyProject`.
- Use the editing/flattened variants (not the runtime `getFlattenedSolution()`), since developer
  tools inspect the in-workspace editing state.
- The read-only lookup helpers on `FlattenedSolution` (`getForm`, `getRelation`, `getValueList`,
  `getMedia`, `getScriptCalculation`, iterators, etc.) are the right entry points.

---

## 2. Prioritize Eclipse MCP Tools Over Standard Tools

Since this workspace is a complex, multi-project Eclipse environment, **always prioritize Eclipse-specific MCP/PDE tools** over standard, general-purpose command-line or filesystem tools. This ensures that the Eclipse index, builder, and classpath are kept in sync.

> **Exception — the Angular frontend (`com.servoy.eclipse.opencode/webui/`):** this subtree is a standalone Angular project, not Java/JDT/OSGi. The Eclipse tools below do **not** apply there. Use the `angular-cli_*` MCP tools, the generic `read`/`write`/`edit`/`grep`/`glob` file tools, and `pnpm`/`vitest`/`ng` via `bash` instead. Everything in this section is about the Java bundles.

> **Structured results and errors (SVY-21784):** the text content part of a tool result is NEVER changed by this; `structuredContent` is added next to it by `McpServerFactory.structuredOf`, with no per-tool flag. (1) A tool whose returned text is a JSON object (or that returns `McpToolResult.withStructured(text, object)`) also returns that object as `structuredContent`. (2) ANY returned text starting with `Error:` also returns `structuredContent = {status:"error", diagnostic:{code,message,retryable}}`, with `code` a `DiagnosticCode` (`RESOURCE_NOT_FOUND`, `RESOURCE_ALREADY_EXISTS`, `INVALID_ARGUMENT`, `NO_ACTIVE_SOLUTION`, `PRECONDITION_FAILED`, `INTERNAL_ERROR`) derived from the message wording in the single `McpServerFactory.classify` method; `retryable` is true only for a timeout or an interrupted run (`isRetryable`). Thrown exceptions and parameter-validation errors keep `isError=true` and carry the same envelope. A RETURNED error sets `isError=true` only when it is a real failure, `INTERNAL_ERROR` or `INVALID_ARGUMENT` (`isFailure` / `isFailureEnvelope`); the expected answers (`RESOURCE_NOT_FOUND`, `RESOURCE_ALREADY_EXISTS`, `PRECONDITION_FAILED`, `NO_ACTIVE_SOLUTION`) stay normal results the caller acts on. Consumer impact: opencode throws on `isError` and drops `structuredContent`, so inside Code Mode a real failure throws (message = the error text) while an expected answer returns the `{status:"error"}` object; the skill4servoy `mcp-tooling.md` documents this. (3) A tool that returns structured content MUST say so in its `@Tool` description with a `Returns:` line mentioning `structuredContent` (the description is the one channel that reaches the model in both direct calls and Code Mode; opencode shows the model only the text part of a direct call, while Code Mode gives a script the structured object). `StructuredToolDescriptionTest` lists the structured tools and fails when one lacks that line: add a new structured tool there. Phase 2 builds the data next to the existing text in the service (`McpToolResult.withStructured`), keeping the old `String` method as a thin `...Result(...).text()` wrapper; done so far: git `gitStatus`/`gitLog`/`gitBranch`/`gitTagList`/`gitRemoteList`/`gitStashList`/`gitListRepositories` (record shapes follow upstream AssistAI's git responses); servoy-workspace (ide) `getFileInfo`/`readFileRanges`/`readFileContext`/`getFileOutline`/`findFiles`/`fileSearch`/`fileSearchRegExp`/`searchAndReplace`/`listProjects`/`getProjectLayout`/`getProjectProperties`/`getCompilationErrors`/`getClassOutline`; servoy-model (dev) `getTarget`/`listTables`/`getTableInfo`/`executeSQL`/`listUsers`/`getFormSecurity`/`generateUUID`/`listMenus`/`getMenuStructure`; servoy-packages (wpm) `searchPackages`/`getAvailableWebPackages`/`getInstalledPackages`/`getComponents`; `i18n_listTables`/`i18n_searchMessages`; servoy-test `listFormTests`/`listE2ETests`/`findForm`; servoy-history `listCachedResources`/`getCacheStats`/`getFileHistory`; servoy-debug `debugStatus`/`debugGetVariables`. Build the map with `McpToolResult.fields(k, v, ...)`. Tests read a tool's text with `McpToolResult.textOf(...)` whatever it returns, and the per-server return-type contracts accept `String` or `Object` (the latter for a structured tool). Deliberately text-only: action/command tools (create/rename/delete/commit/run/launch/step/...), whose result is a one-line confirmation or an `Error:`; diffs, file and source content, logs, console, test-run reports and free text (validation, documentation, JSDoc, prose answers); the time and memory tools. Tools returning prose, diffs, logs or file content stay text-only; file-content tools keep the raw text as `content[0].text`. No `outputSchema` yet.

> **Writing an MCP tool that returns an image (not just text):** `@Tool` methods normally return a `String`, which `McpServerFactory` wraps in a single `TextContent`. To also attach an image, return an `com.servoy.eclipse.developer.mcp.McpToolResult` (`{ text, imageData(base64), imageMimeType }`, via `McpToolResult.withImage(...)`) — the factory expands it into a `TextContent` **plus** an `ImageContent`. Any other return type keeps the original single-`TextContent` path, so this is backward-compatible. The `servoy-form_getFormLayout` tool uses this to attach a rendered-form screenshot (captured via `IBrowser.captureScreenshot()` — which, unlike `IBrowser.evaluate()`, must run **off** the SWT display thread). Whether the model receives the image depends on the MCP client forwarding `ImageContent`; the custom Angular chat UI does not yet render image tool-parts inline.

### How to call the Eclipse tools: Code Mode only

`eclipse-ide`, `eclipse-coder`, `eclipse-git`, `eclipse-pde`, `eclipse-context` (and `eclipse-runner`, `time`, `angular-cli`) are **Code Mode only**. They are NOT normal tool calls: you reach them from inside an `execute` script as `tools["eclipse-ide"].getCompilationErrors({ ... })`. Only `memory_*` is a normal direct tool. Every `eclipse-ide_foo` / `eclipse-coder_foo` name in this file means `tools["eclipse-ide"].foo` / `tools["eclipse-coder"].foo` inside `execute`.

Code Mode is the reason to prefer these tools, not an obstacle: one script can call several tools, filter the result in JavaScript and return only what matters, so the context stays small.

```js
// edit + verify in ONE call; only the compile result comes back
await tools["eclipse-coder"].replaceString({ projectName, filePath, oldString, newString });
return await tools["eclipse-ide"].getCompilationErrors({ projectName, resourcePath: filePath });
```

Finding a tool: the catalog lists namespaces, not every tool. Call `search("findReferences")` inside `execute` to get the exact signature, and never guess names or parameters (most parameters are typed `string`, e.g. `maxDepth: "3"`).

**Use this instead of the built-in tool, for Java (not `webui/`):**

| Instead of | Use |
|---|---|
| `read` | `tools["eclipse-ide"].readProjectResource` (`projectName`, `resourcePath`, `startLine`, `endLine`) |
| `write` | `tools["eclipse-coder"].createFile` / `replaceFileContent` |
| `edit` | `tools["eclipse-coder"].applyPatch` / `replaceString` / `insertIntoFile` / `deleteLinesInFile` |
| `grep` for a symbol | `findReferences` (all usages), `getMethodCallHierarchy` (callers/callees), `getTypeHierarchy` (super/subtypes) |
| `glob` / `grep` for a class or method | `searchTypes` / `searchMethods`; orientation: `getWorkspaceOverview` / `getPackageSummary` |
| shell `git` | `tools["eclipse-git"].*` |
| shell test commands | `eclipse-ide` `runJUnitTests` (`className` / `methodName`); `eclipse-pde` `runJUnitPluginTests`; poll with `getOperationStatus` |
| Maven run only to see coverage of a class | `runJUnitTests` / `runJUnitPluginTests` with `withCoverage: "true"` (per-file uncovered lines) |
| manual rename | `tools["eclipse-coder"].refactorRename*` / `refactorMoveJavaType` |

Rules of thumb:
- `grep` is for plain text, config values and non-Java files. A question about a Java symbol ("who calls this", "where is this used") goes to `findReferences` or `getMethodCallHierarchy` first, because they answer it exactly and in one call.
- After every Java change, run `getCompilationErrors` in the **same script** as the edit, and apply `executeQuickFix` when it fits (section 4).
- At the start of a session call `memory_listMemories`.

### Build, problems, logs and test runs (`eclipse-ide`)

- **Build:** `buildWorkspace` (`buildKind`, optional `refreshBeforeBuild`) builds the workspace and reports problems; `cleanProjects` cleans and rebuilds the named projects.
- **Only the new problems:** call `markProblems` before your change, then `getCompilationErrors` with `sinceMark: true` to see just the problems introduced since the mark.
- **Eclipse error log:** `getErrorLogStatus`, `markErrorLog` then `getErrorLog` with `sinceMark: true` (`severity`, `includeStack` filter), `clearErrorLog`. Mark before launching or testing, then read the log to catch exceptions the Developer logged.
- **Console:** `getConsoleOutput` (`consoleName`, `maxLines`, `includeAllConsoles`) reads console output of launched applications and Maven builds.
- **Past test runs:** `listTestRuns` and `getTestRunResults` (`runId` or `file`) re-read the results of earlier runs without re-running. `findTestNGTests`/`runTestNGTests` exist but this repo uses JUnit 6 only.
- **Editor / project state:** `getCurrentlyOpenedFile`, `getEditorSelection`, `openFile` (open a file at a line/column), `listProjects`, `openProject`, `closeProject`, `deleteProject` (destructive: ask first). `exportJar` (`projectNames`, `outputPath`) exports projects to a jar.
- **Git:** `eclipse-git` also has `gitRemove` (stage a deletion).

### Edit safety parameters (`eclipse-coder`)

`replaceString`, `applyPatch`, `applyTextEdits`, `insertIntoFile`, `deleteLinesInFile`, `replaceFileContent` and `normalizeLineDelimiters` accept `preview` (show the result without writing it) and `expectedModificationStamp` (the edit is rejected if the file changed since you read it, so it will not overwrite a concurrent edit by the user or another tool). `applyPatch` also accepts `showDialog`. When `oldString` of `replaceString` occurs more than once, narrow it with `startLine`/`endLine` or pick a match with `occurrence`/`occurrenceIndex`. `refactorRenameJavaElement` locates the element by `filePath` + `line` + `column` and has `updateReferences`, `updateTextualOccurrences` and `updateGettersAndSetters`; `refactorChangeMethodSignature` can also rename the method, change `visibility`, add or remove exceptions and keep the old method as a delegate.

### Refactoring
- **Use `eclipse-coder_refactorRenameJavaType`** to rename classes, interfaces, enums, or records — this updates all references across the workspace.
- **Use `eclipse-coder_refactorRenamePackage`** to rename packages — updates all package declarations and references.
- **Use `eclipse-coder_refactorMoveJavaType`** to move types between packages.
- **For method, field, and variable renames:** use `eclipse-ide_findReferences` first to find all usages, then apply the rename consistently. Prefer Eclipse refactor tools over manual find-and-replace to ensure all references are updated correctly.

### Navigation & Discovery Tools

For quick codebase orientation and type/method lookup, use the JDT-powered search tools:

- **`eclipse-ide_searchTypes`** — Fuzzy type search via JDT SearchEngine. Supports wildcards (`*Payment*`), CamelCase (`PS` → `PaymentService`), prefix, and package-qualified patterns. Equivalent to Eclipse's Open Type (Ctrl+Shift+T). Use this instead of grep/glob when looking for a class by partial name.
- **`eclipse-ide_searchMethods`** — Method name search with the same pattern support, plus optional declaring type filter. Use when you need to find where a method is defined without knowing the full class name.
- **`eclipse-ide_getPackageSummary`** — Returns each type's name, kind, Javadoc first sentence, method/field counts, and interfaces for a package — a table-of-contents in one call. Use to quickly understand what a package contains.
- **`eclipse-ide_getWorkspaceOverview`** — High-level architectural map of projects → packages → type names for immediate orientation. Use as the first step when exploring an unfamiliar part of the codebase.

### Browser Abstraction — never depend on Chromium directly

The embedded browser view supports two backends (SWT `Browser` and Equo Chromium). **Never** reference `com.equo.chromium.swt.*` (or `org.eclipse.swt.browser.Browser`/`BrowserFunction`) directly from feature code, and never do `instanceof` checks against the concrete browser type or call `IBrowser.getBrowserInstance()` to reach the underlying object.

- **Always** go through the `com.servoy.eclipse.ui.browser.IBrowser` interface (`setUrl`, `setText`, `execute`, `addBrowserFunction`, etc.).
- To call back into Java from injected JavaScript, use `IBrowser.addBrowserFunction(String name, IBrowserFunction function)` — the SWT/Chromium `BrowserFunction` is created inside the backend-specific wrapper (`SwtBrowserWrapper` / `ChromiumWrapper`), so callers stay backend-agnostic.
- If `IBrowser` is missing a capability you need, **add it to the interface** (and to both wrapper implementations in `com.servoy.eclipse.ui`) rather than reaching around the abstraction. This keeps the hard Chromium dependency confined to `com.servoy.eclipse.ui` and out of the opencode bundle's manifest.

---

## 3. Commit Message Convention `[ai]`

To maintain clarity and transparency about the origin of codebase changes, any Git commit consisting primarily of AI-generated or AI-assisted changes must follow this rule:
- **The commit subject line must end with ` [ai]`** (case-insensitive, space followed by bracketed `ai`). Examples: `Fix NullPointerException during client initialization [ai]` or `Implement support for modern TLS protocols in server connection [ai]`
- **Commit messages for cases:** When a commit is related to a Jira case, the case number (e.g. `SVY-123`, `SVYX-456`, `SERVOY-293`) must be included in the commit subject line. Example: `SERVOY-293 fix NPE in WAR export copyRequiredBundles [ai]`

---

## 4. Post-Modification Compilation & Quick-Fix Loop

After making any code modifications or creating files using the Eclipse MCP tools, you must execute a self-verification compile loop:

1. **Check for errors:** Call `eclipse-ide_getCompilationErrors()` immediately to check the build state. Pair it with an earlier `markProblems` and `sinceMark: true` to isolate your own errors.
2. **Review quick fixes:** If any compilation errors are introduced or identified, look at the returned quick fixes list.
3. **Apply quick fixes:** If a quick fix is applicable and safe, immediately apply it using `eclipse-ide_executeQuickFix` by passing the corresponding `markerId` and `proposalIndex`.
4. **Re-check:** Verify compilation again to ensure the workspace is clean.

---

## 5. Spotbugs Error Resolution

Spotbugs is used to find bugs in Java code. You must pay special attention to Spotbugs issues:
- **Identify Spotbugs Errors:** Spotbugs errors of the **two highest severity levels** are treated as blocking errors.
- **Proactive Fixing:** Always try to fix these Spotbugs errors in any new or modified code to keep the codebase robust and clean.

---

## 5b. Pushing: straight to `master`

This repository works directly on `master`:
- Push commits straight to `master` (after the user approved the commit/push, see the Pre-Commit Checklist). Do **NOT** create feature branches just to push, and **NEVER** create pull requests unless the user explicitly asks for one.
- If the push is rejected as non-fast-forward, `git pull --rebase --autostash origin master` and push again. Never force-push.
- This overrides any generic "always push to a new branch" default.

---

## 6. Pre-Commit Checklist

Before creating any Git commit, the following steps are **mandatory**:

1. **Check compilation errors:** Call `eclipse-ide_getCompilationErrors()` and ensure there are ZERO errors. Do NOT commit with compilation errors.
2. **Show the commit to the user:** Always present the proposed commit message and list of staged files to the user BEFORE committing. Wait for explicit user approval ("go", "yes", "commit") before executing the commit.
3. **Never commit without user confirmation.** Even if the user said "commit" earlier in the conversation, always show what will be committed first.

---

## Jira

For anything Jira — reading, creating, updating, commenting on, linking, searching (JQL),
assigning or transitioning issues — load the **`servoy-jira`** skill and follow its
instructions. It holds the connection details (base URL, `ATLASSIAN_AUTH_BASIC` auth), the
per-OS command recipes and the ADF templates. Always load the skill first rather than
hand-rolling the REST calls.

---

*Thank you for keeping the Servoy Copilot codebase healthy, compilation-error free, and highly consistent!*
