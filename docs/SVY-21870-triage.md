# Triage Report - SVY-21870

**Subject:** [skills] Developer reads a JSDataSet with getValue(col) instead of getValue(row, col), Reviewer passes it

**Verdict:** PROCEED

## Reported problem

During the SVY-21659 skill-test baseline `getopenordertotalsbycustomer-in-udm-orders-scope`, the Developer agent
(kiro/claude-sonnet-5-5) built a correct grouped query and read the result like this:

```js
const ds = q.getDataSet(-1);
for (let i = 1; i <= ds.getMaxRowIndex(); i++) {
    ds.setRowIndex(i);
    result[ds.getValue(1)] = ds.getValue(2);
}
```

`JSDataSet.getValue` only exists as `(row, column)`. At runtime the 3 JSUnit tests that reach the loop fail with
`InternalError: Can't find method com.servoy.j2db.dataprocessing.JSDataSet.getValue(number)` (comment on the ticket).
The empty/null input tests pass because they return before the loop. The code compiles with 0 warnings and the
Reviewer passed it. The run is non-deterministic: the previous run of the same baseline passed (1/2).

The ticket also proposes fixes (in skill4servoy): (a) Developer: state the `getValue(row, column)` 1-based contract in
the query builder / dataset context with a read-loop example; (b) Reviewer: check `JSDataSet.getValue` calls for the
two-argument form, and do not treat a clean compile as proof of valid API usage.

## Root-cause assessment

**Not in this repo's Java code.** The failing behaviour is agent behaviour driven by the skill pack. The skills live in
the sibling repo `C:\Users\merae\git\skill4servoy`, under `.opencode-shippable\skills\` (the content `SERVOY_SKILLS_ZIP`
is built from). Skilltest baselines live in `C:\Users\merae\git\servoy-ai-skilltest-baselines`
(`baselines/getopenordertotalsbycustomer-in-udm-orders-scope/`). Servoy-Copilot only hosts the skilltest runner
(`bundles/com.servoy.eclipse.opencode.skilltest`), which worked as designed: it found the defect.

What the pack contains today (verified by reading the files):

- The contract is already documented correctly in `servoy-platform/context/api/jsdataset.md`: the table row
  `getValue(row, col)` says "both 1-based", and the reading examples use `getValue(i, 1)`. `querybuilder.md`,
  `performance-patterns.md` and `best-practices.md` also use the two-argument form in their examples.
- That doc says nothing negative: no statement that a one-argument `getValue` does not exist, and no warning that
  `setRowIndex` / `rowIndex` has no effect on `getValue`. Worse, the `rowIndex` property is documented as "Current row
  cursor (1-based) ... Get or set", which invites a cursor-style model (`rowIndex = i`, then read the column). The agent's
  `setRowIndex(i)` + `getValue(col)` is exactly that model. The cursor property is not described as separate from `getValue`.
- Routing is the gap. The Developer skill's routing table sends "any code that reads or writes data" to
  `context/performance-patterns.md`, and that file's dataset section ("Iteration and dataset reads") only shows two-arg
  calls inside examples, with no stated contract. `servoy-platform/context/api/jsdataset.md` is not routed from the
  Developer's data-access row, so an agent can write a dataset read loop without ever opening it. (I did not see the
  session transcript, so whether the agent opened `jsdataset.md` is unverified. The baseline's `export.json` could confirm it.)
- The Reviewer side: `servoy-reviewer/SKILL.md` and `context/severity.md` rule 8 already say "Verify Servoy facts before
  asserting them", but that rule covers flagging findings from memory, not checking that an API call in the diff exists.
  There is no Reviewer rule or detector for "call to a method or overload that does not exist on a Servoy object type".
  `servoy-agent-shared/context/data-layer-detectors.md` has a detector for a `QBSelect` with no result columns reaching
  `getDataSet`, but none for dataset read calls. Servoy's JS compile step cannot see this: the type of `ds` is a Java
  object, and a missing overload only fails at runtime (Rhino `Can't find method`). The ticket's point that "a clean
  compile is not proof" is right.
- Non-determinism (passed 1/2 runs) fits a model-sampling slip, not a deterministic skill gap. That makes it a
  reinforcement problem (stronger, better-placed guidance), not a missing-fact problem.

## Ticket premise check

The premise is partly right and partly incomplete.

- Right: Developer and Reviewer both need a stronger signal. The failure is real and reproducible from the attachment and comment.
- Incomplete: the ticket says to "state the contract" in the query-builder / dataset context. The contract is already
  stated in `jsdataset.md` and `querybuilder.md`. What is missing is (1) a one-line explicit "no one-argument form;
  `rowIndex` does not feed `getValue`" next to the data-access guidance the Developer actually loads, and (2) a pointer from
  the data-access routing row to `jsdataset.md` for any `getDataSet`/`getDataSetByQuery` result read. Adding a second copy
  of the same table row would not help.
