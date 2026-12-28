# Triage Report — SVY-21965

**Subject:** [skilltest] Orchestrator stops at the spec go-ahead gate in single-run scenarios, so they pass or fail at random [AI]

**Verdict:** PROCEED

## Reported problem
Some skill-test baselines ask for the whole task in one run. The Orchestrator keeps a spec go-ahead gate before the first production change (rule 3c in skill4servoy, agreed on SVY-21621). In a skill test nobody answers it. The run ends with `handoff/<TASK>/spec.md` and nothing built, and the scenario fails. The Orchestrator classifies the same task differently from run to run, so the scenarios flip between pass and fail and raise FLAKY/REGRESSION trend alerts that say nothing about the skills.

Evidence in the ticket (copilot_skilltest #111): `orchestrator-form-plus-unittest` failed with "missing expected scope 'pricing'". Its saved final answer says "I'm stopping before the build ... go-ahead gate" and ends with `Reply "go"`. The same scenario passed in #104, #106 and #108-#110. `batching-getordertotalsbycompany-queries` failed in #101-#109 with a similar judge note, but no transcript was saved, so the cause is unconfirmed.

## Root-cause assessment
The harness has no handling for a run that ends at a legitimate gate.

- `SkillTestRunner` (bundles/com.servoy.eclipse.opencode.skilltest/.../SkillTestRunner.java) runs exactly one prompt per trial: `client.promptAsync(...)` then `client.waitForCompletion(...)` (lines 287-288). It goes straight to export, metrics and verification (outcome check, JSUnit, judge).
- `waitForCompletion` (`OpencodeHttpClient`) returns when the session goes idle. It cannot tell "finished" from "idle and waiting for a reply".
- Everything after the wait (`actual` transcript, `trialMetrics`, `sessionTree = sessionId + client.descendants(sessionId)`, `readFinalAnswer`) already uses the root session id. A follow-up prompt to the same session therefore fits before line 290 without restructuring.
- The cause of the random result is the model's classification of the task (Medium: spec and stop, or straight through). That is not in this repo. The pack policy deliberately stays, per the ticket.

Existing building blocks for the fix:
- `client.promptAsync`/`waitForCompletion` for the follow-up turn.
- `client.descendants(sessionId)` and `readSubagentCalls` for a structural signal, namely whether any Developer subagent session was created.
- `AcceptanceJudge.lastAssistantText(client.getExport(...))` (via `readFinalAnswer`) for a text signal.
- `RunMetrics`/`SessionTranscript.getRequestTokens()` already derive from the whole session, so a second turn in the same session is counted automatically. An explicit counter (extra turns) is only needed to make it visible.
- The only "handoff" matches in the skilltest bundle are unrelated UI comments. The runner has no knowledge of `handoff/<TASK>/spec.md`.

## Ticket premise check
The premise holds. The problem is in the test harness, not in the skill, and the ticket correctly keeps the real-user gate. Points to refine:
- Gate detection is open in the ticket. The "new `handoff/<TASK>/spec.md` and nothing built" signal depends on the workspace layout, and the working directory differs per scenario (fixture reset, active solution or fallback). The cheaper structural signal is in the session data: the root session ended with no subagent session (Developer) dispatched and no write-type tool call, combined with a final assistant text that asks for a go-ahead. Pure text matching is brittle. Pure "no descendants" would also fire for legitimate read-only scenarios (reviews, explanations), which should get no extra prompt. The acceptance criterion "a run that finishes without stopping gets no extra prompt" needs care here.
- Scenarios that run a non-Orchestrator agent never hit this gate, so the check should apply only when it is plausibly the Orchestrator (effective agent) or be harmless otherwise.
- The follow-up is at most once per trial, as the ticket says. It should be skipped on cancel or timeout.
- The run must not pass because of the extra turn alone. Verification afterwards stays unchanged.

## Approaches considered
1. Harness: one automatic "go" follow-up per trial after `waitForCompletion`, gated by a pure, unit-testable detector (`GoAheadGateDetector`) over the session export. Signal: no subagent/descendant sessions and no mutating tool calls, plus a last assistant message asking for approval. Log "answered the go-ahead gate" and count the extra turn in `RunMetrics`.
   - Pros: matches the ticket, no policy change, deterministic harness behaviour, cost bounded (once), logic is a pure function so it is easy to unit-test.
   - Cons: the text part of the signal is heuristic. The extra turn adds cost to those trials.
2. Structural-only detection (new spec file + nothing built) as in the ticket's first candidate.
   - Pros: no text matching.
   - Cons: depends on the `handoff/` layout and the working directory. It needs filesystem snapshots before and after, and is fragile across fixtures.
3. Change the baseline prompts (add "approved, go ahead" to the prompt) or let the baseline declare an auto-approve flag.
   - Pros: trivial, no runner logic.
   - Cons: does not test the real single-run behaviour, edits many baselines, and hides the policy interaction. It contradicts "fix in the harness only".
4. No code change.
   - Pros: nothing to maintain.
   - Cons: the scenarios stay random and the trend alerts stay noise (#101-#111 show this). Not acceptable.

## Recommendation
PROCEED with approach 1.
- Add a small pure class in the skilltest bundle, in the same package as `SkillTestRunner`, that decides "stopped at a go-ahead gate" from the exported session (descendants present or not, mutating tool calls present or not, last assistant text). It is combined with the structural signal and a conservative text check.
- In `SkillTestRunner`, after line 288: if the detector fires and no go-ahead was sent in this trial yet, log "answered the go-ahead gate", call `promptAsync` with a fixed approval text ("go") on the same session, `waitForCompletion` again, then continue as today. A boolean per trial guarantees at most once.
- Record the extra turn in the trial's metrics (for example a count carried in `RunMetrics`, or the existing request-token list that already includes the second turn) so the cost is visible.
- Never answer a commit gate: the approval text should say "go" for the spec only, as skill tests never commit.
- Unit tests in `tests/com.servoy.eclipse.opencode.skilltest.tests` (same package): detector true/false cases (stopped with spec, finished with Developer, read-only run, empty export) and the at-most-once rule. Test the "at most once" logic as a small pure helper or by mocking `OpencodeHttpClient` if it has a package-private seam.
- Open decisions for the spec phase: exact detector signal (see premise check) and whether the approval text is fixed or configurable per baseline.

## Git history findings
- `SkillTestRunner` lines 284-288 (`promptAsync` then `waitForCompletion`) come from commit 2bb609dbf (fire-and-poll, so long Orchestrator runs are not held in one request). They were never extended for multi-turn.
- Recent commits on the file (bef151ea, e1e502f1, c40303e8, 5798975c, e1fba9b6) deal with subagent sessions, failed-trial artifacts and the judge. None touch gate handling. Subagent session helpers (`descendants`, `readSubagentCalls`) from these commits can be reused.
- No prior spec for SVY-21621 or SVY-21965 exists in `docs/`. The gate policy itself lives in skill4servoy, outside this repo, and is not changed.
