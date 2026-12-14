**Owner of the defect: Servoy-Copilot (bundle com.servoy.eclipse.developer.mcp, ServoyDevServer doc tools). Not the skills repo, not servoy-client, not servoy-eclipse.**

# Triage Report — SVY-21880

**Subject:** Servoy AI: the API documentation tools miss the constants of JSValueList and JSForm

**Verdict:** PROCEED

## Reported problem
`getAvailableMembersForType` / `getDocumentationForTypeMember` for `JSValueList` and `JSForm` list only `NAMES` (and `INSTANCES`). Constants such as `CUSTOM_VALUES`, `DATABASE_VALUES`, `EMPTY_VALUE_ALWAYS`, `EMPTY_VALUE_NEVER`, `LIST_VIEW`, `RECORD_VIEW` return "Member '...' not found". Agents read that as "does not exist". The ticket proposes: also return the members of the API class itself, as script-editor code completion does.

## Root-cause assessment
Evidence is from code reading. I did not run a JSON-RPC probe against port 8087/8089.

1. Both tools in `ServoyDevServer` (lines ~1144 and ~1200) call `typeCreator.findType(null, typeName)` and then iterate only `type.getMembers()`. Neither walks `type.getSuperType()`.
2. For the names `JSValueList` and `JSForm`, `TypeCreator` (servoy-eclipse, `com.servoy.eclipse.debug`) registers scope types: `addScopeType("JSValueList", new JSValueListCreator())` at line 602 and `JSFormCreator` at line 603.
3. These creators build a synthetic type. Its own `getMembers()` holds only `NAMES` (`JSValueListCreator`, ~5544) or `INSTANCES` and `NAMES` (`JSFormCreator`, ~5680-5699).
4. The real API class is attached only as `type.setSuperType(createType(null, "JSValueList", JSValueList.class))` (~5537/5674). Completion in the script editor resolves members through the supertype chain. The MCP tools do not, so they stop at the generated type. This matches the ticket's "stop at the generated constants type".
5. The constants exist in servoy-client as `public static final int` fields on the interface `ISMValueList`, which `JSValueList` implements (e.g. `EMPTY_VALUE_NEVER = IValueListConstants.EMPTY_VALUE_NEVER`, ISMValueList:57). The JSForm view constants are declared via `IBaseSMForm#LIST_VIEW` and `ISMForm`. `TypeCreator` line ~730 reads `clz.getFields()` and marks them static, so they should be present on the supertype. This is not confirmed at runtime.

Component verdicts:
- **(a) Servoy-Copilot: owns the defect.** The tools ignore the supertype chain.
- **(b) skill4servoy: not the cause.** It already works around the bug. `servoy-agent-shared/context/tool-addressing.md:233` has a "Rail" saying a "not found" for `JSValueList` constants is never proof of non-existence, and it lists the four values. `pack-maintenance/references/traps.md:29` records the same trap. Once the tools are fixed, that rail can be softened.
- **(c) servoy-client / servoy-eclipse / doc generator: not the cause.** The constants are present in the class model, and the same `TypeCreator` serves the editor, which shows them. The design of the scope-type creators (`NAMES`/`INSTANCES` on a synthetic subtype) is intentional.

## Ticket premise check
The premise holds. "Return the members of the API class as code completion does" matches the cause. One refinement: do this by walking `getSuperType()` in the two tools, with a visited-set guard and subtype-wins on name clashes. Do not special-case the two class names. Other scope types, such as `JSPermission` (also a creator with a supertype) and the plugin types, probably have the same blind spot. The Jira note about "the generated constants type" is accurate for these two.

## Approaches considered
1. Walk the supertype chain in `getAvailableMembersForType` and `getDocumentationForTypeMember` through a shared helper that collects members of the type and its ancestors (dedupe by name and signature, subtype first). Pros: general, small, matches completion, fixes all scope types. Cons: member counts grow, so the 50-member truncation hits sooner and the `memberFilter` hint matters more. The helper needs unit tests with Mockito-mocked types.
2. Special-case constants for `JSValueList` and `JSForm` only. Pros: minimal output change. Cons: hack, leaves other scope types broken.
3. Fix on the skills side (static docs). Pros: none beyond what the existing rail already does. Cons: the tool still lies by saying "not found", and the skill copy can drift.
4. No code change. Cons: the defect stays and agents keep treating "not found" as "does not exist". Only the rail mitigates it.

## Recommendation
PROCEED with approach 1, in Servoy-Copilot only.
- Add a helper in `ServoyDocumentationService` or `ServoyDevServer`, e.g. `collectMembers(Type)`, that walks `getSuperType()` with a cycle guard. Use it in both tools. Check `getDocumentationForIdentifiers` / `CodeContextService` for the same single-level lookup.
- Keep the `NAMES` and `INSTANCES` listing.
- When listing, consider grouping constants separately or listing them first so truncation does not hide them.
- Tests are plain JUnit with Mockito, per AGENTS.md. Subclass the server and seam `TypeCreator` lookup if needed. Mock a `Type` with a `superType` carrying static `Property` members, and assert that `CUSTOM_VALUES` is found. Keep one integration canary if it is cheap.
- After the fix, ask skill4servoy to relax the `tool-addressing.md` rail. That is a separate, optional follow-up.
- Open risk: confirm at runtime (probe or test) that the supertype for `JSValueList`/`JSForm` really contains the static constants with descriptions. If some are missing (e.g. interface constants), `TypeCreator` line ~730 would need a servoy-eclipse change. I consider that unlikely, because code completion shows them.

## Git history findings
None gathered (no blame run). The skill4servoy rail shows the problem was known and worked around there. `DocumentationService` as named in the brief does not exist; the class is `ServoyDocumentationService`. The older `servoypilot` bundle has an unrelated `DocumentationToolsHelper`, which is reference-only.
