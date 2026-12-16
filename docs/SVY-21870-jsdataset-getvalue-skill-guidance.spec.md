# Spec: SVY-21870 — Developer reads a JSDataSet with getValue(col) instead of getValue(row, col), Reviewer passes it

## 1. Goal
Stop the Developer agent from writing a one-argument `JSDataSet.getValue(col)` (plus `setRowIndex(i)`), and make the Reviewer agent fail such code as CRITICAL instead of passing it on a clean compile. The fix is skill text in the sibling repo `C:\Users\merae\git\skill4servoy`; no Servoy-Copilot Java code changes.

## 2. Background

### 2.1 The failure
In the SVY-21659 skilltest baseline `getopenordertotalsbycustomer-in-udm-orders-scope`, the Developer wrote:

```js
const ds = q.getDataSet(-1);
for (let i = 1; i <= ds.getMaxRowIndex(); i++) {
    ds.setRowIndex(i);
    result[ds.getValue(1)] = ds.getValue(2);
}
```

`JSDataSet.getValue` only exists as `(row, column)`. At runtime the JSUnit tests that reach the loop fail with `Can't find method com.servoy.j2db.dataprocessing.JSDataSet.getValue(number)`. It compiles clean (Rhino resolves the overload at runtime), and the Reviewer passed it. The same baseline passed in the previous run (1/2), so this is a model-sampling slip: the guidance needs reinforcing and better placing, not a new fact.

### 2.2 What the skill pack has today (from the triage report `docs/SVY-21870-triage.md`)
- `servoy-platform/context/api/jsdataset.md` documents `getValue(row, col)` (both 1-based) and uses the two-argument form in its examples. It never says that no one-argument form exists. The `rowIndex` property is described as "Current row cursor (1-based) ... Get or set", which invites the cursor-style model the agent used.
- The Developer's data-access routing row loads `servoy-developer/context/performance-patterns.md`. Its "Iteration and dataset reads" section has no stated dataset-read contract, and `jsdataset.md` is not routed from that row.
- The Reviewer has no rule for "call to a method or overload that does not exist on a Servoy object type". `severity.md` rule 8 ("Verify Servoy facts before asserting them") covers flagging from memory, not checking API calls in the diff.
- `servoy-agent-shared/context/data-layer-detectors.md` has detectors D1 to D6 and no dataset-read detector.

### 2.3 Git history
Carried over from the triage report. `jsdataset.md` last changed in `495f929`, earlier `272ce17` and `95f7cb5`. None removed a `getValue` warning; the pack never had a one-argument statement. Reviewer files were last touched in `119a6ea` (SVY-21871) and `2c53f76`. No version regression is involved. Related case SVY-21838 (placeholder `@properties` UUID on the same scenario) is a different defect and out of scope.

## 3. Design

