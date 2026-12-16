# Triage Report — SVY-21973

**Subject:** gitCommit hangs in servoy AI

**Verdict:** PROCEED

## Reported problem
An agent rule in `orchestrator.md` sets the git commit permission to `ask`. When the user tells the AI to commit, the chat freezes. No approval prompt appears and nothing else happens. Changing the rule to `allow` works around it. A comment from Rene van Veen notes that other `ask` rules would likely hit the same problem and asks whether there is a UI for this.

The ticket proposes no code solution, only the workaround.

## Root-cause assessment
The root cause is in the Angular webui. It is not the MCP git tool and not the BFF.

- opencode v2 handles an `ask` permission by creating a pending permission request. It emits the bus event `permission.asked` and then blocks the tool call until a client replies. The v2 OpenAPI spec (`https://opencode.ai/v2/openapi.json`) defines this contract:
  - Events: `permission.asked`, `permission.replied`.
  - `GET /api/session/{sessionID}/permission` lists the pending requests.
  - `POST /api/session/{sessionID}/permission/{requestID}/reply` takes the body `{ decision: Permission.Reply, message?: string|null }` and returns 204.
- The chat UI has no permission handling at all.
  - `bundles/com.servoy.eclipse.opencode/webui/src/app/services/chat-store.service.ts:1074-1211` is the event switch. It handles `session.*`, `form.created`/`form.replied`/`form.cancelled` and the V1 `message.*` fallbacks. Its `default` branch silently drops everything else, so `permission.asked` is dropped.
  - A grep of `webui/src` for `permission|approval|ask` finds only an unrelated welcome-screen string.
  - There is no reply call in `opencode-api.service.ts` and no component to render an approval card.
- The result is what the reporter sees. The tool part reaches `session.tool.called` and never gets `session.tool.success`. The session stays busy and waits for a reply the UI can never send.
- The same applies to every tool whose permission is `ask`, not only git commit. This matches Rene's comment.
- The MCP side is not involved. `gitCommit` is at `bundles/com.servoy.eclipse.developer.mcp/src/com/servoy/eclipse/developer/mcp/servers/ServoyGitServer.java:151-152` and is a plain `@Tool`. opencode gates the call before it reaches the MCP server.
- The BFF needs no change. `OpencodeChatServlet` is a generic pass-through for `rest_api/**`. This is the same finding as in `docs/SVY-21488-triage.md`. I did not re-verify it line by line here. The `permission` endpoints do not fall under the `fs/**` block.
- This is the same class of gap as SVY-21488, which added the Form flow (`form.created`) but explicitly left permission prompts out of scope (`docs/SVY-21488-form-exchange-webui.spec.md:152`). `docs/SVY-21461-custom-chat-ui.spec.md:368` lists "permission auto-accept UI" as a non-goal. `docs/SVY-21846-triage.md:47` also notes that the store ignores permission events.

Not verified: the exact `Permission.Reply` enum values, the `permission.asked` payload shape and the `permission.request.list` response shape. Read these from the `Permission.*` schemas in the pinned CLI's spec (or a live SSE capture with `?debug_view=true`) before speccing. The pinned CLI version in `opencode/package.json` may differ from the public `/v2/openapi.json`. Check that the endpoints exist in the pinned version.

## Ticket premise check
The reporter's diagnosis holds. `ask` hangs because the UI cannot answer it, and `allow` avoids the prompt. The workaround is valid but weakens the guard on commits, so it is not a fix. The ticket proposes no code approach. Rene's comment ("do we not have a UI for this") is correct: there is none.

## Approaches considered
1. Permission approval UI in the webui. This handles `permission.asked`/`permission.replied` in `ChatStore`, restores pending requests on reload via `GET .../permission`, and adds a reply call in `opencode-api.service.ts`. A card in the transcript shows the action and resources with Allow once / Always / Reject buttons.
   - Pros: it fixes the whole class of `ask` rules and matches how the other opencode clients behave. It follows the form-exchange pattern from SVY-21488, so it is mostly front-end work.
   - Cons: it needs the exact schemas, tests, and handling for subagent sessions (requests belong to a child session, so the card must surface in the parent view) and for interrupts or cancellation.
2. Ship the agent rules as `allow` for git commit. This is the existing workaround.
   - Pros: no code change.
   - Cons: it removes the user's approval gate for commits, and other `ask` rules still hang.
3. Auto-reply from the BFF or webui. Not recommended: it silently defeats the permission model and the BFF would need to track events.
4. No code change needed. Not acceptable: any `ask` rule freezes the chat with no feedback.

## Recommendation
PROCEED with approach 1, scoped to the webui.

- Add the `permission.asked`/`permission.replied` cases to the event switch.
- Add pending-permission state to the store.
- Add `replyPermission(sessionID, requestID, decision, message?)` and `listPermissions(sessionID)` to the API service.
- Add an approval card component. It shows the action, the resources and the agent, with buttons for the decisions defined by `Permission.Reply`.
- Recover pending requests on load, and surface child-session requests in the parent view.
- Tell the user that Servoy rules set to `ask` will now prompt.

Interim: set the rule to `allow` only if the user accepts the risk. A Java-side change is not needed. Confirm the BFF passes `POST .../permission/{id}/reply` through with a quick manual test.

## Git history findings
- The webui `ChatStore` and event stream have never handled permission events. The history of `event-stream.service.ts` shows only SVY-21461, SVY-24461 and SVY-21849 changes, none of which touch permissions.
- SVY-21488 (the Form flow) is the closest precedent and explicitly excluded `permission.*`.
- No dependency bump is involved. This is a missing feature from the move to the custom chat UI (SVY-21461, commit `dfb00398`), where permissions were a stated non-goal.