- The Reviewer fix should be a concrete check, not just a general reminder: in the diff, every `getValue(` on a dataset
  must have two arguments (and `getValue(row, col)` argument order is row first), and API calls on Servoy types in the
  diff are checked against the API docs / `servoy-model` doc tools before PASS, because the compiler will not catch it.
  Rule 8 is the natural home.
- Deterministic backstop: a Developer self-check that actually runs the code (a JSUnit run of the new method) would
  catch it, but the baseline says "Do not write any tests yourself", so that is outside the scenario. The skilltest
  `verify` JSUnit already caught it, which is the intended detection layer for the pack.

## Approaches considered

1. **Skill-text fix in skill4servoy (Developer + Reviewer)** - pros: addresses both the agent that wrote the bug and
   the agent that missed it; small, additive edits; follows the ticket. Cons: model behaviour is non-deterministic, so
   a text change reduces but does not eliminate the chance of a repeat; needs repeated skilltest runs to show it.
   Concretely:
   - `servoy-platform/context/api/jsdataset.md`: add an explicit "only `getValue(row, col)` exists" rail at the top of
     "Reading Data", and a note that `rowIndex` is a cursor for the UI/form use only and does not affect `getValue`;
     add `getRowAsArray(i)` / `getRowObject` (2025.03+) as the alternatives; show the grouped-sum map loop from this ticket.
   - `servoy-developer` routing: for a data-access task that reads a `JSDataSet`, also load `jsdataset.md` section
     "Reading Data" (or inline the one-line rule in `performance-patterns.md` "Iteration and dataset reads").
   - `servoy-reviewer/context/correctness.md` (and a mention in `severity.md` rule 8): "dataset read calls: two-argument
     form only, row first; a clean compile is not proof; check API calls on Servoy object types against the docs", with
     severity CRITICAL (fails at runtime every time the path runs, same class as the existing zero-result-columns rule).
   - `servoy-agent-shared/context/data-layer-detectors.md`: a grep detector for `\.getValue\(\s*[^,()]+\)` on dataset variables.
2. **Make the skilltest harness catch it earlier** (e.g. run the generated method in the skilltest before the Reviewer) -
   pros: deterministic. Cons: changes the scenario design, not what the ticket asks, and the Developer is told not to
   write tests; the skilltest already detects it as designed.
3. **Platform-side change** (add a `getValue(col)` overload to Servoy core or the MCP tool layer) - cons: invents API
   that does not exist, wrong place, out of scope. Rejected.
4. **No code change needed** - pros: the doc already holds the right contract and the failure is intermittent (1/2).
   Cons: the same defect passed the Reviewer, which is a real, repeatable gap (no check for non-existent overloads), and
   the doc's `rowIndex` wording plausibly nudges toward the cursor misuse. Not acceptable as is, but it confirms the
   fix should be small and targeted.

## Recommendation

PROCEED with approach 1, in `C:\Users\merae\git\skill4servoy` (not in Servoy-Copilot Java code). Work is skill text plus
a skilltest re-run. Suggested order:

1. Reviewer first (the cheaper, higher-leverage check, because it catches every future variant of "API call that does not
   exist" for dataset reads): add the dataset `getValue` rule to `servoy-reviewer/context/correctness.md`, a pointer in
   `severity.md` rule 8, and the detector in `data-layer-detectors.md`.
2. Developer: the one-line contract in `performance-patterns.md` "Iteration and dataset reads" (the file the data-access row
   already loads) plus a routing pointer to `jsdataset.md`; harden `jsdataset.md` as described.
3. Verify by re-running the baseline `getopenordertotalsbycustomer-in-udm-orders-scope` several times (the failure is
   1/2), and by a Reviewer-only scenario on a diff containing `ds.getValue(1)` that must produce a CRITICAL finding.
   Consider a negative baseline in `servoy-ai-skilltest-baselines`, as was done for SVY-21955.
4. Keep the Jira key `SVY-21870` in the skill4servoy commit subject; related case SVY-21838 is a different defect on the
   same scenario (placeholder `@properties` UUID) and should be handled separately.

No Servoy-Copilot Java changes are needed. Open item for the implementer: read the baseline's `export.json` transcript to
confirm whether the Developer opened `jsdataset.md` before writing the loop, since that decides how much weight step 2
(routing) needs versus step 1.

## Git history findings

- skill4servoy: `jsdataset.md` last changed in `495f929` (convertToDataSet note); earlier `272ce17` (section splits + Contents)
  and `95f7cb5` (ES2020 modernisation of examples). None removed a `getValue` warning; the pack never contained a
  "one-argument form does not exist" statement (no occurrence of `setRowIndex` or "one-arg" in the file).
- Reviewer files last touched in `119a6ea` (SVY-21871, servo-default element rule) and `2c53f76`; no existing rule for
  non-existent method overloads.
- Baseline repo `servoy-ai-skilltest-baselines`: baseline `getopenordertotalsbycustomer-in-udm-orders-scope` exists with a
  JSUnit verify (`verify/scopes/skilltest_verify.js`), required, which is what detected the runtime error.
- No dependency or target-platform change is involved; this is not a version regression.
