# Spec: SVY-21880 — Servoy AI: the API documentation tools miss the constants of JSValueList and JSForm

## 1. Goal
`getAvailableMembersForType` and `getDocumentationForTypeMember` (bundle `com.servoy.eclipse.developer.mcp`, class `ServoyDevServer`) must also return the members of the type's SUPERTYPE CHAIN, as script-editor code completion does. Today `JSValueList` and `JSForm` resolve to a synthetic scope type that holds only `NAMES` / `INSTANCES`; the real constants (`CUSTOM_VALUES`, `DATABASE_VALUES`, `EMPTY_VALUE_ALWAYS`, `EMPTY_VALUE_NEVER`, `LIST_VIEW`, `RECORD_VIEW`, ...) sit on the supertype and are never visited, so the tools answer "Member '...' not found" and agents conclude the constant does not exist. The fix is general (all scope types / plugin types with a supertype), not a special case for two names.

## 2. Background

### 2.1 Jira
SVY-21880 (Bug, component Servoy AI). Description and acceptance criteria (no comments, no links):
- member list of `JSValueList` includes `CUSTOM_VALUES`, `DATABASE_VALUES`, `EMPTY_VALUE_ALWAYS`, `EMPTY_VALUE_NEVER`;
- documentation of `JSValueList.EMPTY_VALUE_NEVER` returns its description, not "not found";
- same for `JSForm.LIST_VIEW` and the other JSForm view constants;
- `NAMES` and `INSTANCES` are still listed;
- example: docs of `JSValueList.CUSTOM_VALUES` today = "Member 'CUSTOM_VALUES' not found" although the client prints 0; after the change: description and type Number.

### 2.2 Root cause (from triage `docs/SVY-21880-triage.md`, authoritative; code-reading, not runtime-probed)
- `ServoyDevServer.getDocumentationForTypeMember` (~line 1144) and `getAvailableMembersForType` (~line 1200) call `typeCreator.findType(null, typeName)` (with a `mapClassNameToScriptingName` fallback) and iterate only `type.getMembers()` (lines ~1170 and ~1232).
- servoy-eclipse `TypeCreator` registers `JSValueListCreator` / `JSFormCreator`; they build a synthetic type with only `NAMES` (and `INSTANCES`) and attach the real API class via `type.setSuperType(createType(null, "JSValueList", JSValueList.class))`. Constants are `public static final` fields (declared in `ISMValueList` / `IBaseSMForm` / `ISMForm`); `TypeCreator` (~line 730) reads `clz.getFields()` and marks them static.
- No git-history findings in the triage (no blame run). Lightweight note: the skill4servoy rail `servoy-agent-shared/context/tool-addressing.md:233` and `pack-maintenance/references/traps.md:29` already work around the defect.

### 2.3 Call sites of single-level `getMembers()` / `findType` in the bundle (grep over `bundles/com.servoy.eclipse.developer.mcp/src`)
| Call site | Decision |
|---|---|
| `ServoyDevServer.getDocumentationForTypeMember` (`type.getMembers()`, ~1170) | CHANGE: use shared helper |
| `ServoyDevServer.getAvailableMembersForType` (`type.getMembers()`, ~1232) | CHANGE: use shared helper |
| `CodeContextService.extractWebObjectMemberDocumentation` (`webObjectType.getMembers()`, ~449). Serves `getDocumentationForIdentifiers` through both `extractServoyApiDocumentationFromTypeCreator` (~283, same `findType` + scriptingName lookup, same blind spot, e.g. `JSValueList.CUSTOM_VALUES` in a script) and the web-object path (~440) | CHANGE: iterate `ServoyDocumentationService.collectMembers(type)`; keep the exact-case `equals` match and the first-match-returns behaviour (subtype first, so an own member still wins) |
| `CodeContextService` `findType` at ~267/272/430 | unchanged (lookups only; the members walk is the fix) |
| `ResolvedElementsProcessor` ~187-197 (`typeDecl.getSuperType()/getMembers()`) | LEAVE: works on the DLTK inference model `IRTypeDeclaration`/`IRMember` of script types in the user's file (already prints `superType` name), a different model than the `typeinfo.model.Type` of the API docs; not a documentation lookup |
| `ServoyDocumentationService` | has no `getMembers()` use (formatters only); hosts the new helper |
The implementer must re-run the grep (`getMembers()`, `getSuperType()`, `findType(`) over the whole bundle before finishing and add any further hit to this table in the PR description.

## 3. Design

