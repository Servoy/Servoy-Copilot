# Spec: SVY-21965 — Skill-test harness answers the Orchestrator's go-ahead gates from the golden follow-ups

## 1. Goal
Single-run skill-test baselines ask for a whole task in one prompt. The Orchestrator keeps a spec go-ahead gate (rule 3c in skill4servoy, SVY-21621): it writes `handoff/<TASK>/spec.md`, stops and asks for approval. Nobody answers it in a skill test, so the trial ends with nothing built and the scenario fails. Whether the gate appears depends on how the model classifies the task, so scenarios flip between pass and fail and raise FLAKY/REGRESSION trend alerts that say nothing about the skills.

The harness will detect that a run stopped at a gate and answer it with the reply the **golden export recorded** for that scenario (e.g. `go`, `approve`, `yes`, `go ahead`). It repeats this when the run stops at a further gate, up to a fixed cap, and falls back to a default reply when the golden has none. Verification then runs as before. The skill policy stays unchanged.

## 2. Background
Full analysis: `docs/SVY-21965-triage.md` (approved approach 1, harness only). This spec refines it in two ways the triage left open: the reply text comes from the golden instead of a fixed constant, and several gates are handled, not one.

### 2.1 Current runner flow
`SkillTestRunner.runBaseline` (bundle `com.servoy.eclipse.opencode.skilltest`, package `com.servoy.eclipse.opencode.skilltest`) runs one prompt per trial: `client.promptAsync(sessionId, prompt, effectiveAgent, effectiveModel)` then `client.waitForCompletion(sessionId, POLL_INTERVAL, cancel)` (lines ~287-288). Afterwards everything (`exporter.export(sessionId)`, `actual.getRequestTokens()`, `sessionTree = sessionId + client.descendants(sessionId)`, `readFinalAnswer`) is keyed by the root session id, so further prompts on the same session before line ~290 need no restructuring.

### 2.2 The golden already records the replies
Every baseline folder (`servoy-ai-skilltest-baselines/baselines/<id>/`) holds the golden `export.json`, loaded by `BaselineLoader` into `Baseline`'s golden `SessionTranscript`. In the real library 13 of 23 goldens contain a second user message right after the Orchestrator's gate, with the reply the author gave: `go` (most), `approve`, `yes`, `approved`, `go ahead`. The other 10 have a single user message. `orchestrator-form-plus-unittest` is `[user: prompt] ... spec, stop ... [user: go] ... Developer dispatched`.

`SessionTranscript` exposes only the first prompt (`getPrompt()`), not later user turns, and nothing about what each reply answered. It needs a small addition (3.1): each follow-up is stored with the assistant text it answered, so a reply is only reused for a similar question.

### 2.3 Existing building blocks
- `OpencodeHttpClient.promptAsync` / `waitForCompletion(sessionId, interval, cancel)`. `waitForCompletion` returns on idle of the root session and a quiet tree; it throws `IOException` on stall or attempt timeout and `InterruptedException` on cancel. Every extra turn therefore needs no special timeout handling: the same throw paths end the trial as today.
- `outcome.AcceptanceJudge.lastAssistantText(JsonNode messagesEnvelope)` (public static) returns the last assistant text of a `{messages:[...]}` envelope; `client.getExport(sessionId)` / `client.getMessages(sessionId)` return that shape.
- The extra turns land in the same session, so tool-call count, tokens, the per-request token list and Kiro usage (`RunMetrics`, derived from the root session) already include them. `RunMetrics` is not changed.
- `resolveAgent(baseline)` gives `effectiveAgent`.

### 2.4 Git history
Lines 284-288 come from 2bb609dbf (fire-and-poll). Later commits on the file (bef151ea, e1e502f1, c40303e8, 5798975c, e1fba9b6) concern subagent sessions, failed-trial artifacts and the judge; none touch gate handling. No earlier spec exists for SVY-21621 or SVY-21965.

## 3. Design

