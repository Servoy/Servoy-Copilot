# Spec: SVY-21857 — Servoy AI: running one JSUnit test runs the whole test file

## 1. Goal

`runTestMethod` must run only the one named JSUnit test (with the `setUp`/`tearDown` of its form or scope), as the Script Unit Test view does. Before this change it launched the whole scope and filtered the result by name. The Servoy AI chat must also actually use it: the skill4servoy rules that told the agents "there is no alone-run" had to change as well.

## 2. Background

See `docs/SVY-21857-triage.md` (including its addendum). Confirmed by the user: asking the Servoy AI chat to run `test_authenticate_crmPassword_correctPath` launched all 23 tests of the `_baseAPI_test` scope of `cloudSync_test`.

- `JSUnitRunnerService.runTestMethodInternal` passed only `scopeOrAll` to `buildTestTarget`. For a name that is not a form or a module, that returns `new TestTarget(new Pair<>(activeSolution, scopeName))`, a whole-scope target. The method name was used only afterwards, in a `contains` filter on the results.
- Core (servoy-eclipse, `com.servoy.eclipse.model.test.TestTarget`) already has method-level targets: `TestTarget(Form, ScriptMethod)` and `TestTarget(String scope, ScriptMethod)`. `SolutionJSUnitSuiteCodeBuilder.addTestCaseIfNecessary` then emits only the test whose UUID equals the target's method, plus `setUp`/`tearDown`. `JSUnitTestRunnerUI` uses them. No core change is needed.
- Second cause, in the skill4servoy repo: `routes.md`, `SKILL.md`, `JSUnit-Tester.md`, `unittest-tooling.md` and `jsunit.md` said `runTestMethod` runs the whole scope and that a test must not be run by name. The orchestrator therefore sent the tester to `runJsUnitTests` and never called `runTestMethod`.

## 3. Design

### 3.1 Java: `JSUnitRunnerService`
1. After `buildTestTarget(scopeOrAll, activeProject)`, `runTestMethodInternal` calls the new private `narrowToMethod(target, testMethodName, activeProject)`:
   - form target (`getFormToTest() != null`): `form.getScriptMethod(name)`; if found, return `new TestTarget(form, method)`.
   - global scope target (`getGlobalScopeToTest() != null`): `activeProject.getEditingFlattenedSolution().getScriptMethod(scope, name)`; if found, return `new TestTarget(scope, method)`.
   - otherwise (ALL/null, module target, or the name is not a method of that form/scope) return the wide target unchanged, as before.
2. The result filter is `matchByName(allCases, testMethodName)`: the test cases whose name equals the trimmed name (`equalsIgnoreCase`), not `contains`. `testFoo` never returns `testFooBar`.
3. `buildTestTarget`, `runTests` and `runJsUnitTests` are unchanged.
4. Test seams: `runForTarget` went from private to package-private; `matchByName` is a package-private static.

The method lookup is case-sensitive (core's `getScriptMethod`). A wrong-case name falls back to the wide run, and the case-insensitive name match then finds the real test in the result. This is deliberate and documented in the tool description.

### 3.2 Java: `ServoyTestingServer.runTestMethod`
New tool and parameter descriptions: a form or global scope name in `scopeOrAll` runs only that one test (with `setUp`/`tearDown`) in about the time of one test plus the fixed client start-up; ALL, no scope or a module name runs everything and filters to the named test; the name is matched exactly; use `runJsUnitTests` for a whole scope.

### 3.3 skill4servoy
Done by the user in skill4servoy commit `e2dce66` ("pack: runTestMethod runs one test when scopeOrAll names its form or scope"), pushed: the five files `routes.md`, `skills/servoy-unittester/SKILL.md`, `agents/JSUnit-Tester.md`, `context/unittest-tooling.md`, `context/jsunit.md` now say that `runTestMethod` with the test's form or scope runs only that test, and that every launch still pays the client start-up, so one batched `runJsUnitTests` stays preferred over one run per test. The Servoy AI chat reads its own copy under `<solution repo>/.opencode/skills`, which has to be refreshed from the skills package before the new rules apply.

### 3.4 Known limits (accepted)
- Without a form or scope in `scopeOrAll` the whole target still runs and the result is filtered.
- A test declared in a parent form inherited by subforms probably runs once per inheriting form (core `addAllFormTests` filters only by method UUID). Not tested.
- A method that is not a `test…` method (for example `setUp`) is narrowed to, then reported by the existing "No test named …" branch.
- Each distinct single-method run creates its own saved launch configuration (core deletes the oldest beyond `MAX_CONFIG_INSTANCES`).

## 4. Implementation plan (status)

1. `JSUnitRunnerService.runTestMethodInternal` uses `narrowToMethod` and `matchByName` — done.
2. `ServoyTestingServer.runTestMethod` descriptions — done.
3. skill4servoy rule changes — done (commit `e2dce66`).
4. Unit tests (plain JUnit, Mockito) — done: `JSUnitRunnerServiceSingleMethodTest` (6 tests: `singleAndWholeRunDoNotLeak`, `formWithMethod`, `scopeWithMethod`, `unknownMethodKeepsWideTarget`, `allNullAndModuleKeepWideTarget`, `exactNameMatch`), plus a description test in `ServoyTestingServerTest`. They pass (6 of 6 for the new class).
5. Integration canaries in `RunTestMethodIntegrationTest` — written, not run: `…scopeScoped_runsOnlyThatTest` and `…thenRunTestsSameScope_runsAllTests`; the fixture gained a second test `test_pilot_passesAlwaysToo`.
6. Reviews: code review and test review APPROVED.

## 5. Acceptance criteria

- [x] `runTestMethod("<test>", "<scope or form>")` launches a method-level target: one test runs with its `setUp`/`tearDown`. Evidence: launch target `5|cloudSync_test|_baseAPI_test|test_authenticate_crmPassword_correctPath`, Script Unit Test view `Runs: 1/1`.
- [x] `testFoo` never returns `testFooBar`: exact name match; `test_getValidEndpoints` in `auth_endpoint_test` ran alone although three longer tests share its prefix.
- [x] ALL/null/module and unknown names behave as before (wide run, then filter). A wrong-case name falls back to the whole file.
- [x] The tool and parameter descriptions no longer say the full scope is executed and say when a single-test run happens.
- [x] `runJsUnitTests` and `buildTestTarget` are unchanged; `runJsUnitTests` on `_baseAPI_test` still reports all 23 tests. No new compilation errors.
- [x] The Servoy AI chat runs one test from a plain "run test …" prompt: after the skill4servoy update `Runs: 1/1`, 0.085 s.

## 6. Out of scope

- servoy-eclipse / Servoy core changes.
- Resolving a method name without a scope (searching all forms and scopes), ambiguity handling, case-insensitive method lookup, a result filter for inherited form tests.
- Reducing the client start-up cost of a launch.
- Changing the skill4servoy isolation rule ("isolation is proven by reading, not by running, there is no alone-run": `SKILL.md:129`, `JSUnit-Tester.md:434`).

## 7. Open questions

| Question | Owner | Status |
|---|---|---|
| Does a method-level target on a parent form run once per inheriting form? | Reviewer | Open: read from core code, never run; no form with tests in the test solution |
| Should the skill4servoy isolation lines (`SKILL.md:129`, `JSUnit-Tester.md:434`) change now that one test can run alone? | skill4servoy owners | Open |
| How does the chat's `.opencode/skills` copy get refreshed from the skills package? | Developer | Open |
| Run the two integration canaries (needs the app-server junction and a full workbench) | Developer | Open |
