# Triage Report — SVY-21857

**Subject:** Servoy AI: running one JSUnit test runs the whole test file

**Verdict:** PROCEED

## Reported problem

The MCP tool `runTestMethod` is meant to run one JSUnit test. Instead it runs the whole scope/form (or the whole solution when no scope is given) and filters the results by name. A 52-test file costs 13 s even when one test is requested. Because the filter is a substring match, asking for `testFoo` also returns `testFooBar`. Agents that check tests one by one pay the full-file price every time. They also cannot verify that a test passes on its own, which is how test-order dependencies are found.

Acceptance criteria from the ticket:
- One test of a 50-test file runs exactly 1 test, in about the time of 1 test.
- `setUp` and `tearDown` still run around it.
- `testFoo` never also runs or returns `testFooBar`.
- The tool description no longer says it runs the whole file.

### Reproduction (user-confirmed)

In the Servoy AI chat the user asked "run test test_authenticate_crmPassword_correctPath". The JSUnit-Tester subagent reported "Servoy can't run a single test", ran the whole `_baseAPI_test` scope of `cloudSync_test` and returned 23 passed / 0 failed / 0 errors / 0 ignored. The test is at `cloudSync_test/_baseAPI_test.js:162` and is the only test with that name. The Eclipse JUnit view for that run shows Solution 'cloudSync_test' tests, Scope tests, `_baseAPI_test`, Runs 23/23 with all the `test_authenticate_*` tests. So the whole scope was launched, not the one method.

This matches the code path below exactly. For a scope name that is not a form or module, `JSUnitRunnerService.buildTestTarget` returns `new TestTarget(new Pair<>(activeSolution, "_baseAPI_test"))`, which is the `GLOBAL_SCOPE` target. That target selects every test of the scope, which is why the JUnit view lists 23 tests. The method name never reaches the launch. The agent's claim "Servoy can't run a single test" is wrong. It most likely comes from the tool description ("Executes the full test scope containing the method ... and filters results"), which tells the agent that single-method runs are not supported.

The `svyCloudUtils_test` error marker (valuelist `exampleDataRegions` on an inaccessible table `region`) is unrelated. It is the existing `errorMarkerNote` working as designed (SVY-21659) and needs no action in this case.

## Root-cause assessment

Confirmed in this repo, and the limitation is not in Servoy core. The single-method selection is dropped in `JSUnitRunnerService`: `runTestMethodInternal` passes only `scopeOrAll` to `buildTestTarget` and never resolves `testMethodName` to a `ScriptMethod`. The cause is entirely in Servoy-Copilot, in the MCP layer. Servoy core already supports single-method runs.

- `ServoyTestingServer.runTestMethod` (the `@Tool`) delegates to `JSUnitRunnerService.runTestMethod`. Its description says it "Executes the full test scope containing the method ... and filters results to the specified method name". The ticket asks for this text to change.
- `JSUnitRunnerService.runTestMethodInternal` calls `buildTestTarget(scopeOrAll, activeProject)`, which can only produce coarse targets:
  - `ALL`/null gives `new TestTarget(activeSolution)`, the whole flattened solution including modules.
  - A form gives `new TestTarget(form)`.
  - A module gives `new TestTarget(module)`.
  - Anything else gives `new TestTarget(new Pair<>(activeSolution, scopeName))`, a global scope.
  
  It then runs the launch, collects every `ITestCaseElement` of the session, and keeps those whose `getTestName().toLowerCase().contains(lowerMethod)`. The `contains` is the testFoo/testFooBar bug, and it is applied after the full run.
- Core already has the fine-grained targets:
  - `TestTarget(Form form, ScriptMethod testMethodToTest)` is type `FORM_METHOD`.
  - `TestTarget(String scope, ScriptMethod testMethodToTest)` is type `GLOBAL_METHOD`.
  - `SolutionJSUnitSuiteCodeBuilder.addTestCaseIfNecessary` emits only the method whose UUID equals `target.getTestMethodToTest().getUUID()`. It always emits `setUp` and `tearDown` and wires them into the generated TestCase class. This matches AC 1 and AC 2 without any core change.
  - The Script Unit Test view already does this: `JSUnitTestRunnerUI` (lines ~411-416) builds `new TestTarget(form, form.getScriptMethod(name))` or `new TestTarget(scopeName, fl.getScriptMethod(scopeName, name))`. `AdapterFactory.NodeSolutionUnitTestTarget` does the same for tree selections. So the ticket's "same as running one test from the Script Unit Test view" is accurate.