### 3.1 `SessionTranscript.getFollowUps()` (golden replies, paired with their question)
Add a nested immutable `record FollowUp(String question, String reply)` and `List<FollowUp> getFollowUps()`: one entry per user message after the first, in order, unmodifiable, empty when there are none.
- `reply` is the text of the user message. `question` is what it answered: the last non-blank assistant text found before that user message in the golden (`""` when there is none). Blank replies are skipped.
- Filled by `fromExport` while it walks `messages`. A message counts as a user turn exactly when its resolved `role` is `user` (the existing role resolution: `role`, v2 `type`, or `info.role`). `synthetic`, `idle` and `assistant` messages never count (a `<background-result ...>` message is `synthetic`, not `user`). The walk remembers the last non-blank assistant text seen so far, so a later user turn is paired with the assistant text directly before it, even when the assistant message was split over several messages.
- The text of a user message is read the way the first prompt is: top-level `text` (v2), else the concatenation of its `text` parts in `content`/`parts`. The text of an assistant message is the concatenation of its `text` parts (v2: `content` items of type `text`). Both export shapes must work (the real goldens use `info.role` + `parts`).
- Add the list to the full constructor as one more overload; existing constructors delegate with an empty list, so no caller changes.
- `fromMessageResponse` leaves it empty.

### 3.2 `GoAheadGate` (new, pure, stateful per trial)
Package `com.servoy.eclipse.opencode.skilltest`, package-private final class, no I/O, no OSGi, no logger, no HTTP. One instance per trial attempt:

```java
GoAheadGate(List<SessionTranscript.FollowUp> golden)   // null/empty allowed: default only
Optional<String> nextReply(String lastAssistantText)    // reply to send now, or empty
int answered()                                          // replies handed out so far
```

`nextReply` returns a reply only when ALL hold:
0. **The run has not finished:** the last 1500 characters of `lastAssistantText` contain neither a commit cue (a whole word `commit`, `commits`, `committed`, `committing`, `push`, `pushed`, `pushing`, case-insensitive) nor a completion cue (`reviewer passed`, `review passed`, `passed the review`, `passed review`). When one is found the gate marks itself **finished** (`finished()` returns true) and never answers again in this attempt, whatever later texts say. Rationale: the harness must never approve a commit (skill tests never commit), and a run that reports a passed review is done; answering it only adds turns. Checked against the real library: none of the 13 golden gate texts contains a commit or completion cue, and 18 of the 23 golden final reports contain one. Of the 5 that do not, `api-ws_read-sql-injection`, `customercard-form-issues` and `form-with-button-and-label` end without an approval cue, so rule 2 gives them no reply. `building-order_tabs-tab-panel-form-in-servoy` ends with "Once you confirm the IDE is clear, say the word and I'll re-dispatch" (a stalled run, not a commit), so it would get one `go`; that is acceptable because it only asks to continue the build.
1. **Budget left:** `answered() < cap`, where `cap = max(MAX_REPLIES, golden.size())` and `MAX_REPLIES = 3`. The cap bounds cost: a model that keeps asking cannot loop.
2. **The run stopped asking:** `lastAssistantText` is non-blank and its last 1500 characters contain an approval cue (case-insensitive, constants in one `private static final` list): `go-ahead`, `go ahead`, `reply "go"`, `reply with`, `say "go"`, `approve`, `approval`, `confirm`, `ok to proceed`, `shall i proceed`, `want me to proceed`, `before the build`, or the text ends with `?`. A finished run's report that mentions none of these gets no reply.

**Choosing the reply (match by question).** Among the golden entries not used yet in this trial, compute `similarity(entry.question, lastAssistantText)` and take the entry with the highest score (the earliest one on a tie). When that score is at least `MIN_SIMILARITY` (0.3), its `reply` is sent and the entry is marked used (each golden entry is used at most once). Otherwise, or when no unused entry is left, `DEFAULT_REPLY = "go"` is sent.

`similarity(a, b)` is the Jaccard index of the two word sets: both texts are cut to their last 1500 characters, lower-cased, split on non-letter/digit characters, words shorter than 3 characters dropped, empty set on either side gives 0. It is a private static method with no dependencies, so it is unit-testable on its own. The constants (`MIN_SIMILARITY`, the tail length, the minimum word length) sit in one place so they are easy to tune.

Decision: the **golden says what to reply** (paired with the question it answered, so the reply is not applied to a different question and does not depend on the gates arriving in the same order); the **runtime text check says whether this run actually stopped**. Matching on the question text is the only run-time signal available after the first gate, because a structural signal (no subagent session) no longer holds when a later gate follows a Developer dispatch. A wrong match costs a wasted turn at most, bounded by the cap; no match costs the default `go`.