### 3.1 Shared helper
Add to `ServoyDocumentationService` (pure, no OSGi/static dependency):
```java
public static List<Member> collectMembers(Type type)
```
- Walk `type`, then `type.getSuperType()`, then its supertype, ... Keep an identity `Set<Type> visited` (`Collections.newSetFromMap(new IdentityHashMap<>())`); stop on `null` or an already visited type (cycle guard). Null `type` returns an empty list.
- Result is ordered nearest type first (own members, then each ancestor in turn); within a type, `getMembers()` order.
- Dedupe: subtype wins on a name clash. An inherited member is skipped when a member already collected from a nearer type has the SAME KEY. Key = member kind + exact name (`Method` or `Property`) + for methods the list of parameter type names (null type = empty string). So an override is hidden, while overloads with a different parameter list are kept. All members of the SAME type are always kept (several overloads in one type never dedupe each other).
- Do not mutate the EMF model (`getMembers()` result is read only; copy into a new `ArrayList`).
- No special-casing of the names `JSValueList` / `JSForm`.

A second pure helper in the same class decides "constant": `public static boolean isConstant(Member m)` = `m instanceof Property && m.isStatic()` (confirm in the runtime canary that `ISMValueList`/`IBaseSMForm` constants report `isStatic()==true`; `TypeCreator` ~730 marks them static; `ResolvedElementsProcessor` already reads `member.isStatic()`).

### 3.2 `getDocumentationForTypeMember`
Match `memberName` (case-insensitive, as today) against `collectMembers(type)` instead of `type.getMembers()`. Everything else is unchanged: "not found" message `Error: Member '<m>' not found in type '<type.getName()>'` (now only when the member is on no level of the chain), the `=== DOCUMENTATION FOR: <type>.<member> ===` header, the `[Note: N overloads found]` and `--- OVERLOAD i of N ---` blocks, `formatMemberDocumentation(member, type.getName())`. For an inherited member the caller sees the REQUESTED type name (e.g. `SIGNATURE: JSValueList.CUSTOM_VALUES: Number`), NOT the declaring supertype: the declaring type is deliberately not shown (it is an implementation detail of the scope-type creator, the agent addresses the member through the name it asked for).

### 3.3 `getAvailableMembersForType`
- `memberFilter` regex (case-insensitive, full `matches`) applies to `collectMembers(type)`.
- Split as today into methods and properties; properties are further ordered: constants first (`isConstant`), then other properties; collected-order otherwise.
- Output format is unchanged: header, `Filter:` line, `Total found: N members` (N now includes inherited members), then `METHODS (n):` and `PROPERTIES (n):` sections (section order unchanged), then the WARNING line. No new section, no declaring-type annotation; inherited members appear as ordinary lines in their section using `formatMemberSignature`.
- Truncation (`MEMBERS_THRESHOLD = 50`, unchanged value and warning text): when `totalFiltered > 50`, only 50 members are printed, chosen in the priority order CONSTANTS, then other PROPERTIES (so `NAMES`/`INSTANCES` are kept), then METHODS. Each section still prints in its natural order and its header count stays the section's full count. Replace the current budget logic (methods first; the `count = methods.size()` start of the properties loop) with one budget over that priority order. The warning `[WARNING: <total> members found, showing first 50. Use memberFilter with regex like 'get.*', 'show.*', or 'is.*' to narrow results]` keeps its exact text; it is the hint for narrowing, constants no longer get hidden by it. When not truncated the output is identical to today apart from inherited members.
- Because the inherited members raise counts (JSForm lists many methods), the existing description text of the tool ("Truncates at 50 members - use memberFilter ...") stays valid; extend it with one sentence: "Includes members inherited from supertypes; constants are listed first." (tool description is the only API text touched).

### 3.4 Testability seam (production change)
Both tools currently call the static `TypeProviderFactory.getTypeProvider().getTypeCreator()`, which cannot run in plain JUnit. Add to `ServoyDevServer`, next to the existing `getServoyModel()` seam, and use it in both tools:
```java
protected com.servoy.eclipse.debug.script.TypeCreator getTypeCreator() {
    return com.servoy.eclipse.debug.script.TypeProviderFactory.getTypeProvider().getTypeCreator();
}
```
Behaviour preserving (same call, same "Error: TypeCreator not available" path when it returns null). A plain test subclasses `ServoyDevServer`, overrides `getTypeCreator()` with a Mockito mock whose `findType(null, name)` returns mocked `Type`s. Fallback if `TypeCreator` proves unmockable in plain JUnit (static initializer pulling OSGi classes): replace the seam by `protected Type findType(String typeName)` that wraps the whole lookup (typeCreator + `mapClassNameToScriptingName` fallback), keeping the error text for "not available" by throwing/returning a sentinel; decide at implementation and record it in the PR. The same optional seam is NOT needed in `CodeContextService` (its change is covered through the pure helper test, see 4/5).

