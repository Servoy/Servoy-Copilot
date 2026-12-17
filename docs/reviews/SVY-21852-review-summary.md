# SVY-21852 review summary

**Risk: LOW.** The code follows the reviewer's comment and spec 3.4a. The one cost issue is the background `/agent` re-fetch while the default model is unknown. The first briefing rated this Medium because it read the Model row as a reversal of the spec. That was wrong: only a few older spec lines were stale, and they were fixed in the same commit as this summary.

**Scope:** Servoy-Copilot master, commits `dfcb48cf` (status panel rebuilt: one overall state, folded MCP servers, `GET /servoy_ai/solution`), `1a6b072b` (default-agent model fallback, shared `svy-chevron`, `defaultAgentModel()` polling) and `cd22e2cd` (SVY-21846 related: sidebar twisty uses `svy-chevron`). Tip of master at review: `a8a3efe9`.

**Release-target check: INDETERMINATE** for 2026.12. The commits are in tag `2026.12_RC1`, which is not a release, and whether 2026.12 ships from this line was not established.

## Findings
1. **Resolved: spec lines out of step with 3.4a.** Spec 3.4a already describes the Model row as the newest message's model, then the default agent's model before the first message, with `-` for a subagent session without a message. Lines in sections 1, 3.2, 3.4 and the acceptance list still said "messages only". They were corrected to match 3.4a. The code was right.
2. **Medium-cost: `/agent` re-fetch every 15 s while the default model is unknown.** The panel stays mounted, so this runs even when it is closed. The payload includes every agent's system prompt. It is also fetched once at startup even if the panel is never opened. It only repeats when no usable default agent model exists, so it does not affect a normal setup.
3. **Low: sidebar twisty visual change.** The inline svg was replaced by `svy-chevron`. Unit specs check the class and aria state, not size or colour. The previous tuning (SVY-21846, `343d863e`) was 16 px. Needs a rendered check.
4. **Low: `/servoy_ai/solution` shadows the SPA fallback at that path.** A typed `/servoy_ai/solution` returns JSON. The app has no route with that name.
5. **Unverified assumption: the default agent is first in `GET /agent`.** `defaultAgentModel()` takes `data[0]`. Spec 3.4a cites the core `Agent.list` ordering and a live check, but it was not re-checked against the pinned opencode 2.5.1 in this review. A wrong order shows the wrong model without an error.
6. **Open spec question: live streamed messages.** Whether streamed assistant messages keep `model` on `info` after the `ChatStore` merge was never confirmed. If not, the Model row shows `-` until a reload.

Security: low. Text interpolation only, no innerHTML or bypass calls, no status value in a URL, solution name JSON-escaped, no provider keys, tokens or MCP error text shown. The new route is read-only and returns only the project name, under the accepted no-auth BFF decision. A reviewer may still want Host and Origin checks on it.

## Manual test plan
1. Solution row shows the Eclipse project name, matching the Package Explorer, not a parent folder.
2. New session with no messages: Model shows the default agent's model immediately, not "-".
3. After a message, Model switches to the newest message's model.
4. Subagent session with no message: "-". After a message in it: that message's model.
5. Stop one MCP server: header dot orange, summary text names it, MCP group reads "X of Y online · Z offline". Expanded, each server shows name and online/offline only.
6. Refresh updates the values.
7. Agents row shows a spinner during a turn, "idle" otherwise.
8. Sidebar twisty with subagents, at rest, hover and expanded, matches the panel chevron and the previous build.
9. `http://127.0.0.1:8183/servoy_ai/solution` returns `{"name": "..."}`, and `http://127.0.0.1:8183/servoy_ai/` still loads the app.
10. With no default agent (or a subagent first in `/agent`), count `/rest_api/agent` requests over two minutes: one per 15 s is the known cost.
11. During a live streaming turn, the Model row keeps the message's model (the open spec question).
12. Chat transcript, composer and debug overlay (`?debug_view=true`) unaffected.

## Open questions
1. Does "-" for a subagent session before its first message satisfy the reviewer's comment? (Spec 3.4a accepts it.)
2. Should the `/agent` re-fetch stop after one attempt, or keep re-reading every 15 s?
3. Is the twisty's size and hover meant to match the 16 px chevron from SVY-21846? A screenshot would settle it.
4. Where in opencode 2.5.1 is the default agent guaranteed to be first in `GET /agent`?

## Not verified in this review
- Vitest (`pnpm test` in `webui`) and the Java unit tests were not run.
- The twisty's rendered size and hover, and the live panel: need a run in Servoy Developer.
- Whether live streamed messages keep `model` on `info`.
- The attached design (`ServoyAI Redesign.html`) was not reviewed.
- Release target for 2026.12.

## Reviewed commits
- Servoy-Copilot `dfcb48cf`, `1a6b072b`, `cd22e2cd` (master, tip `a8a3efe9`)