### 3.3 Applicability
The check runs only when `effectiveAgent` is null or contains `orchestrator` (case-insensitive). For any other explicit agent no check and no prompt happens, because those never hit this gate.

### 3.4 Runner integration (`SkillTestRunner`, after the first `waitForCompletion`)
```java
client.promptAsync(sessionId, prompt, effectiveAgent, effectiveModel);
client.waitForCompletion(sessionId, POLL_INTERVAL, cancel);
// SVY-21965
answerGoAheadGates(client, sessionId, baseline, effectiveAgent, effectiveModel, cancel);
```
`answerGoAheadGates` (private method, keeps the loop readable):
1. Return at once if the agent does not apply (3.3).
2. `GoAheadGate gate = new GoAheadGate(baseline's golden transcript .getFollowUps())`, `null`-safe: a baseline without a golden, or a golden without follow-ups, uses the default (`new GoAheadGate(List.of())`).
3. Loop: read the last assistant text (`AcceptanceJudge.lastAssistantText(client.getExport(sessionId))`, falling back to `client.getMessages(sessionId)`; any `IOException` ends the loop silently with a log line). `gate.nextReply(text)`; when empty, stop. When the trial is cancelled, stop. Otherwise log `[skilltest] <id> answered go-ahead gate <n>: "<reply>"`, `client.promptAsync(sessionId, reply, effectiveAgent, effectiveModel)`, `client.waitForCompletion(sessionId, POLL_INTERVAL, cancel)`, repeat.
4. After the loop, log `[skilltest] <id> go-ahead turns: <n>` when `n > 0`.

The gate instance is created inside the attempt loop body, so a retried attempt (new session) starts with a fresh budget. Timeouts/cancel in any wait propagate through the same handlers as the first wait. Then the existing export, metrics and verification continue unchanged and read the whole session (all turns).

### 3.5 Metrics visibility
No `RunMetrics` schema change. The extra turns are counted automatically in tool-call count, token totals, per-request token list and Kiro usage. Visibility comes from the two log lines in 3.4 and the transcript, which shows each reply as a user message.

### 3.6 Non-goals for correctness
The extra turns must not make a run pass on their own: outcome check, JSUnit and judge run unchanged afterwards on the real result. The harness never answers a commit gate (rule 0 of 3.2), so a golden follow-up recorded after a commit question is never replayed.

## 4. Implementation plan
1. `SessionTranscript`: add the `followUps` field, the constructor overload, `getFollowUps()`, and the collection in `fromExport` (3.1). Keep existing constructors delegating.
2. Create `bundles/com.servoy.eclipse.opencode.skilltest/src/com/servoy/eclipse/opencode/skilltest/GoAheadGate.java` (3.2).
3. In `SkillTestRunner.runBaseline` add the call and the private `answerGoAheadGates` method (3.4), creating the gate inside the attempt loop; reuse the existing export-with-fallback code where it fits.
4. Run `getCompilationErrors` on the bundle. Spotbugs: no new high-severity findings.
5. Tests (next phase, `tests/com.servoy.eclipse.opencode.skilltest.tests`, same package, JUnit 6, no reflection, no Assumptions): `GoAheadGateTest` and additions to the existing `SessionTranscript` test class, as in section 5.
6. AGENTS.md: no change required.