- The launch path needs no change. `RunJSUnitHandler.findSmartClientTestLaunchConfiguration(target)` reuses or creates a launch configuration keyed on `target.convertToString()`, and `convertFromString` already handles `FORM_METHOD` and `GLOBAL_METHOD`.

So the fix is to resolve the named method to a `ScriptMethod` up front and build a method-level `TestTarget`. The result-side name filter should become an exact match.

Details and traps for the fix, found while reading the code:
- Method resolution has to be exact, and case-insensitive to keep the documented tool contract ("Case-insensitive"). `ScriptMethod` lookups (`Form.getScriptMethod`, `FlattenedSolution.getScriptMethod(scope, name)`) are case-sensitive. Resolve by iterating the candidate methods and comparing with `equalsIgnoreCase`. Decide what to do if two methods differ only by case.
- `scopeOrAll` can be null/ALL, a form, a scope, or a module name. When it is null/ALL (or a module), the tool must search the solution's forms and global scopes, including modules via the editing flattened solution as AGENTS.md section 1c requires, for a script method with that name. Resolution outcomes:
  - 0 matches: return a clear error without launching anything. This is also cheaper than today's "No test named ... Tests found: ..." which needs a full run first.
  - 1 match: run it.
  - More than 1 match (same method name in several forms/scopes): do not silently pick one. Return an error listing the candidates and asking for `scopeOrAll`, or run each. This should be decided in the spec.
- Only methods whose name starts with `test` (`SolutionJSUnitSuiteCodeBuilder.TEST_METHOD_PREFIX`) are runnable. A method like `helper` with a method-level target produces the "does not have jsunit tests" error suite. Validate this up front and give a better message.
- Inheritance: `addAllFormTests` iterates `solution.getForms` and filters only by method UUID. The method-level path emits test code for every form whose flattened form contains that method UUID, so an inherited test could run once per inheriting form. A form-level `TestTarget` has `formToTest` set, but the `FORM_METHOD` variant sets `formToTest = null` (the form is kept in `testMethodsForm`). The spec must check this and either accept the behaviour or compensate on the result side. This is the one place where core behaviour might need a follow-up case in servoy-eclipse. Verify it with an integration test before deciding.
- `TestTarget.convertFromString` for `FORM_METHOD` uses `form.getScriptMethod(methodName)`, which may not find methods inherited from a parent form. It is only used when the launch configuration is re-read, but it must be tested with an inherited method.
- Launch-configuration churn: one saved configuration per method target, and `findSmartClientTestLaunchConfiguration` deletes configurations beyond `MAX_CONFIG_INSTANCES`. Many different single-method runs will cycle that list. This is acceptable but worth knowing.
- Result handling: with an exact single-method run, `formatSingleMethodResult` still works. The "multiple matches" branch and the substring `contains` filter can go. The "No test named ..." branch should remain for the case where the session returns nothing.
- Unit-test seam: `buildTestTarget` and `runTestMethodInternal` call `ServoyModelManager...getServoyModel()` statically and `new RunJSUnitHandler()` and `DLTKTestingPlugin` directly. The method-resolution logic (pure model walking: forms, scopes, modules, exact/case-insensitive match, ambiguity, non-`test` prefix) can be extracted into a package-private seam with the model mocked, matching the AGENTS.md test strategy. The real end-to-end run stays as one thin `integrationpde` canary (`RunTestMethodIntegrationTest` already exists). It should additionally assert that only the requested test is in the session and that `testFoo` does not return `testFooBar`.

## Ticket premise check

