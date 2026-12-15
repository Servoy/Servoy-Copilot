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
- **Key Focus:** Installs a PINNED exact version of the `@opencode/cli` npm package (currently `2.5.1`; since 2.4.1 the `subagent` tool always runs in the background — its tool part completes immediately and the child's result arrives as a synthetic `<background-result ...>` message; a failed tool is the `session.tool.failed` bus event), starts the opencode HTTP server on a free port, serves the bundled Angular app in the embedded browser view, and merges MCP endpoint contributions from other bundles into `opencode.json`.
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
  | `McpConfigWriter` | Collects `IMcpEndpointProvider` contributions via extension point and merges them into `opencode.json` using Jackson; matches on URL (not server name) to avoid duplicates |
  | `IMcpEndpointProvider` | Extension point interface — implementors return MCP endpoint URLs and optional auth token |
  | `ProviderConfigWriter` | Writes `GENAI_API_KEY` env var and ensures `$schema` in `opencode.json` |
  | `SkillsZipExtractor` | Extracts `SERVOY_SKILLS_ZIP` into `~/.servoy/opencode/`; updates `AGENTS.MD` in project root with runtime Servoy/Postgres versions and database names |
  | `OpenCodeUtil` | Static helpers: `getActiveProjectPath()` (solution-only: active project path, walks up to git root, `null` without a solution) and `resolveWorkingDirectory()` (active solution path, else the Eclipse workspace root returned as is, not git-walked; `null` only if the workspace is unavailable). Fallback caveats: the codebase-index plugin may write `.opencode/index` into the workspace root; no `AGENTS.MD` is written and `OpencodeIndexIgnorer` is not run for it (`applyPerSolutionSetup` only takes a solution path). All fallback logic sits in `fallbackWorkingDirectory()` so it can be changed in one place |
  | `OpencodeChatServlet` (`.tomcat`) | Backend-for-frontend (BFF) servlet mounted at `/servoy_ai/*` on the embedded Tomcat. Serves the built Angular app from `/webui-dist/` (with SPA fallback + hashed-asset caching) and proxies opencode's HTTP + SSE API under `/servoy_ai/rest_api/**`, always overwriting the directory with the working directory supplier's value (active solution path, else the workspace-root fallback; the 409 "no active solution" guards remain only as a last resort when even the fallback cannot be resolved) (client `directory` query param, `x-opencode-directory`/`authorization` headers and body `location` never reach opencode) and holding requests behind a readiness gate while opencode starts. Refuses every `rest_api/**/fs/**` path with 403 (`isBlockedApiPath`). Also serves the read-only workspace file reader `GET /servoy_ai/file?path=<relative>` (GET/HEAD only, loopback Host / same-origin checks, JSON contract 200/400/403/404/409/413/415/500) via `WorkspaceFileReader`, the security boundary: real-path containment in the working directory (git root of the active project, else the workspace root), denylist `.git` and `~/.servoy`, lexical Windows/UNC/ADS/device-name rules, 2 MiB text-only limit. Honest limit: the local proxy as a whole (including the prompt/shell API) has no authentication of its own; only `/file` gets the extra Host/Origin/Sec-Fetch-Site checks, so any local process can still use the proxy |
  | `ServicesProvider` (`.tomcat`) | Registers the servlet instance mapped to `/servoy_ai/*` on the Servoy web server |

- **State directory:** `{eclipse-state}/opencode/` — contains `package.json`, `node_modules/`, `package_copy.json` (version sentinel), `.fullygenerated` (install marker).
- **Config directory:** `~/.servoy/opencode/` — contains `opencode.json` (MCP + provider config) and extracted skills zip content.
- **Update strategy:** The `@opencode/cli` version is PINNED to an exact version in `opencode/package.json` (no `^`/`~`) on purpose — opencode ships breaking API changes in patch releases, so there is **no** auto-`npm update`. On startup, if the bundle's `package.json` changed (i.e. the pin moved) → full clean `npm install`; otherwise the existing install is left as-is. Both steps are non-fatal. Moving the pin forward is done only via the `update-opencode` skill, which diffs the opencode HTTP API between the old and new version and break-checks every endpoint the Angular chat UI calls before committing.
- **Test bundle:** `com.servoy.eclipse.opencode.tests` — fragment of the opencode bundle, plain JUnit (no OSGi runtime required). Tests `McpConfigWriter` and `OpencodeFolderCreatorJob` helpers (the latter's `OpencodeFolderCreatorJobTest` also covers `isPlaceholderBinary` — placeholder echo marker / null / missing / below-size-gate / large real binary / large-file-with-marker), the SVY-21679 guard `OpencodePnpmApprovalTest` (asserts `opencode/pnpm-workspace.yaml`'s `allowBuilds` key is exactly `@opencode/cli@<pinned>: true` matching the version pinned in `opencode/package.json`, with no stale `@opencode/cli@*` entry — fails on drift so a version bump must update the approval config in lock-step), plus the `com.servoy.eclipse.opencode.tomcat` BFF: `OpencodeChatServletTest` (route classification, upstream-path mapping, directory injection incl. spoof-prevention, static-asset path-traversal defense, hashed-asset detection, `isFileRequest`/`isBlockedApiPath`/`stripDirectoryParam`/`isForwardableRequestHeader`, body `location` overwrite), `OpencodeChatServletGuardTest` (readiness-gate / no-active-solution / port<=0 guards, the `/file` route contract, Host/Origin/Sec-Fetch-Site checks and the blocked `rest_api/fs` paths via dynamic-proxy request/response fakes), `WorkspaceFileReaderTest` (the security matrix: traversal, UNC/device/ADS/reserved names, links/junctions, `.git`, `~/.servoy`, size/binary), `OpencodeChatServletProxyHardeningTest` (fake upstream proves directory/header/body overwrite and no request for blocked paths), and `ServicesProviderTest` (`getServletInstances("")` returns one `ServletInstance` mapped to `/servoy_ai/*`; non-root contexts register nothing).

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

> The following bundles are **no longer actively developed**. They are kept in the repository for reference only. Do not make changes to them unless explicitly instructed.

### 3. `com.servoy.eclipse.servoypilot` _(reference only — not active)_
- **Type:** Eclipse Plugin / OSGi Bundle (`eclipse-plugin`)
- **Main Role:** Main plugin — AI assistant UI, tools, chat, and completion.
- **Key Focus:** Entry point for all AI-assisted developer features. Integrates the chat UI, code completion hooks, and orchestrates calls to the LLM and knowledge base bundles.

### 4. `com.servoy.eclipse.servoypilot.langchain4j` _(reference only — not active)_
- **Type:** Eclipse Plugin / OSGi Bundle (`eclipse-plugin`)
- **Main Role:** LangChain4j wrapper bundle — AI/LLM integration library.
- **Key Focus:** Wraps the LangChain4j library for use inside OSGi. Provides the LLM client abstraction used by the main plugin.
- **Crucial Detail:** Acts as a library bundle. Do not add UI or Eclipse-specific logic here.

### 5. `com.servoy.eclipse.servoypilot.knowledgebase` _(reference only — not active)_
- **Type:** Eclipse Plugin / OSGi Bundle (`eclipse-plugin`)
- **Main Role:** Knowledge base indexing, ONNX embeddings, and RAG (Retrieval-Augmented Generation).
- **Key Focus:** Indexes Servoy project sources and documentation into a vector store using ONNX-based embeddings. Provides retrieval APIs consumed by the main plugin.
- **Crucial Detail:** Heavy dependency on ONNX runtime and PDFBox/Tika for document parsing.

### 6. `com.servoy.eclipse.servoypilot.assistenttests` _(reference only — not active)_
- **Type:** Eclipse Plugin / OSGi Bundle (`eclipse-plugin`)
- **Main Role:** Servoy Developer tools for AI-assisted test generation and execution.

> The following are **active** build and distribution artifacts.

### 7. `com.servoy.eclipse.servoypilot.feature`
- **Type:** Eclipse Feature (`eclipse-feature`)
- **Main Role:** Feature packaging — bundles all plugins and platform-specific fragments for distribution.

### 8. `repository.site_aiplugin`
- **Type:** Eclipse Repository (`eclipse-repository`)
- **Main Role:** P2 update site for distribution of the Servoy Copilot feature.

### 9. `launch_target_aiplugin`
- **Type:** Target Definition
- **Main Role:** Target platform definition for building and running the plugin.
- **Crucial Detail:** Resolves against `https://build.servoy.com/latest/servoy_release/update_site/` plus Maven Central and the Servoy Maven repo. Dependencies already provided by the Servoy target must NOT be duplicated here.
- **Cross-repo mirror — `eclipse_local.target` in servoy-eclipse:** Whenever you add a Maven dependency to this Servoy-Copilot target (`launch_target_aiplugin/com.servoy.eclipse.servoypilot..target`), you MUST add the **same** `<dependency>` (same groupId/artifactId/version) to **servoy-eclipse's `launch_targets/eclipse_local.target`** as well — and to **every supported Servoy branch** of that file (`master`, `lts_2026`/26.3, `release`, ...), since the dependency lists differ per branch. The two targets serve different purposes: `launch_target_aiplugin` is what the Tycho/Jenkins build and the PDE launches resolve against (so it makes CI and the build work), while `eclipse_local.target` is the target an interactive developer workspace is set to (so a fresh checkout whose active target is `eclipse_local` can resolve the new dependency and the bundle does not show unresolved). A dependency present in only one of them means either CI passes but developers see red, or vice-versa. This is a **servoy-eclipse** commit, separate from the Servoy-Copilot change, and must carry the same Jira case number. Example: `org.xerial:sqlite-jdbc` (added for the skilltest `KiroCreditReader`) lives in both targets for exactly this reason.

---

## 1b. Test Projects & How to Run Tests

Each test project (e.g `com.servoy.eclipse.opencode.tests`, `com.servoy.eclipse.developer.mcp.tests`) has it's tests split between plain JUnit tests and plugin PDE integration JUnit tests.

- if you want to run **all the tests** in a project, use the plugin PDE integration JUnit test way of running (as the plain tests should run fine with that as well) as specified below and give only the project as a target parameter to the MCP tool.
- **suite classes are not used**: there are no `@Suite`/`AllXxxTests` aggregator classes in these projects anymore — so that they don't go out of date & running a package or the whole project directly executes each test class exactly once
- all tests use **JUnit 5/6 (Jupiter) APIs**
- **Package placement is based on what the code under test needs, not what the test method itself calls directly.** `SkillsZipExtractorTest` lives in `integrationpde` even though its own test methods don't touch OSGi APIs — `SkillsZipExtractor`/`OpenCodeUtil` transitively call `com.servoy.eclipse.opencode.Activator.getInstance()`, which returns `null` outside a running OSGi container, so the test only passes under the PDE/workbench runner. When deciding where a test belongs, check what the code it exercises needs, not just the test body.
- **Maven wiring:** has the same `plainjunit`/`integrationpde` tycho-surefire split and `-Pintegration` profile as `com.servoy.eclipse.developer.mcp.tests` (see "Maven wiring" below), and is included in the Jenkinsfile's `-Pintegration -pl` list.

**Polling:** Tests could take a long time to run. If the tool times out saying the tests are still running, poll with `eclipse-pde_getOperationStatus` using increasing wait times (e.g. 5 s, 10 s, 20 s, you decide) to reduce token usage between checks. While an operation is still running, `getOperationStatus` also surfaces intermediate `summary` and `results` — you can request those to see if everything is ok using `includeResults` to see how many tests have passed/failed so far, without waiting for the whole run. You can also check console output and the progress of what was already tested.

### Plain Junit tests located in a package with **`.plainjunit`** subfix and it's subpackages

These tests use no live Eclipse workspace or OSGi container — pure Java, reflection, and mocking.

**Runner:** Plain JUnit tool (`eclipse-ide_runJUnitTests`). When you want to run only plain JUnit tests, it is much faster to use the plain JUnit runner.
**Coverage while writing tests:** add `withCoverage: "true"` to `runJUnitTests` (also accepted by `eclipse-pde_runJUnitPluginTests`). The result's `coverage.report` lists per source file the uncovered and partly covered lines (EclEmma, current workspace source) in seconds; use it to find untested branches and to check that a test reaches the path it claims. It covers only the classes you ran, so its "Overall" figure is not the bundle coverage: that comes from the Maven recipe in "JaCoCo code coverage" below.
**Target to test** give it the `projectName` and the `packageName` or `className` or ... that you want to test, according to the available parameters. When running all tests in a package, make sure you pick the correct parent package to run (don't give it packages like `com.servoy.eclipse.developer.mcp.integrationpde.utils` if they have no tests, just utility methods). For example if you want to run all plain junit tests from project `com.servoy.eclipse.developer.mcp.tests` then give the project and package `com.servoy.eclipse.developer.mcp.plainjunit` as parameters.

#### Troubleshooting: JUnit 6 `NoSuchMethodError` (e.g. `Namespace.getParts()`)

If a JUnit 6 (Jupiter) test fails at runtime with:
```
java.lang.NoSuchMethodError: 'java.util.List org.junit.jupiter.api.extension.ExtensionContext$Namespace.getParts()'
```

**Root cause:** The `org.eclipse.dltk.javascript.rhino` workspace project (or others) used to bundle an older `junit-jupiter-api-5.x.jar` in its `test-libs/` folder. When PDE builds the flat classpath for a plain JUnit launch, it includes all workspace project dependencies — including rhino's test-libs. The older 5.x API jar appears earlier on the classpath than the target platform's 6.x jar, causing version conflicts.
**Fix:** Open `org.eclipse.dltk.javascript.rhino` → Java Build Path → Libraries tab → remove or uncheck the `test-libs/junit-jupiter-api-*.jar`, `test-libs/junit-4.*.jar`, and `test-libs/hamcrest-*.jar` entries. Alternatively, remove the `test-libs` folder from rhino's `.classpath` entirely. The test sources can also be removed from the Source tab if rhino tests are not being developed.

### Plugin PDE integration JUnit tests are located in a package with **`.integrationpde`** subfix and it's subpackages

These tests require a full Eclipse workbench (Servoy Developer, that also includes the Servoy App Server). They use `ResourcesPlugin`, `Display`, `ServoyModelManager`, etc.

**Runner:** Plugin PDE JUnit tool (`eclipse-pde_runJUnitPluginTests`).

**Parameters:**
- **Use the existing launch configuration matching the Servoy branch your workspace is built against as `launcherName`: `/com.servoy.eclipse.developer.mcp.tests/PDEIntegrationTestsBaseCopy-release.launch` (Servoy `release` branch) or `/com.servoy.eclipse.developer.mcp.tests/PDEIntegrationTestsBaseCopy-lts_2026.launch` (Servoy `lts_2026` branch)** (or a copy of it from the same place that targets the correct OS you are running); that should start-up correctly a test Servoy Developer. Pick the launcher whose suffix matches the branch checked out in the other Servoy repos (servoy-eclipse, server, servoy-client, ...) in your workspace — a launcher for a different branch will select the wrong bundles/target platform. It takes a while to start, but then it should have all that is needed for plugin PDE intgration JUnit tests operational. You can use `eclipse-runner_listLaunchConfigurations` (with `typeFilter="junit-plugin"`) to discover the available saved launch configurations. On Windows, use the configuration **without** a `_mac` suffix.
- **Target to test** give it just the `projectName` to run all tests in that project (both plainjunit and integrationpde), or the `projectName` and the `packageName` or `className` or ... that you want to test, according to the available parameters. When running all tests in a package, make sure you pick the correct parent package to run. For example if you want to run all integrationpde junit tests from project `com.servoy.eclipse.developer.mcp.tests` then give the project and package `com.servoy.eclipse.developer.mcp.integrationpde` as parameters. When you only need to verify a specific class after a code change, pass `launcherName` + `projectName` + `className`
- There are other parameters that can be used to tweak the launcher if needed.

**Polling:** these tests start the Servoy Developer (integrationpde ones) & typically take 60–120 s or more due to a long time starting it up - and the initial MCP call will likely time out before they finish. So use the polling mechanism described above.

#### Cross-repo shared launchers: `PDEIntegrationTestsBaseCopy-<servoy-branch>`

The old `AllDeveloperMcpIntegrationTests.launch` / `AllDeveloperMcpIntegrationTests_mac.launch` files have been **deleted** from this project, along with the `AllDeveloperMcpTests`, `AllDeveloperMcpIntegrationTests`, `AllWpmTests`, and `AllDeveloperMcpJupiterUnitTests` suite classes themselves — this project no longer has any `@Suite`/`AllXxxTests` aggregator classes.

The canonical shared JUnit Plug-in Test launch config for full-workbench PDE integration-test runs lives in **servoy-eclipse**, at `com.servoy.eclipse.core.tests/PDEIntegrationTestsBase.launch` (one file per servoy-eclipse branch).

Servoy-Copilot's `master` branch is built against several branches of the other Servoy repos (`release`, `lts_2026`, ...), and the bundle/target-platform selections (and e.g. the JRE) differ between them. So this project keeps **one copy of the launcher per supported Servoy branch**, in `com.servoy.eclipse.developer.mcp.tests/`, named `PDEIntegrationTestsBaseCopy-<servoy-branch>.launch`:

| Launcher here | Servoy branch it works with | Counterpart in servoy-eclipse (on that branch) |
|---|---|---|
| `PDEIntegrationTestsBaseCopy-release.launch` | `release` | `com.servoy.eclipse.core.tests/PDEIntegrationTestsBase.launch` on `release` |
| `PDEIntegrationTestsBaseCopy-lts_2026.launch` | `lts_2026` | `com.servoy.eclipse.core.tests/PDEIntegrationTestsBase.launch` on `lts_2026` |

Each copy has the same shape as its servoy-eclipse counterpart (full `selected_workspace_bundles`/`selected_target_bundles` sets, VM args), but its `-Dproperty-file` points at this repo's own `testresources/servoy.properties` instead of servoy-eclipse's. **Keep each launcher in sync with the servoy-eclipse `PDEIntegrationTestsBase.launch` of the matching branch** when you change bundle selections, VM args, or structure — the target project/package and the property-file path are the only parts expected to differ. The per-branch launchers here are *not* meant to be merged into one: when a change applies to every supported Servoy branch, apply it to every `PDEIntegrationTestsBaseCopy-*.launch`; when it is specific to one Servoy version (e.g. a bundle that only exists there), change only that branch's launcher. When support for a new Servoy branch is added, create a new `PDEIntegrationTestsBaseCopy-<servoy-branch>.launch` from the closest existing one, and when a branch is dropped, delete its launcher.

### Maven/Tycho wiring for the `plainjunit`/`integrationpde` split

`com.servoy.eclipse.developer.mcp.tests` and `com.servoy.eclipse.opencode.tests` both have:
- A default-build `tycho-surefire-plugin` with `<includes><include>**/plainjunit/**/*Test.java</include></includes>` — what `mvn clean verify` runs. No OSGi/Tomcat/app-server needed.
- An `integration` Maven profile (`-Pintegration`) with `<includes><include>**/integrationpde/**/*Test.java</include></includes>`, `useUIHarness=true`, a real `product`/`application` (full workbench), and (for `developer.mcp.tests`, which needs a live app server) a `maven-antrun-plugin` step that extracts a real Servoy install from `${servoy.install.tarball.for.appserver}` before the tests run.
- The Jenkinsfile's "Integration Tests" stage runs `mvn verify -Pintegration -pl tests/com.servoy.eclipse.developer.mcp.tests,tests/com.servoy.eclipse.opencode.tests -am`.

Run plain tests: `mvn clean verify -pl tests/<project>`.
Run integration tests: `mvn verify -Pintegration -pl tests/<project> -am`.
But when developing, use the eclipse MCP tools for running tests as described above instead.

### No cross-repo test-project dependency; "Copy"-suffixed duplicated utility classes

This project's `com.servoy.eclipse.developer.mcp.tests` was meant to depend on servoy-eclipse's `com.servoy.eclipse.core.tests`/`com.servoy.eclipse.ngclient.ui.tests` via OSGi `Require-Bundle`, to reuse the shared PDE test-infra base classes (`TestUtilitiesClass`, `ServoyRunnerTestBase`, `DialogGuardRule`, `AbstractTitaniumIntegrationTest`, etc.) instead of duplicating them. **That cross-repo dependency idea has been abandoned for now.** It only ever resolved in a live combined Eclipse workspace (both repos open together); this repo's actual Jenkins/Tycho build has no path to those bundles, since servoy-eclipse's `.tests` projects are correctly excluded from `com.servoy.eclipse.feature`'s p2 update site, and standing up a proper publish/consume pipeline for test-only bundles was judged not worth the extra Jenkins infrastructure.

Instead, this project keeps its own duplicate of each shared base class, under `com.servoy.eclipse.developer.mcp.integrationpde.utils`, with a **`Copy` suffix** on every class name:

| Copy (here) | Original (servoy-eclipse) |
|---|---|
| `TestUtilitiesClassCopy` | `com.servoy.eclipse.core.tests.integration.utils.TestUtilitiesClass` |
| `ServoyRunnerTestBaseCopy` | `com.servoy.eclipse.core.tests.integration.utils.ServoyRunnerTestBase` |
| `DialogGuardRuleCopy` | `com.servoy.eclipse.core.tests.integration.utils.DialogGuardRule` |
| `DialogGuardBaseCopy` | `com.servoy.eclipse.core.tests.integration.utils.DialogGuardBase` |
| `DialogExpectationCopy` | `com.servoy.eclipse.core.tests.integration.utils.DialogExpectation` |
| `TestDialogInterceptorCopy` | `com.servoy.eclipse.core.tests.integration.utils.TestDialogInterceptor` |
| `AbstractTitaniumIntegrationTestCopy` | `com.servoy.eclipse.ngclient.ui.tests.integrationpde.utils.AbstractTitaniumIntegrationTest` |

The `Copy` suffix is intentional and permanent — it's not a TODO to remove, it's how both repos' agents recognize "this class must be kept behaviorally identical to its non-`Copy` counterpart in the other repo." **Whenever you change one of these classes, make the matching edit to its counterpart in servoy-eclipse** (same method bodies, same lifecycle behavior) — each class's Javadoc cross-references its counterpart and says so explicitly.

### Convention: where shared PDE integration-test infrastructure lives

Within servoy-eclipse, shared helpers (event-pump utilities, app-server wait, dialog guard, solution-activation base classes, etc.) live in the `.tests` plugin of whichever core plugin they are conceptually closest to (e.g. solution-activation/dialog-guard helpers → `com.servoy.eclipse.core.tests`; titanium-build-specific helpers → `com.servoy.eclipse.ngclient.ui.tests`), and `.tests` projects **within that repo** depend on them via `Require-Bundle`. That convention does not cross the repo boundary — see "No cross-repo test-project dependency" above for why this repo keeps `Copy`-suffixed duplicates instead. See servoy-eclipse's `AGENTS.md` ("Integration test infrastructure" section) for the full fragment-vs-plain-plugin rationale before adding new shared infra there.

### Conventions for new Jupiter tests

- `@DisplayName` ONLY on `@Test`/`@ParameterizedTest`/`@Nested` **methods**, never on the top-level test class (class-level display names break Jenkins/Tycho-surefire grouping — tests land in `(root)`).
- No `public` modifier needed on classes/methods.
- No silent skips (`Assumptions`/`assumeXxx`) — fix setup or fail loudly.
- `@Test(expected=…)` → `assertThrows(...)`; `@Rule`/`ExternalResource` → a JUnit 5 extension registered with `@ExtendWith`.

### SWT dialog guard (JUnit 5 extension)

`DialogGuardRule` is a JUnit 5 extension (`BeforeEachCallback`/`AfterEachCallback`) that fails a test if an unexpected SWT dialog appears (instead of hanging). It is applied via `@ExtendWith(DialogGuardRule.class)` on `DialogGuardBase`; `TestUtilitiesClass` extends `DialogGuardBase`, so every integration test inherits the guard automatically (annotations are inherited by subclasses). Tests that intentionally open a dialog push a `DialogExpectation` via `TestDialogInterceptor.expect(...)` first.

#### Troubleshooting

> **Two-file result + format coverage (SVY-21577 follow-up):** `getFormLayout` never inlines the two heavy parts of a render. The rendered `html` is **always** written to an `htmlFile` (pretty-printed by jsoup, one element per indented line) and the computed-appearance map to an `appearanceFile` (pretty JSON, one node per line); the tool result is only a small envelope of metadata (`form`/`selector`/`viewport`/`window`/`elementCount`), the two absolute file paths and a `guidance` string. This keeps every call cheap in the model's context regardless of form size and lets the agent grep/ranged-read only the element it needs. jsoup (`org.jsoup`, already on the target platform) is imported in `com.servoy.eclipse.developer.mcp`'s `MANIFEST.MF` for the HTML pretty-printer (`FormLayoutInspectionService.prettyPrintHtml`, which falls back to the raw HTML on a parse failure). `FormLayoutToolIntegrationTest`'s `envelopeOf` helper reads both files back, folds them under the `html`/`appearance` keys the assertions use, and asserts: neither part is inlined; both files exist and are pretty-printed (`assertHtmlIsPrettyPrinted` / `assertJsonIsPrettyPrinted` — multiple physical lines + newline-anchored indentation); and the inline `guidance` names both files and carries the required points — absolute paths, pass unchanged (no `../`), pretty-printed/greppable (`assertGuidance`). `FormLayoutStyledRenderIntegrationTest`'s own `envelopeOf` folds just `appearanceFile` back under `appearance`. These fire on every successful render, so they catch a revert of the two-file split or the pretty-printer without being green-for-green. The classes are PDE/Servoy integration and run with `eclipse-pde_runJUnitPluginTests` (or `mvn verify -Pintegration`); still gated by the `/formtemplate` render prerequisite described in their Javadoc.

### JaCoCo code coverage (plain-JUnit tests)

JaCoCo coverage is wired for the phase-1 **plain-JUnit** tests (the `**/plainjunit/**` forks run by plain `maven-surefire`), not yet for the forked-workbench `integrationpde` PDE tests. The recipe is deliberately split into a **capture** step (in each `.tests` module) and a **report** step (in the production bundle), run as two Maven invocations.

**1. Capture — in each `.tests` module's `pom.xml`.** Add `jacoco-maven-plugin`'s `prepare-agent` writing the agent string into a *named* property, and make the plain-surefire `<argLine>` reference it:

```xml
<plugin>
  <groupId>org.jacoco</groupId>
  <artifactId>jacoco-maven-plugin</artifactId>
  <version>0.8.13</version>
  <executions>
    <execution>
      <id>jacoco-prepare-agent</id>
      <goals><goal>prepare-agent</goal></goals>
      <configuration>
        <propertyName>jacocoArgLine</propertyName>
        <destFile>${project.build.directory}/jacoco.exec</destFile>
      </configuration>
    </execution>
  </executions>
</plugin>
```
```xml
<!-- surefire plainjunit-tests execution -->
<argLine>@{jacocoArgLine} -Xms128m -Xmx512m -ea --add-exports=java.base/sun.security.x509=ALL-UNNAMED</argLine>
```

> **This `@{jacocoArgLine}` reference is the whole trick, and the step the first servoy-eclipse attempt was missing.** `prepare-agent` only *computes* the `-javaagent:…` string and stores it in a Maven property — it does **not** inject it into the forked test JVM. Surefire adds the agent to the fork only if its own `<argLine>` **references that property**. The servoy-eclipse attempt set the property (the log even printed "jacocoArgLine set to -javaagent:…"), but its literal `<argLine>` never referenced it, so the agent was never on the fork's command line, no `jacoco.exec` was written, and every report said "Skipping JaCoCo execution due to missing execution data file." The tests running is unrelated — the agent *attach* is the missing link. Use the late-evaluation `@{...}` form (not `${...}`) so the resolved agent path reaches the fork. These modules set their own literal `<argLine>`, hence a distinct `propertyName` (`jacocoArgLine`) prepended explicitly rather than relying on the default `argLine` property.

**2. Report — in the production bundle's `pom.xml`, as a `coverage-report` profile.** The `report` goal has **no** `classDirectories`/`sourceDirectories` parameters — it only ever analyzes *the current module's own* `target/classes` + source roots. So the report must run in the module that **owns the production classes**, pointed at the test module's exec file:

```xml
<profiles>
  <profile>
    <id>coverage-report</id>
    <build>
      <plugins>
        <plugin>
          <groupId>org.jacoco</groupId>
          <artifactId>jacoco-maven-plugin</artifactId>
          <version>0.8.13</version>
          <configuration>
            <dataFile>${project.basedir}/../../tests/<the .tests module>/target/jacoco.exec</dataFile>
            <outputDirectory>${project.build.directory}/site/jacoco</outputDirectory>
          </configuration>
        </plugin>
      </plugins>
    </build>
  </profile>
</profiles>
```

It is a **separate step / profile** because the production bundle builds *before* the test module in reactor order — a report bound into the production bundle's own lifecycle would run before the exec file exists.

**3. Run it (two invocations, from the repo root).** Use `-Dmaven.test.failure.ignore=true` so a pre-existing local-only test failure still lets the build reach the exec-write, and always `-Dtycho.localArtifacts=ignore`:

```
mvn clean verify -Dtycho.localArtifacts=ignore -Dmaven.test.failure.ignore=true \
    -pl bundles/com.servoy.eclipse.opencode,tests/com.servoy.eclipse.opencode.tests,bundles/com.servoy.eclipse.developer.mcp,tests/com.servoy.eclipse.developer.mcp.tests -am
mvn -Pcoverage-report org.jacoco:jacoco-maven-plugin:merge org.jacoco:jacoco-maven-plugin:report -pl bundles/com.servoy.eclipse.opencode     -Dtycho.localArtifacts=ignore -o
mvn -Pcoverage-report org.jacoco:jacoco-maven-plugin:merge org.jacoco:jacoco-maven-plugin:report -pl bundles/com.servoy.eclipse.developer.mcp -Dtycho.localArtifacts=ignore -o
```
Output per bundle: `target/site/jacoco/jacoco.xml` (+ html/csv) with real covered/missed numbers. The report step now runs **two** goals — `merge` (combine the exec files) then `report` — see Phase 2 below for why.

**Where the production classes live depends on the test-bundle shape (see the fragment-vs-bundle note below), and that decides which module runs the report:**
- `com.servoy.eclipse.opencode.tests` is a **fragment** → the code under test is in its **host** bundle `com.servoy.eclipse.opencode` → report runs there.
- `com.servoy.eclipse.developer.mcp.tests` is a **plain bundle** that `Require-Bundle`s its production bundle → report runs in `com.servoy.eclipse.developer.mcp`. If one test bundle exercises several production bundles, run (or `report-aggregate`) a report per production bundle from the one `jacoco.exec`.

**Phase 2 (done) — coverage for the `integrationpde` PDE tests.** The forked-workbench integration tests now contribute coverage too, and the report **merges** them with the plainjunit data so the published number reflects unit + integration. The pieces:

- **A second `prepare-agent` in each `.tests` module's `integration` profile** (`jacoco-prepare-agent-it`), writing to a **separate** `target/jacoco-it.exec` (so it never collides with the plainjunit `target/jacoco.exec`). For an `eclipse-test-plugin`, jacoco's `prepare-agent` sets the **`tycho.testArgLine`** property by default (not `argLine`) — this execution keeps that default and only redirects `destFile`.
- **The tycho/jacoco double-indirection (the critical trick).** Each `integration` profile defines a property `<additionalTestArgLine>${tycho.testArgLine}</additionalTestArgLine>`, and the `tycho-surefire` `<argLine>` references `${additionalTestArgLine}` (prepended to the existing JVM args). The indirection is **required**: tycho resolves a property that `argLine` references *directly* (e.g. `${tycho.testArgLine}`) **before** `prepare-agent` runs, so a direct reference — or giving the property an empty default — freezes an empty value and the agent never reaches the fork (that is exactly why the naive first attempt wrote no exec). `additionalTestArgLine` holds the *literal* string `${tycho.testArgLine}` and is only expanded when the argLine is dereferenced at mojo-execution time, by which point the agent string exists. This is the documented Lorenzo Bettini pattern. Verified: the forked-workbench `Command line:` printed by tycho-surefire now carries `-javaagent:…=destfile=…/jacoco-it.exec`, and a clean run writes a ~400 KB `jacoco-it.exec`.
- **Merge + report in each production bundle.** The `coverage-report` profile's single plugin-level `<configuration>` now serves two direct goals: `merge` reads `<fileSets>` (`jacoco.exec` + `jacoco-it.exec` from the sibling `.tests/target`, a missing file simply skipped) and writes `<destFile>` `target/jacoco-merged.exec`; `report` reads `<dataFile>` (= the merged exec) and ignores the fileSets. They don't conflict, so the invocation is just `jacoco:merge jacoco:report`. A plainjunit-only run still works (merge takes only `jacoco.exec`).
- **Measured effect (local, opencode bundle):** plainjunit-only was INSTRUCTION 39.6% / LINE 35.8% / METHOD 42.2%; after merging the `integrationpde` exec it rose to INSTRUCTION 42.0% / LINE 38.4% / METHOD 45.5%. The `developer.mcp` bundle's integration suite exercises far more, so its increase on CI is larger.
- **Flush caveat (the one real risk).** The agent is in the default `output=file`/`dumponexit=true` mode, so the exec is written when the workbench JVM shuts down **cleanly**. If the fork is hard-killed (e.g. `tycho-surefire`'s `forkedProcessTimeoutInSeconds` / a `-Dsurefire.timeout` fires) the `jacoco-it.exec` is left **0 bytes**. The poms set no fork timeout, so CI waits for a clean shutdown and the exec is written; `merge` skips a 0-byte file harmlessly. If CI ever shows an empty `jacoco-it.exec`, escalate the agent to `output=tcpserver` plus a `jacoco:dump` goal bound to `post-integration-test` (dumps over the socket before the kill) rather than relying on the shutdown hook.

**Not done yet / future:** single-command packaging (a dedicated aggregate report module). The `opencode.skilltest.tests` module has no `plainjunit`/`integrationpde` tests of its own, so it has no coverage target.

**On CI (Jenkinsfile).** The capture needs no CI change — the main `clean install` build runs the plainjunit tests with the agent attached, so `target/jacoco.exec` is written per `.tests` module. A dedicated **`Coverage Report`** stage (right after `Build with Tycho 5`, before `Deploy Plugin Site`) then runs the `report` goal in both production bundles and publishes the result:

```groovy
sh 'mvn -B -s "$MAVEN_SETTINGS" -t "$TOOLCHAIN" -Pcoverage-report org.jacoco:jacoco-maven-plugin:report -pl bundles/com.servoy.eclipse.opencode,bundles/com.servoy.eclipse.developer.mcp $Dproperties'
// post { always { recordCoverage(tools: [[parser: 'JACOCO', pattern: '**/target/site/jacoco/jacoco.xml']]) } }
```

- `recordCoverage` needs the Jenkins **Coverage plugin** on the controller (a "No such DSL method 'recordCoverage'" error means it is missing). It gives the coverage column, trend graph and per-build diff.
- The stage sits inside the same `when { SKILLTEST_ONLY != 'true' }` guard as the rest and is wrapped in `catchError(buildResult: 'UNSTABLE')`, so a coverage hiccup never fails the whole build.
- It runs **before** the `Integration Tests` stage, which does not `clean`, so the plainjunit exec/report is reported before anything else touches `target`. The published number is therefore **plainjunit coverage only** (same caveat as above).

### Angular webui coverage (Vitest / V8)

The chat UI (`bundles/com.servoy.eclipse.opencode/webui/`) has its own coverage, separate from the Java JaCoCo recipe. It follows the servoy-eclipse Angular pattern (e.g. `com.servoy.eclipse.designer.wpm`): Vitest with the V8 provider (`@vitest/coverage-v8`, already a devDependency), emitting a **Cobertura** report that Jenkins' Coverage plugin reads.

- **`webui/vitest.config.ts`** — referenced from `angular.json` → `test.options.runnerConfig`. It only sets `coverage.reportsDirectory: '../target/coverage'` and `coverage.reporter: ['text-summary','json-summary','lcov','cobertura']`, so the `@angular/build:unit-test` builder keeps providing its own TestBed environment. `reportsDirectory` lands under the **Maven bundle's** `target/` so the build and Jenkins can find `target/coverage/cobertura-coverage.xml`.
- **`webui/package.json`** — a `test:coverage` script: `ng test --no-watch --coverage --coverage-include "src/**/*.ts" --coverage-exclude "**/*.spec.ts" --coverage-exclude "**/*.d.ts" --coverage-exclude "**/main.ts" --coverage-exclude "**/environments/**"`. The include/exclude go on the **CLI**, not in the vitest config — the Angular unit-test builder does not read them from the config file.
- **`bundles/com.servoy.eclipse.opencode/pom.xml`** — a 4th `frontend-maven-plugin` execution (`webui vitest coverage`, `pnpm run test:coverage` run through `npx pnpm@${pnpm.version}`) bound to the `test` phase, `<skip>${maven.test.skip}</skip>`. So a normal `mvn clean install`/`verify` runs the 287 webui tests with coverage; `-Dmaven.test.skip=true` skips them. It also sets `<testFailureIgnore>true</testFailureIgnore>` — the webui equivalent of the Java side's `-Dmaven.test.failure.ignore`: a webui test problem (including `ng test` exiting non-zero on stray unhandled async errors even when every test passes, as seen on CI but not locally) must not fail the whole product build, so the coverage is still produced and the Coverage Report stage still publishes it.
- **`Jenkinsfile`** — a **second** `recordCoverage` in the `Coverage Report` stage's `post`, `parser: 'COBERTURA'`, its **own** `id`/`name` (`vitest-webui`), `ignoreParsingErrors: true`, `sourceCodeRetention: 'EVERY_BUILD'`. It is a separate `recordCoverage` call from the JaCoCo one on purpose: one `recordCoverage` listing mixed/duplicate reports makes the last-parsed one overwrite the others (a lesson from servoy-eclipse), so each project gets its own call with a unique id. `ignoreParsingErrors` guards against istanbul's cobertura reporter emitting duplicate `<method>` elements the parser rejects.

Run it locally from `webui/`: `pnpm run test:coverage` (writes `../target/coverage/`), or through Maven: `mvn test -pl bundles/com.servoy.eclipse.opencode -am -Dtycho.localArtifacts=ignore`. Current coverage is ~72% statements / ~72% lines over the 12 spec files.

### Test-project shape: fragment vs plain bundle (and a known ergonomics wart)

The two phase-1 test modules use **different OSGi shapes**, which is worth understanding before adding a new test bundle or touching their manifests:

| | `com.servoy.eclipse.opencode.tests` | `com.servoy.eclipse.developer.mcp.tests` |
|---|---|---|
| Shape | **Fragment** (`Fragment-Host: com.servoy.eclipse.opencode`) | **Plain bundle** (`Require-Bundle: com.servoy.eclipse.developer.mcp, …`) |
| Classloader | Merges into the host — one classloader | Its own classloader |
| Sees host internals | Yes, incl. package-private | Only the host's `Export-Package`ed API |
| Dependencies | Inherits the host's whole set for free | Must **restate** the host's runtime deps (jackson, mcp sdk, tomcat, dltk, …) |
| Can be `Require-Bundle`d by another bundle | **No** | Yes |

**History — it was a fragment and was deliberately converted.** `com.servoy.eclipse.developer.mcp.tests` started as a fragment (commit `7ca1997`) and stayed one through the Cypress-extraction and the Jupiter migration. It was turned into a plain bundle in **commit `1f3dd4f` (SVY-21284)** for one specific reason: the sibling test project `com.servoy.eclipse.servoypilot.assistenttests` needed to reuse the shared `…integrationpde.utils` `Copy` base classes, and to do that it has to `Require-Bundle` the module that holds them — **a fragment cannot be required by another bundle**. The same commit added `Export-Package: com.servoy.eclipse.developer.mcp.integrationpde.utils` to the test bundle and widened the production bundle's own `Export-Package` so the (now separately-classloaded) tests could still reach the code under test through public API. So the long `Require-Bundle`/`Import-Package` list in `developer.mcp.tests` today is **not** "the test project tests more than the main project" — it is mostly the host's own transitive deps, re-stated because the fragment's free inheritance was lost, plus the one exported test-utils package.

**The wart:** that conversion made this test bundle more annoying to maintain — its manifest now mirrors the production bundle's dependency list, and it can no longer reach package-private internals. `opencode.tests`, still a fragment, does not have this problem.

**Recommended future refactor (documented, not yet done — would want its own Jira case, mirrored into servoy-eclipse):** extract the shared `Copy` base classes into their own **test-support bundle** (e.g. `com.servoy.eclipse.developer.mcp.testsupport`, `packaging=eclipse-plugin`, **test-only — must NOT be added to `com.servoy.eclipse.servoypilot.feature` / the p2 site**, same exclusion reasoning as the `.tests` projects). Then:
- turn `developer.mcp.tests` **back into a fragment** of `com.servoy.eclipse.developer.mcp`, additionally `Require-Bundle`-ing the test-support bundle (a fragment is allowed to require other bundles — it historically required `com.servoy.eclipse.cypress`);
- point `assistenttests` at the **test-support bundle** instead of at `developer.mcp.tests`.

This removes the original forcing reason entirely: the test fragments get back the single-classloader convenience (lean manifest, package-private access), the shared infra lives in one requirable bundle, and the big dependency list is stated **once** in the test-support bundle instead of copied into every test bundle. It also makes the JaCoCo story uniform — production classes are then always in the host bundle, so the report always runs there. The `Copy`-suffix convention and the cross-repo mirroring rule (below) still apply to the classes in their new home.

### Test strategy — prefer plain JUnit + Mockito, keep integration tests for real core collaboration

**Default: test OUR code as a plain-JUnit unit test, mocking the Servoy/Eclipse core at the boundary. Use a full-workbench `integrationpde` test only when the test genuinely needs the real core.** The forked workbench is slow (minutes to boot) and every `integrationpde` test pays that cost, so each one must earn it. Crucially: **the behaviour of Servoy/Eclipse core (the persistence model, DLTK, the renderer, JSUnit, the workspace) is tested in servoy-eclipse, not here.** A test in this repo that drives the real core only to re-assert core behaviour is testing the wrong thing in the wrong place — and slowly.

**What "our code" is (unit-test it):** the MCP service/server layer's own logic — parameter validation, active-solution / null guards, name resolution, dispatch/routing, result formatting (the markdown/JSON a tool returns), error and "not found" messages, and pure helpers (offsets, path logic, parsing). This is reachable with a mocked model and no workbench.

**The seam + Mockito pattern (pilot: `CodeAnalysisService` / `CodeAnalysisServiceTest`).** Services grab the model via the static `ServoyModelManager.getServoyModelManager().getServoyModel()`. To make that injectable, extract a tiny protected seam and call it instead:
```java
protected IDeveloperServoyModel getServoyModel() {
    return ServoyModelManager.getServoyModelManager().getServoyModel();
}
```
The test subclasses the service, overrides `getServoyModel()` to return a Mockito mock of `IDeveloperServoyModel` (an interface), and stubs the core objects it hands back (`ServoyProject`, `Solution`, `Form`, …) to return empty/null **at the boundary** — just enough to drive our branches. We never assert on core behaviour; we assert on what our code does with it. Mockito is on the target platform (`mockito-core`, `mockito-junit-jupiter`, `objenesis`, `byte-buddy`, `byte-buddy-agent`, mirrored from the servoy-eclipse master target); the `.tests` MANIFEST imports `org.mockito`, `org.mockito.stubbing`. Mockito 5's default inline mock-maker can stub the concrete core classes (it self-attaches its agent; a harmless JDK-21 warning). Keep this a small, behaviour-preserving production change (a getter). Making a member package-private (or adding a package-scoped constructor) so a test can inject a mock IS allowed and preferred over reflection; see "Test classes: same package, mocks, minimal reflection" below. Reflection is the last resort only: first package access / constructor injection / a seam + mock, then the public API (also one or two classes up); when reflection remains, the reflective helper carries a comment justifying why none of those worked. Do not copy reflection from existing tests — many of them predate this rule. Never use reflection on a member that is already accessible, and NEVER set a `final` field by reflection.

#### Test classes: same package, mocks, minimal reflection

Rules for every new or changed test (all Java test bundles):

1. **Put the test class in the SAME package as the class under test** (the `.tests` fragment shares the host's classloader), so it can use package-private members directly. NEW tests go in the production package itself (e.g. `ShutdownDiagnosticsTest` in `com.servoy.eclipse.opencode`), NOT in a `plainjunit` subpackage and NOT behind a `...Access` bridge class. Existing tests under `plainjunit`/`integrationpde` may stay where they are. Which run a test belongs to: a test in the production package is a plain JUnit test (surefire includes `com/servoy/eclipse/opencode/**/*Test.java`, excluding `**/integrationpde/**`); a test that needs the full workbench goes in an `integrationpde` package and is run by the `-Pintegration` profile. Keep the surefire `includes` of a `.tests` module in step with this when adding a new production package.
2. **Make production code testable instead of reflecting into it.** Prefer, in this order: a package-private constructor / factory that takes the collaborators (constructor injection of mocks), a `protected`/package-private seam method that wraps a static call, then package-private visibility on a method/field/nested type. These are small behaviour-preserving production changes and are explicitly allowed; do NOT ask first. Use the narrowest visibility that works (package-private, not `public`), and never widen anything to `public` just for a test.
3. **Reflection only as a last resort, and never to set `final` fields** (it breaks on newer Java). If you think you need it, first try 2. A remaining reflective helper carries a comment saying why constructor injection / seam / package access did not work.
4. **Mock aggressively.** Many tests currently marked `integrationpde` can be unit tests with mocks (Mockito); see the test strategy above. Only keep an integration test for a real render, runtime, DLTK, database or workspace path.
5. **Test against compiled classes, not jars.** The parent pom signs every module jar (`maven-jarsigner-plugin`). A test class in a production package is unsigned, and the JVM refuses to load an unsigned class into a package whose other classes come from a signed jar (`SecurityException: signer information does not match signer information of other classes in the same package`). Therefore the plain-surefire config of a fragment test module must load the host bundle's `target/classes` and exclude its jar: `classpathDependencyExcludes` + `additionalClasspathElements` (see `tests/com.servoy.eclipse.opencode.tests/pom.xml`). Give every new fragment test module the same setup. `developer.mcp.tests` is a plain bundle, cannot see package-private members, and is unaffected.

**When a test MUST stay `integrationpde`** — it needs at least one of these *real* things, which cannot be honestly mocked without rebuilding the core:
- a real `FlattenedSolution` / persistence model walked or mutated (form inheritance, relations, valuelists, rename/duplicate that lands on disk/model and is then asserted);
- a real render / embedded browser (`/formtemplate`, FormLayout, FormPreview, show-form-in-browser);
- a real JSUnit / SmartClient / debug runtime launch;
- real DLTK resolution against real `.js` sources (script context, call-hierarchy offsets, script resolver);
- a real database / app-server, real workspace resources, Eclipse markers/quick-fixes, local history.

**When to split a test:** if an `integrationpde` test today asserts BOTH a guard/validation/formatting detail AND the real end-to-end result, move the former to a unit test (mock seam) and keep a thin integration happy-path for the latter. Net effect: far fewer workbench starts, much faster CI, same real coverage (unit + integration are merged into one JaCoCo report — see the JaCoCo section).

**Heuristic inventory of the current `developer.mcp` `integrationpde` tests** (confirm per class when you actually tackle it — the final call is made by reading the test body, not the name):
- *Stay integration (real render / runtime / model-mutation / DLTK / db):* `FormLayout*`, `FormPreviewServiceTest`, `ShowFormInBrowserIntegrationTest`, `FormInteractiveElementsIntegrationTest`, `FormSpecBehaviourIntegrationTest`, `JSUnitRunner*` / `RunTestMethodIntegrationTest` / `AddTestMethodIntegrationTest` / `CreateTestFileIntegrationTest`, `CypressFormTestingIntegrationTest`, `CreateArtifactsIntegrationTest` / `CreateSolutionIntegrationTest` / `CreateFormEventsWiringIntegrationTest`, `RenamePersistIntegrationTest`, `PersistDuplicateIntegrationTest`, `DatabaseToolsIntegrationTest`, `SecurityToolsIntegrationTest`, `MenuToolsIntegrationTest`, `ScriptContextServiceIntegrationTest` / `CodeContextServiceIntegrationTest` / `ServoyScriptResolverIntegrationTest`, `CodeAnalysisIntegrationTest`, `FormNavigationGraphServiceIntegrationTest` / `GetNavigationPathIntegrationTest`, `ServoyMediaServer*IntegrationTest`, `ServoyWpmServerIntegrationTest`, `ServoyI18nServerIntegrationTest`, `ServoyGitServerIntegrationTest`, `ContextServerHistoryIntegrationTest`, `RunningClientExecutionIntegrationTest`, `E2EToolsIntegrationTest`, `ServoyIdeServer*IntegrationTest`.
- *Split — move guards/validation/dispatch/formatting to unit, keep a thin real happy-path:* the `*Server*` wrappers (`ServoyDevServer*`, `ServoyCoderServerIntegrationTest`, `ServoySolutionServiceIntegrationTest`, `ValidationToolsIntegrationTest`, `DocumentationToolsIntegrationTest`), and the own-logic portions of the services above (as done for `CodeAnalysisService`).
- *Already has the pure parts as plain JUnit* (leave the integration test for the real path): `GitService*` (temp-repo), `CodeEditingService*`, `FormNavigationGraph`/`NavigationGraph` algorithm, `FormSpecModelBuilder*`, `HandlerEffectRecognizer`, `ResolvedElementsProcessor`, the `*ValidatorService` classes, `FormLocatorService`.

Roll this out per service/server as its own reviewed change (production seam + unit tests), not in one sweep — each needs the seam + a mock and a check that the integration test still covers the real path.

#### The governing principle: here we test Copilot, not Servoy core

This repository's tests exist to test **Copilot's own code** — the MCP service/server layer: parameter parsing, dispatch/routing, validation and guards, result/JSON/markdown formatting, error and "not found" messages, and pure helpers. **Servoy core is a mocked dependency, not a thing we test here.** The persistence model, DLTK, the renderer, JSUnit, the workspace, the spec providers — their real behaviour is tested in **servoy-eclipse**. A call this repo makes against Servoy core inside an integration test is, conceptually, a test that *should live in servoy-eclipse*, not here: if you find yourself asserting what the core did (the column really got the right type, the relation really resolved), that assertion belongs in core's own suite.

So the balance is deliberate and lopsided: **the large majority of tests are plain-JUnit unit tests with Servoy core mocked at the boundary, and only a small, hand-picked set of happy-flow `integrationpde` tests exercise the genuinely-unmockable end-to-end paths** (one real render, one real solution activation, one real table create, one real git working tree, one JSUnit launch — enough to prove the wiring, not to re-test core). When you add coverage, the default question is "can I reach this branch by mocking core?", and the answer is usually yes.

#### The mock boundary is WIDE — do not stamp a class "integration" too early

The costly mistake is to look at a class, see "debug" / "render" / "workspace" / "DLTK", and declare it integration-only. **Before concluding that, check one thing: are the core objects the code touches Java *interfaces*, reached through a *static or a lookup* you can seam?** If yes — and they almost always are — the class is unit-testable: seam the static, hand back a Mockito mock of the interface, and drive every own-logic branch. What Copilot does *with* the console/editor/marker/thread/variable is our code; whether Eclipse really produced them is core's.

Nearly everything Copilot reaches is an interface and therefore mockable — proven on these classes that first *looked* like integration:
- **Workspace/resources:** `IWorkspaceRoot`/`IProject`/`IResource`/`IContainer`/`IFolder`/`IFile`/`IMarker` → seam `getWorkspaceRoot()`/`findMarkers()` (ProjectService 0→74%, WorkspaceService 19→64%, IdeStateService 0→82%).
- **Console/editor:** `IConsoleManager`/`IConsole`/`TextConsole`/`IEditorPart`/`ITextEditor`/`ITextSelection` → seam `getConsoleManager()`/`getActiveEditor()` (IdeStateService).
- **Debug + DLTK:** `IThread`/`IStackFrame`/`IVariable`/`IBreakpoint` and the DLTK script-debug interfaces `IScriptThread`/`IScriptStackFrame`/`IScriptEvaluationEngine`/`IScriptValue` → seam `findFirstSuspendedThread()` (+ make `sleep()`/the poll-timeout getters overridable so the async observation loops resolve on the first poll with no real waiting). A *faked suspended thread* unit-tests resume/step/eval/setVariable end to end — **no running debugger needed** (DebugInspectionService 1→48%).
- **Model/registry/spec:** `IDeveloperServoyModel`, `IServerManagerInternal`/`IServerInternal`, `WebObjectSpecification`/`PropertyDescription`/`SpecProviderState` (ServoyDevServer, the artifact/persist services, FormPreviewService).

The only things that genuinely stay integration are where the *behaviour itself is the thing* and cannot be faked without rebuilding it: the real browser render pixels, the live DBGP evaluate against a running VM, the real workspace file I/O and the `TextSearchEngine` run. Even then, the class's *own* parse/dispatch/format/guard logic around those calls is unit-covered; only the one live call stays out.

#### New tests default to unit; integration shrinks to a thin drift canary

For any NEW work: write the plain-JUnit-with-mocks test FIRST and make it cover as much own logic as the seams allow — that is where coverage comes from. Then ask whether a *single, simple* `integrationpde` test is still warranted, and keep it deliberately minimal: its job is no longer coverage, it is a **canary** that one real end-to-end path still works, so we notice if Eclipse/DLTK/Servoy core drifts from what the unit tests mock (a changed `getEvaluationEngine()` signature, a different `IScriptEvaluationResult` shape, a renderer or marker-API change). One happy path per concern is enough; the exhaustive branch/option/error matrix belongs in the unit tests. This means the integration suite should get **smaller and simpler over time**, not larger — as own logic moves to units, delete or thin the integration tests that only re-assert core behaviour, leaving one canary each. When a class is blocked from mocking because a core type is `final`/unmockable, that is a servoy-core Jira case to make it mockable (see below), not a reason to write more integration.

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

#### Running the `integrationpde` tests locally

The full-workbench integration tests need a real Servoy **application server** (Tomcat + drivers + solution activation); on CI the Jenkinsfile extracts one from a tarball, but locally you must supply one. Point the integration profile's expected location at a real install with a junction, then run Maven (or the Eclipse PDE runner):

```
# one-time: junction the extract dir the integration profile expects at a real install
mklink /J tests\com.servoy.eclipse.developer.mcp.tests\testresources\servoy_lts_extracted  D:\installs\<version>

# mvn — MUST list the production bundle in -pl (not just -am) so the tests compile against the
# reactor bundle, not the older published one; scope with -Dtest to one class while iterating
mvn clean verify -Pintegration -pl bundles/com.servoy.eclipse.developer.mcp,tests/com.servoy.eclipse.developer.mcp.tests -am \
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
| shell test commands | `eclipse-ide` `runJUnitTests` / `runClassTests` / `runTestMethod`; `eclipse-pde` `runJUnitPluginTests`; poll with `getOperationStatus` |
| Maven run only to see coverage of a class | `runJUnitTests` / `runJUnitPluginTests` with `withCoverage: "true"` (per-file uncovered lines) |
| manual rename | `tools["eclipse-coder"].refactorRename*` / `refactorMoveJavaType` |

Rules of thumb:
- `grep` is for plain text, config values and non-Java files. A question about a Java symbol ("who calls this", "where is this used") goes to `findReferences` or `getMethodCallHierarchy` first, because they answer it exactly and in one call.
- After every Java change, run `getCompilationErrors` in the **same script** as the edit, and apply `executeQuickFix` when it fits (section 4).
- At the start of a session call `memory_listMemories`.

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

1. **Check for errors:** Call `eclipse-ide_getCompilationErrors()` immediately to check the build state.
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