## 5. Acceptance criteria
- [ ] `SessionTranscript.fromExport` returns, for each user message after the first, a `FollowUp(question, reply)` in order: `reply` is the user text and `question` is the last non-blank assistant text before it. Both the v2 shape (`text`) and the `info.role` + `parts` shape work; blank and non-user messages (`assistant`, `idle`, `synthetic`) are not replies; a single-user export returns an empty list; a `null` export returns an empty list; a follow-up with no assistant text before it has the question `""`.
- [ ] A run that stops with a last assistant text asking for approval (e.g. "I'm stopping before the build ... go-ahead gate ... Reply \"go\"") gets the golden reply whose question matches best, on the same session; the runner logs the answer, waits again and then verifies as before.
- [ ] The reply is the matched golden text (`go`, `approve`, `yes`, `approved`, `go ahead`, ...), not a constant, when a golden entry matches.
- [ ] Matching is by question, not by position: with two golden entries, the entry whose question resembles the current final text is sent, even when it is the second one; a golden entry is never sent twice in one trial.
- [ ] When the baseline has no golden export, the golden has no follow-ups, or no unused entry reaches the minimum similarity, the default `go` is used.
- [ ] Multiple gates: when the run stops again after the first answer, the next gate is matched the same way against the entries not used yet; the default `go` is sent when none matches, until the cap (`max(3, number of golden follow-ups)`) is reached. After the cap no more prompts are sent.
- [ ] A run that finished (final text with no approval cue, or blank/null text) gets no extra prompt, even when its golden has follow-ups.
- [ ] A final text that mentions committing or pushing (whole words `commit`/`commits`/`committed`/`committing`/`push`/`pushed`/`pushing`) is never answered, even when it also asks for approval and the golden has a matching follow-up. Words that only contain them (`commitment`, `pushbutton`) do not count.
- [ ] A final text that reports a passed review (`reviewer passed`, `review passed`, `passed the review`, `passed review`) marks the run finished: it gets no reply and no later text in the same attempt is answered.
- [ ] Regression (local run of `batching-getordertotalsbycompany-queries`, Dec 2026): the Orchestrator's finished report ("The Reviewer passed it. I did not commit anything. ... Do you want me to commit the change ...?") gets no reply, while the spec gate of the same scenario ("Reply with a go-ahead and your test choice ...") does. Before the fix the harness answered the commit question with `go` and the Orchestrator committed to the baselines repository.
- [ ] An approval cue outside the last 1500 characters of the final text gets no extra prompt.
- [ ] A retried attempt starts with a fresh budget (new gate instance per attempt).
- [ ] No go-ahead is sent when the trial is cancelled; a timeout, stall or cancel in any extra wait ends the trial as today.
- [ ] With a non-Orchestrator explicit agent no check and no prompt happens.
- [ ] A failing export read while checking the gate does not fail the trial: it logs and continues as today.
- [ ] The extra turns are included in tool-call count, tokens and request-token list, and the log shows how many turns were answered.
- [ ] Unit tests: `GoAheadGateTest` covers the commit/completion rule (the batching report shape, spec gate then commit question, commit/push variants, word boundaries, passed review, no reply after completion, commit cue outside the tail), the reply taken from the best-matching golden entry, the out-of-order case (second entry matches first), an entry used at most once, the default when the golden is null/empty or nothing reaches the similarity minimum, the second and third gate, the cap, no reply for a finished run, null/blank text, cue outside the tail, and `similarity` (identical, disjoint, empty, case and punctuation insensitive); `SessionTranscript` tests cover `getFollowUps`. No tests of structure or counts of constants.
- [ ] Verification code (outcome checker, JSUnit, judge), the baselines and skill4servoy are unchanged.
- [ ] No compilation errors; existing skilltest unit tests stay green.

## 6. Out of scope
- Changing the gate policy (rule 3c) or any skill text.
- Editing baseline prompts, adding an auto-approve field to `baseline.json`, or re-recording goldens.
- Detecting the gate through `handoff/<TASK>/spec.md` on disk.
- Answering questions that are not approval gates (the text cue list is the only filter).
- Answering a commit or push gate, or any question after the run reported a passed review.
- Changing `RunMetrics`, the Jenkins trend logic or the real/integration scenarios.

## 7. Open questions
| Question | Owner | Status |
|----------|-------|--------|
| Are the text cues the wording the Orchestrator uses in every gate variant (including later gates after the spec)? Start with the wording seen in build #111 and extend the constants when a new build shows a miss. | Skilltest owner | open |
| Is a cap of 3 replies (or the golden's follow-up count, if larger) right? Raise it only if a golden legitimately has more gates. | Skilltest owner | open |
| Is `MIN_SIMILARITY = 0.3` (Jaccard over words) a good threshold? It is a starting value. Check it against the real goldens when implementing (each golden's own question must match itself, and the question of one baseline must not reach it against another baseline's gate text) and adjust. | Developer / skilltest owner | open |
| Should `batching-getordertotalsbycompany-queries` get its transcript saved on failure to confirm it is the same gate? Its golden has the `go` follow-up, so it is covered if so. | Skilltest owner | open |