Statics the production path touches (must not be reached in plain tests): `TypeProviderFactory.getTypeProvider()` (behind the seam), `ServoyLog.logError` (only in the `catch (Exception)` path; tests must not trigger it; `ServoyLog` may use the Activator), `new ServoyDevServer()` field initializers (already constructed in plain `ServoyDevServerTest`, so safe). `ServoyDocumentationService` and `collectMembers` touch no statics.

## 4. Implementation plan
1. `ServoyDocumentationService`: add `collectMembers(Type)` and `isConstant(Member)` (imports by hand, sorted: `java.util.ArrayList/Collections/IdentityHashMap/List/Set`, existing `org.eclipse.dltk.javascript.typeinfo.model.*` already imported - check what is). Match the file's brace style (Allman, as in the file).
2. `ServoyDevServer`: add the `getTypeCreator()` seam (file uses K&R-style braces in the tool section: match the surrounding style), replace the two inline typeCreator lookups, switch both member loops to `collectMembers`, constants-first split and the single 50-budget truncation, add the sentence to the tool description. Keep all message strings as they are.
3. `CodeContextService.extractWebObjectMemberDocumentation`: iterate `ServoyDocumentationService.collectMembers(webObjectType)` (Allman braces, tabs as in the file).
4. Tests (section 5).
5. For every new/changed file: run `getCompilationErrors` and check the WARNINGS too (not only errors); never run `formatFile`; add imports by hand in sorted order; match each file's brace style.

## 5. Tests
Plain JUnit 5 + Mockito, per AGENTS.md: no reflection, no bundle Activator, tests in the `plainjunit` packages (`@DisplayName` on methods only, no class-level, no `Assumptions`). The seam makes the tool methods drivable through their PUBLIC methods.

### 5.1 `ServoyDocumentationServiceTest` (existing, `plainjunit/services`) — `collectMembers` / `isConstant`
Mocked `Type` / `Property` / `Method` (Mockito, `getMembers()` returning `ECollections`/`BasicEList` or a Mockito-mocked `EList` via `new BasicEList<>(list)`):
- own member only; supertype member inherited; 3-level chain order (nearest first);
- same name+kind in subtype and supertype: subtype wins (single entry, the subtype instance);
- overloads with different parameter types in sub/supertype are both kept; two overloads in the same type both kept;
- cycle (A.superType=B, B.superType=A) terminates, each member once; self-reference;
- `null` type -> empty list; `null` supertype ends the walk;
- `isConstant`: static Property true; static Method false; non-static Property false.

### 5.2 `ServoyDevServerTest` (existing, `plainjunit/servers`) or a new `ServoyDevServerDocumentationToolsTest` in the same package — through the public tools
Test subclass overrides `getTypeCreator()`; mock `findType(null,"JSValueList")` -> type with own `NAMES` property and supertype carrying static properties `CUSTOM_VALUES`, `DATABASE_VALUES`, `EMPTY_VALUE_ALWAYS`, `EMPTY_VALUE_NEVER` (with `getDescription()` and a `Number` type mock) plus a method.
- `getAvailableMembersForType("JSValueList", null)` contains all four constants and `NAMES`; `Total found` counts them; no new section header appears.
- `getDocumentationForTypeMember("JSValueList", "custom_values")` (case-insensitive) returns `SIGNATURE: JSValueList.CUSTOM_VALUES: Number` and the description, not "not found"; the header uses the requested type name.
- member only on the supertype with a subtype override: documentation returns the subtype's.
- unknown member still `Error: Member 'x' not found in type 'JSValueList'`; unknown type unchanged; `findType` null -> `Error: TypeCreator not available`-path via override returning null.
- truncation: 60 methods + 4 constants + `NAMES` -> output contains all 4 constants and `NAMES`, exactly 50 member lines, header counts are section totals, WARNING text exact; with `memberFilter` `"EMPTY_.*"` returns only the two EMPTY_VALUE_* constants and prints `Filter:`; 30 members total -> not truncated, no warning.
- `JSForm` analog (`LIST_VIEW`, `RECORD_VIEW`) incl. mapping fallback: `findType(null,"JSForm")` null and `controller` found.
- `CodeContextService`: if `extractWebObjectMemberDocumentation` is private, do not use reflection; its logic is covered by `collectMembers` tests (5.1) and the integration canary below (call through `getDocumentationForIdentifiers`). If package-private access is trivial (same package `services`), a direct test is allowed, but do not widen to public.