Approach 1 from the triage report, approved: small additive edits, Reviewer first, then Developer. All paths are under `C:\Users\merae\git\skill4servoy\.opencode-shippable\skills\` (verified to exist).

### 3.1 Reviewer rule
- `servoy-reviewer/context/correctness.md`: add a new section "Dataset read: one-argument getValue / non-existent overload — CRITICAL". Content: every `getValue(` on a `JSDataSet` (result of `getDataSet`, `getDataSetByQuery`, `createEmptyDataSet`, `convertToDataSet`) must have two arguments, row first. `ds.rowIndex = i` / `setRowIndex(i)` followed by `getValue(col)` is wrong. A clean compile is not proof of valid API usage, because the dataset type is a Java object and a missing overload only fails at runtime. Severity CRITICAL: it fails every time the path runs, same class as the existing zero-result-columns rule. Add the section to the file's Contents list.
- `servoy-reviewer/context/severity.md` rule 8 (line 36): add a sentence that the same check applies in the other direction: an API call on a Servoy object type that appears in the diff must be checked against the API docs or the `servoy-model` doc tools before PASS, and a clean compile does not count as that check. Add a pointer to the new correctness section and list the dataset `getValue` case as CRITICAL.

### 3.2 Detector
- `servoy-agent-shared/context/data-layer-detectors.md`: add detector D7 "dataset read with a one-argument getValue" with the grep `\.getValue\(\s*[^,()]+\)` run per changed file (`path` = the changed file, as for all detectors). It is a candidate list: it also matches `getValue(` on non-dataset types (e.g. a record or a `JSVariable`), so a hit is checked against the receiver type. Add D7 to the Contents list.
- The file and its callers say "all six" / "the same six" (intro paragraph and the calibration line). Grep the skill pack for `six`, `D1–D6`, `D1-D6` and update every reference that names the detector count (Developer and Reviewer skills, any `SKILL.md` or context file that cites it). Add a D7 calibration figure only if measured; otherwise do not invent one.

### 3.3 Developer guidance
- `servoy-platform/context/api/jsdataset.md`:
  - At the top of "Reading Data" add a rail: only `getValue(row, col)` exists, there is no one-argument form, and `rowIndex` / `setRowIndex` does not feed `getValue`.
  - Change the `rowIndex` row in "Properties" to say it is a form/UI cursor and has no effect on `getValue`, `getRowAsArray` or `getRowObject`.
  - Mention `getRowAsArray(i)` and `getRowObject(i)` as the alternatives (already in the table; reference them from the rail).
  - Add the grouped-sum map loop from this ticket under "Common Patterns — reading and lookups": `result[ds.getValue(i, 1)] = ds.getValue(i, 2)`.
- `servoy-developer/context/performance-patterns.md`, section "Iteration and dataset reads" (line 177): add a one-line rule at the top of the section ("A JSDataSet read is `getValue(row, col)` only, 1-based, no one-argument form, `rowIndex` has no effect on it; see `servoy-platform/context/api/jsdataset.md` "Reading Data") plus the pointer. This is the file the Developer's data-access row already loads, so the rule reaches the agent without a routing change.
- Routing: also add the `jsdataset.md` pointer to the Developer's data-access routing row in `servoy-developer/SKILL.md` (read the file first and edit only if the row exists in that form; the triage did not read this file). Keep it to one added pointer, no new copy of the contract.

### 3.4 Non-goals of the design
No second copy of the `getValue(row, col)` table row. No harness change in Servoy-Copilot (the skilltest `verify` JSUnit already detected the defect as designed). No platform-side overload.

## 4. Implementation plan
Work in `C:\Users\merae\git\skill4servoy` (not in Servoy-Copilot). Step 0 is a read, the rest are edits. Paths relative to `.opencode-shippable\skills\`.

0. Read `C:\Users\merae\git\servoy-ai-skilltest-baselines\baselines\getopenordertotalsbycustomer-in-udm-orders-scope\export.json` and check whether the Developer opened `jsdataset.md` before writing the loop. This decides how much weight step 5 (routing) needs; do steps 1 to 4 either way.
1. `servoy-reviewer/context/correctness.md`: add the CRITICAL dataset-read section and its Contents entry (3.1).
2. `servoy-reviewer/context/severity.md`: extend rule 8 (line 36) with the API-call-in-the-diff check and the CRITICAL classification (3.1).
3. `servoy-agent-shared/context/data-layer-detectors.md`: add D7 and its Contents entry; fix the "six" wording in this file (3.2). Grep the whole `.opencode-shippable` tree for other "six" / D1-D6 references and update them.
4. `servoy-platform/context/api/jsdataset.md`: the rail, the `rowIndex` reword, the grouped-sum example (3.3).
5. `servoy-developer/context/performance-patterns.md`: the one-line rule and pointer under "Iteration and dataset reads"; `servoy-developer/SKILL.md`: the routing pointer if the data-access row exists (3.3).
6. Verify (see section 5): re-run the baseline several times and a Reviewer-only scenario.
7. Commit in `skill4servoy` (not Servoy-Copilot). The subject must contain the key and end with ` [ai]`, e.g. `SVY-21870 state getValue(row, col)-only rule for JSDataSet reads, add reviewer check and D7 detector [ai]`. Show the commit message and staged files to the user and wait for approval before committing. Push per the skill4servoy repo's own convention.
8. Optional, separate change: a negative baseline in `servoy-ai-skilltest-baselines` (as for SVY-21955), only if the user wants it.

## 5. Acceptance criteria
- [ ] `jsdataset.md` states that only `getValue(row, col)` exists, that `rowIndex` / `setRowIndex` does not affect `getValue`, and shows the grouped-sum read loop.
- [ ] `performance-patterns.md` "Iteration and dataset reads" carries the one-line rule and a pointer to `jsdataset.md`; the Developer data-access routing row points to `jsdataset.md` (or the step-0 finding shows it is not needed and this is noted in the commit).
- [ ] `correctness.md` has the CRITICAL dataset-read rule; `severity.md` rule 8 states that a clean compile is not proof of valid API usage and requires checking API calls on Servoy types in the diff.
- [ ] `data-layer-detectors.md` has D7 with the grep, and no file in the pack still says "six" detectors.
- [ ] A Reviewer-only run on a diff containing `ds.getValue(1)` yields a CRITICAL finding.
- [ ] The baseline `getopenordertotalsbycustomer-in-udm-orders-scope` is re-run several times (the failure rate was 1 in 2); the Developer no longer writes the one-argument form in those runs. Because model behaviour is non-deterministic, report the number of runs and the outcome, not a guarantee.
- [ ] The commit is in `skill4servoy`, carries `SVY-21870` in the subject and ends with ` [ai]`. There are no Servoy-Copilot Java changes.

## 6. Out of scope
- Any Servoy-Copilot Java change, and the skilltest harness (running the generated method before the Reviewer).
- Adding a `getValue(col)` overload to Servoy core or the MCP tool layer.
- SVY-21838 (placeholder `@properties` UUID on the same scenario).
- Making the Developer write or run tests (the baseline says not to).

## 7. Open questions
| Question | Owner | Status |
|----------|-------|--------|
| Did the Developer open `jsdataset.md` before writing the loop (baseline `export.json`)? Decides how much the routing change matters. | Implementer | open |
| Does `servoy-developer/SKILL.md` have a data-access routing row that should get the `jsdataset.md` pointer (not read in triage)? | Implementer | open |
| How many baseline re-runs count as sufficient evidence (suggested: at least 5)? | User | open |
| Add a negative baseline in `servoy-ai-skilltest-baselines`? | User | open |