- The problem is real and in this project's code. Confirmed by reading `JSUnitRunnerService`.
- The ticket's proposed change ("only the named test runs, with its setUp and tearDown, like the Script Unit Test view") is right, and feasible without touching Servoy core, because `TestTarget` and `SolutionJSUnitSuiteCodeBuilder` already implement per-method targets.
- The "about as long as one test" criterion is only approximately achievable. Smart-client start-up and solution load are fixed costs of each launch and are not reduced by this change. The saving is the removal of the other tests' run time. The spec should say that.
- The ticket doesn't mention the ALL/null scope, where the current behaviour is even worse (the whole flattened solution including modules is run to find one method). The same fix covers it.
- The ticket doesn't cover duplicate method names across scopes/forms. That needs a decision (error with candidates vs run all).

## Approaches considered

1. **Resolve the named method to a `ScriptMethod` and use a method-level `TestTarget` (recommended).**
   - Pros:
     - Uses the same core mechanism as the Script Unit Test view.
     - No core change is needed.
     - Satisfies all four acceptance criteria.
     - Fails fast on "not found" without a launch.
     - The resolution logic is unit-testable with mocks.
   - Cons:
     - Method lookup across forms, scopes and modules has to be written and tested.
     - Needs a rule for duplicate names.
     - Possible inherited-form edge case (see above).
     - A launch is still a cold start (fixed cost).

2. **Keep running the scope but make the filter an exact match.**
   - Pros: tiny change; fixes only the `testFoo`/`testFooBar` criterion.
   - Cons: does not fix the actual problem (the whole file still runs, 13 s versus 1 s) and fails AC 1 and AC 2 (isolated run). Rejected.

3. **Add the method name to the existing coarse targets inside core (change servoy-eclipse).**
   - Pros: none over option 1.
   - Cons: duplicates what `TestTarget` already provides; a cross-repo change for nothing. Rejected.

4. **No code change.**
   - Pros: nothing to maintain.
   - Cons: the reported cost (about 5 minutes in a recent agent session) and the inability to verify test isolation remain. The behaviour contradicts the tool name `runTestMethod`. Rejected.

## Recommendation

PROCEED with approach 1.

> **Superseded in part (see "Addendum: what was found and built" at the end).** The scope below was the first plan. A resolver class, case-insensitive lookup, an ambiguity error and a container filter were dropped in favour of a ~20 line `narrowToMethod`. A second root cause, in the skill4servoy docs, was found during verification.

Scope for the spec (first plan):
- `JSUnitRunnerService`:
  - Add method resolution (forms, global scopes, modules via `getEditingFlattenedSolution()`).
  - Build `new TestTarget(form, method)` or `new TestTarget(scope, method)`.
  - Replace the `contains` filter with an exact match.
  - Handle 0, 1 and several matches, and the non-`test` prefix.
- `ServoyTestingServer.runTestMethod`: rewrite the tool and parameter descriptions (no "runs the full test scope"; say what `scopeOrAll` narrows). Check whether `TestingService`/skills docs elsewhere repeat the old text.
- Tests:
  - Plain JUnit for the resolution logic, with a seam for the model.
  - Extend `RunTestMethodIntegrationTest` as the canary (one test runs, setUp/tearDown run, `testFoo` vs `testFooBar`, inherited form method).
- Open decisions for the human: behaviour for a method name found in more than one scope/form, and whether the inherited-form edge case needs a core follow-up case.

## Git history findings

- `JSUnitRunnerService.runTestMethodInternal` and the `contains`-based filter predate this ticket. The recent commits touching this area (SVY-21241 empty-session guard, SVY-21414 `started >= total` terminal condition, SVY-21659 launch-prompt suppression) are about waiting for and completing runs, not about target selection, so the fix does not revert any of those decisions. Keep `isTerminalRun` and `LaunchPromptSuppressor` as they are.
- The `buildTestTarget` comment says ALL/null deliberately resolves to the whole flattened solution "because runTestMethod wants to locate a named method anywhere in the solution tree". That reasoning disappears once the method is resolved up front. Update the comment instead of preserving the behaviour.
- In servoy-eclipse, `TestTarget` `FORM_METHOD`/`GLOBAL_METHOD` and the `getTestMethodToTest()` UUID filter in `SolutionJSUnitSuiteCodeBuilder` already exist and are used by `JSUnitTestRunnerUI`. No prior spec for this exists in `docs/`.
- I did not run `git blame` on individual lines. The findings above come from reading the current source in both repos.