### 5.3 Integration canary (thin; real runtime proof of the open risk)
Extend `tests/com.servoy.eclipse.developer.mcp.tests/src/test/java/com/servoy/eclipse/developer/mcp/integrationpde/DocumentationToolsIntegrationTest.java` (existing; `devServer` field, tests like `testGetAvailableMembersForType_success`):
- `testGetAvailableMembersForType_JSValueList_includesConstants`: result has no `Error`, contains `CUSTOM_VALUES`, `DATABASE_VALUES`, `EMPTY_VALUE_ALWAYS`, `EMPTY_VALUE_NEVER` and `NAMES`.
- `testGetAvailableMembersForType_JSForm_includesViewConstants`: contains `LIST_VIEW`, `RECORD_VIEW` and `NAMES`.
- `testGetDocumentationForTypeMember_JSValueList_constant`: `getDocumentationForTypeMember("JSValueList","EMPTY_VALUE_NEVER")` does not start with `Error` and contains `SIGNATURE: JSValueList.EMPTY_VALUE_NEVER`; description is non-empty (assert `DESCRIPTION:` present — if it is missing at runtime that is the open risk, see section 7).
Run with `eclipse-pde_runJUnitPluginTests` (launcher `PDEIntegrationTestsBaseCopy-<branch>`, class `DocumentationToolsIntegrationTest`).

## 6. Acceptance criteria
- [ ] `getAvailableMembersForType("JSValueList")` lists `CUSTOM_VALUES`, `DATABASE_VALUES`, `EMPTY_VALUE_ALWAYS`, `EMPTY_VALUE_NEVER`; `NAMES` (and for `JSForm` `INSTANCES`) still listed.
- [ ] `getAvailableMembersForType("JSForm")` lists `LIST_VIEW`, `RECORD_VIEW` and the other view constants.
- [ ] `getDocumentationForTypeMember("JSValueList","EMPTY_VALUE_NEVER")` and `("JSForm","LIST_VIEW")` return signature + description + type, not "not found".
- [ ] Supertype chain walked with a visited guard; subtype wins; overloads with different parameter types kept; no name special-casing.
- [ ] Constants are never hidden by the 50-member truncation; warning text and threshold unchanged; result formats and error messages unchanged apart from the new inherited members; the declaring type is not shown.
- [ ] `getDocumentationForIdentifiers` (CodeContextService) resolves inherited members too; `ResolvedElementsProcessor` deliberately unchanged.
- [ ] Plain tests of section 5.1/5.2 pass without OSGi (Jenkins plain surefire); integration canary of 5.3 passes.
- [ ] No compilation errors AND no new warnings in every new/changed file; `formatFile` was not run; imports sorted by hand.

## 7. Out of scope
- skill4servoy: softening the `servoy-agent-shared/context/tool-addressing.md:233` rail and `pack-maintenance/references/traps.md:29` after the fix ships (separate optional follow-up: ask skill4servoy to relax the "not found is never proof" rail).
- servoy-eclipse `TypeCreator` changes (scope type creators, static-field handling at ~730). If the canary shows constants missing/without descriptions on the supertype, a separate servoy-eclipse case is needed, NOT part of this change.
- `ResolvedElementsProcessor`, the reference-only bundles (`servoypilot*`), changing result formats or adding new output sections.

## 8. Open questions
| Question | Owner | Status |
|---|---|---|
| Runtime risk: does the supertype of `JSValueList` / `JSForm` really carry the static constants WITH descriptions and `isStatic()==true` (interface constants of `ISMValueList`/`IBaseSMForm`/`ISMForm`)? Proven only by the 5.3 canary (real `getAvailableMembersForType("JSValueList")` must contain the four constants; `JSForm` `LIST_VIEW`, `RECORD_VIEW`). | implementer / test run | closed: the canary passes against the real runtime (constants listed, `DESCRIPTION:` present; JSForm is truncated to exactly 50 lines with the constants kept) |
| If `isConstant` (static Property) misses some constants at runtime, extend it (e.g. `isReadOnly()`) or order by "static first"? Assumption: static Property is enough. | implementer | open |
| Can `TypeCreator` be mocked in plain JUnit (static init)? Fallback seam `findType(String)` described in 3.4. | implementer | decided: NO seam. `mock(TypeCreator.class)` fails under plain surefire (its static initializer reaches `com.servoy.eclipse.ui.Activator` and the Eclipse preferences service). Per the user, no production change that is not strictly needed (Copilot must run against all Servoy versions), so the `getTypeCreator()` seam and the plain tool-level test were dropped. The tools keep calling `TypeProviderFactory` directly; tool behaviour (incl. the 50-member truncation) is covered by the integration canary in `DocumentationToolsIntegrationTest`, the member walk by the plain `collectMembers`/`isConstant` tests. |
| Does the supertype EMF reference need proxy resolution (`eIsProxy`) in `collectMembers`? Code completion works through `getSuperType()` directly, assumption: no. | implementer | open |
