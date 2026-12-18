# Review Summary: SVY-21707 Reasoning shouldn't show by default in servoy AI

**Risk: MODERATE.** The collapsed "Reasoning" row added by `1b8541fc` no longer exists on master, because SVY-21845 (`17426d58`) removed it and now hides reasoning entirely. The code of `1b8541fc` itself is low risk (display only, no security relevance). The case is verified against what master does today.

**Scope reviewed:** Servoy-Copilot, commit `1b8541fc` (webui `message-item` plus 2 docs files). Later superseded by `17426d58`.

**Release target:** Fix Version `2026.12`, check MATCH. This repo has no per-release branches. Master serves lts 2026, 2026.12 and 2027.3, and the commit is on origin/master and in tag `2026.12_RC1`.

## Manual test plan

Use a build that includes `17426d58`.

**Verifying the fix**
1. Open the Servoy AI view and send a prompt to a reasoning-capable model.
2. While it streams: no reasoning text is visible, "Thinking..." shows and then clears.
3. After the turn ends and after reloading the session from the sidebar: no reasoning text and no "Reasoning" row.

**Regression checks**
1. Sessions with subagent children and the agent view: no reasoning text there either.
2. Tool rows still expand and collapse.
3. Session export as JSON still contains the reasoning parts.

**Automated:** `pnpm test` in `bundles/com.servoy.eclipse.opencode/webui/` (`message-item.component.spec.ts:265` asserts `.reasoning-row` never renders).

## Possible improvements / follow-ups
- Reasoning can no longer be reached on demand in the UI. The ticket title ("shouldn't show by default") implies it could be. Confirm hidden entirely is the intended product behavior.
- `docs/SVY-21707-triage.md` and `docs/SVY-21707-collapse-reasoning-by-default.spec.md` describe the removed row. Mark them superseded or delete them.
- The `expanded` key set shared between reasoning and tool rows could collide for parts without ids. This is now moot because the code was removed.