## Addendum: what was found and built

### A second root cause: the skill4servoy rules
The Java fix alone did not change what the Servoy AI chat did. In `skill4servoy` (`.opencode-shippable`) the orchestrator and tester rules said "`runTestMethod` runs the whole scope, there is no alone-run" and "do not run a single test by name": `routes.md`, `skills/servoy-unittester/SKILL.md`, `agents/JSUnit-Tester.md`, `context/unittest-tooling.md`, `context/jsunit.md`. The orchestrator read `routes.md` and sent the JSUnit-Tester to `runJsUnitTests` for the whole scope, so `runTestMethod` was never called (verified in the chat: it answered "the runner can't run one method alone"). These rules were true for the old Java code and are wrong for the new. So the ticket needs two changes: the Java runner in this repo, and the skill text in skill4servoy. The skill change was made and pushed by the user in skill4servoy commit `e2dce66` ("pack: runTestMethod runs one test when scopeOrAll names its form or scope"). Both were needed: the Java change makes one test run; the skill change makes the chat call it.

### The approach that was built (smaller than the first plan)
- `JSUnitRunnerService.narrowToMethod` (about 20 lines) runs after `buildTestTarget`. For a form target it looks up `form.getScriptMethod(name)`; for a global scope target it looks up `getEditingFlattenedSolution().getScriptMethod(scope, name)`. If the method is found it builds `TestTarget(form, method)` / `TestTarget(scope, method)`. Otherwise the wide target is kept. ALL/null and module targets are unchanged. `buildTestTarget` and `runTests` are untouched.
- The result filter changed from `contains` to a name match (`matchByName`, trimmed, `equalsIgnoreCase`).
- The tool and parameter descriptions of `ServoyTestingServer.runTestMethod` were rewritten.
- Dropped from the first plan: a resolver class, searching all forms/scopes for a name without a scope, the ambiguity error, case-insensitive method lookup (`getScriptMethod` is case-sensitive, so a wrong-case name falls back to the wide run and the filter then matches it), and a result filter for tests inherited by subforms.
- Test seam changes: `runForTarget` is package-private, and `matchByName` is a package-private static.

### Verification
- Code review and test review (SDD phases 3 and 5): APPROVED, no blocking findings.
- Servoy AI session in `cloudSync_test`, forced prompts, checked through the launch configurations Eclipse created: `5|cloudSync_test|_baseAPI_test|test_authenticate_crmPassword_correctPath` (Script Unit Test view `Runs: 1/1`, 0.101 s), the same with scope `_baseAPI_test.js`, and `5|cloudSync_test|auth_endpoint_test|test_getValidEndpoints` (its three longer-named siblings did not run). Before the fix the same scope gave `3|cloudSync_test|cloudSync_test|_baseAPI_test` and `Runs: 23/23`. A wrong-case name (`TEST_...`) falls back to the whole file by design. `runJsUnitTests` on `_baseAPI_test` still reports all 23 tests.
- After the skill4servoy update, a plain "run test test_authenticate_crmPassword_correctPath" in the chat (no scope typed by the user) runs one test: `Runs: 1/1`, 0.085 s.
- Not run: the two integration canaries in `RunTestMethodIntegrationTest` (they need the local app-server junction and a full workbench).

### Still open
- A test declared in a parent form that other forms inherit probably runs once per inheriting form (core `addAllFormTests` filters only by method UUID). Read from code, never run. The cloudSync_test solution has no forms with tests.
- `skills/servoy-unittester/SKILL.md:129` and `agents/JSUnit-Tester.md:434` still say "isolation is proven by reading, not by running, there is no alone-run". Not changed; a policy decision for the skill owners.
- Every `runTestMethod` call still pays the client start-up, so one batched `runJsUnitTests` stays cheaper than one run per test.
