# Spec: SVY-21973 — gitCommit hangs in Servoy AI (permission approval UI for `ask` rules)

## 1. Goal
When an agent rule sets a tool permission (for example git commit in `orchestrator.md`) to `ask`, opencode blocks the tool call until a client replies to a pending permission request. The Servoy AI chat UI (`webui`) ignores the `permission.asked` event and has no way to reply, so the chat freezes with a tool row that never completes. This spec adds a permission approval flow to the webui. It shows an approval card (action, resources, message, reply buttons), replies through the existing BFF proxy, recovers pending requests after a reload, and surfaces requests raised by subagent (child) sessions in the parent view. This fixes the whole class of `ask` rules, not only git commit. It is webui-only: there is no Java or BFF change.

## 2. Background

### 2.1 Root cause (from `docs/SVY-21973-triage.md`)
- `ChatStore.onEvent` (`webui/src/app/services/chat-store.service.ts`, event switch ending around line 1211) has no `permission.*` case. The `default` branch drops `permission.asked`.
- `opencode-api.service.ts` has no permission methods and there is no approval component. The only existing blocking-prompt UI is the SVY-21488 Form flow, which explicitly left `permission.*` out of scope (`docs/SVY-21488-form-exchange-webui.spec.md` §6). `docs/SVY-21461-custom-chat-ui.spec.md` listed a permission UI as a non-goal.
- The MCP `gitCommit` tool and the BFF are not involved. `OpencodeChatServlet` is a generic pass-through for `rest_api/**`. Only `rest_api/**/fs/**` is blocked, and the permission endpoints are not under it.

### 2.2 The opencode permission contract (verified)
Source: the v2 OpenAPI at `https://opencode.ai/v2/openapi.json`, cross-checked against the local opencode checkout `D:\git\opencode` (`packages/protocol/openapi.json`, `v2.0.0-1089-g2f3ba04a8b`).

Caveat: the pinned CLI is `@opencode/cli` **2.5.1** (`bundles/com.servoy.eclipse.opencode/opencode/package.json`). Its own package was not inspected. Both sources above define the same contract, but the dev must confirm it against the running pinned server. Do this with a live capture using `?debug_view=true` and a `curl`/`GET .../permission` probe. Also confirm that the reply endpoint returns 204 for a real request. If the pinned version differs, this spec's types must be adjusted before coding.

**Events** (bus frames `{ id, created, type, data }`; the store already reads `evt.data` as `props`):

| Event | `data` |
|---|---|
| `permission.asked` | `Permission.Request`: `{ id, sessionID, action: string, resources: string[], save?: string[], metadata?: object, source?: { type: 'tool', messageID, id }, message?: string }`. Required: `id`, `sessionID`, `action`, `resources`. |
| `permission.replied` | `{ sessionID, requestID, reply }`. Note the id field is `requestID`, not `id`. |

There is **no** `permission.cancelled` event. There is no `agent` field on the request. The agent is not shown on the card unless it can be derived from `source.messageID` (the message info's `agent`).

**`Permission.Reply`** = `'once' | 'always' | 'reject'`. `Permission.Effect` = `'allow' | 'deny' | 'ask'` (rules only, not used by the UI).

**Endpoints** (the BFF maps `rest_api/x` to `/api/x` and injects the directory):
- `GET /api/session/{sessionID}/permission` returns `{ data: Permission.Request[] }`. It lists the pending requests owned by that session.
- `GET /api/session/{sessionID}/permission/{requestID}` returns `{ data: Permission.Request }`.
- `POST /api/session/{sessionID}/permission/{requestID}/reply` takes the body `{ decision: Permission.Reply, message?: string | null }` and returns **204**. Errors: 400 `InvalidRequestError`, 404 `SessionNotFoundError | PermissionNotFoundError | LocationNotFoundError`. There is **no 409**. A request that was already settled returns 404 `PermissionNotFoundError`.
- `GET /api/permission/request` returns `{ location, data: Permission.Request[] }`, the pending requests of the whole location (all sessions). It is the permission counterpart of `GET /api/form`.
- Not used by this feature: `POST .../permission` (create), `/api/permission/saved*` (saved rules), `session.permissions` event (ruleset change).

Semantics of the decisions: `once` allows this call. `always` allows it and persists the patterns listed in `save` (the server decides what is saved). `reject` denies it. `message` is an optional reason passed back to the agent on reject.

### 2.3 Precedent: the Form flow (SVY-21488, already implemented)
The store already has the same shape of problem solved for forms, and this feature must mirror it:
- `pendingFormSig` / `pendingForm` (active session only), `pendingForms` map (formId to sessionID) with `pendingFormSessions` for the sidebar, and the seed trackers (`pendingFormSeeds`, `seedPendingForms`, `addPendingForm`, `removePendingForm`, `dropPendingFormsOf`). The trackers exist so a seed response does not overwrite events that arrived while the request was in flight.
- API: `listPendingForms(sessionID)`, `listAllPendingForms()` (never fails, maps errors to `[]`), `replyToForm`, `cancelForm`.
- UI: `FormCardComponent` (`svy-form-card`) is projected as content into `svy-message-list` and `svy-agent-view` (`[trailingKey]` bound to the pending form's id so the list scrolls to it), and the composer is `[disabled]` with `[disabledHint]` while a form is pending (`app.component.html` ~lines 97-157).
- `openSession` recovers a pending form with `listPendingForms(id)`. A 409 on reply is treated as success.

### 2.4 Subagent sessions
A subagent runs in its own child session (`parentID` set) and its requests carry the **child's** `sessionID`. The store already distinguishes child sessions (`allSessions`, `activeIsSubagent`, `activeParent`, `childSignals`). When the user is viewing the parent session, a request from a child must still appear, otherwise the parent chat appears frozen (same freeze as the bug). When the user views the child session, the same request is shown there too (the existing `svy-agent-view` slot).

## 3. Design

### 3.1 Models (`models/opencode.models.ts`)
Add, tolerant of unknown fields like the existing models:
```ts
export type PermissionDecision = 'once' | 'always' | 'reject';

export interface PermissionSource {
  type: string; // 'tool'
  messageID?: string;
  id?: string;
  [key: string]: unknown;
}

export interface PermissionRequest {
  id: string;
  sessionID: string;
  action: string;
  resources: string[];
  save?: string[];
  metadata?: Record<string, unknown>;
  source?: PermissionSource;
  message?: string;
  [key: string]: unknown;
}

export interface PermissionRepliedEvent {
  sessionID: string;
  requestID: string;
  reply: PermissionDecision;
}
```

### 3.2 API service (`services/opencode-api.service.ts`)
Add three methods on the existing `base = 'rest_api'`, with `encodeURIComponent` on path segments:
- `listPendingPermissions(sessionID): Observable<PermissionRequest[]>` -> `GET rest_api/session/{id}/permission`, unwrap `{ data }`, `?? []`.
- `listAllPendingPermissions(): Observable<PermissionRequest[]>` -> `GET rest_api/permission/request`. Same as `listAllPendingForms`: accept `{ data }` or a bare array and map any error to `[]` (never fails).
- `replyPermission(sessionID, requestID, decision, message?): Observable<void>` -> `POST rest_api/session/{id}/permission/{requestID}/reply`, body `{ decision }` plus `message` only when non-empty. Resolves to `void` (204).

### 3.3 Store (`services/chat-store.service.ts`)

State:
- `private readonly pendingPermissionsSig = signal<ReadonlyMap<string, PermissionRequest>>(new Map())`, keyed by request id, holding the requests of **all** sessions (the location-wide list is cheap and also feeds the sidebar). Updates are immutable (new Map) and skip no-op writes, like `addPendingForm`.
- `readonly pendingPermissions = computed<PermissionRequest[]>` — the requests to show in the active view: those whose `sessionID` is the active session **or any descendant of it** (walk `allSessions()` by `parentID`, so a grandchild subagent also surfaces). Order by arrival (Map insertion order). An `equal` comparator on id lists avoids needless churn. Descendant resolution must tolerate a child session that is not yet in `allSessions()` (refresh happens on `session.created`; until then the request is shown only if its session is the active one, and re-evaluates when the session list updates because the computed reads `allSessions()`).
- `readonly pendingPermission = computed(() => this.pendingPermissions()[0] ?? null)`; one card at a time, the next appears after the first is answered. (The queue is small; no list UI is needed.)
- `readonly pendingPermissionSessions = computed<ReadonlySet<string>>` — distinct `sessionID`s with a pending request, merged with `pendingFormSessions` for the sidebar "waiting for you" marker. The sidebar must also mark the **root ancestor** of a child session's request so a collapsed parent shows it. Keep the form logic untouched and add the union at the binding site (`app.component.html` line 8, `[pendingFormSessions]`), or extend `pendingFormSessions` to include permission sessions; the coding agent picks the smaller change, but the sidebar contract (a `ReadonlySet<string>` of session ids) must not change.
- Seed trackers for permissions, same pattern as `pendingFormSeeds` (events during an in-flight seed win over the snapshot).

Events (in the `onEvent` switch, next to the form cases):
- `permission.asked` -> `onPermissionAsked(props)`: validate `id` and `sessionID` (ignore malformed payloads), add to the map. Idempotent on a repeated id.
- `permission.replied` -> `onPermissionReplied(props)`: remove `props['requestID']` (not `props['id']`). Idempotent. This also handles a reply made by another client.
- Cleanup without a dedicated cancel event (see 3.6): remove a session's pending requests when its turn ends, using the existing handlers for `session.idle`/`session.status` idle, `session.interrupted`/abort and `session.error`, and `location.shutdown`. Reuse the hook point `dropPendingFormsOf(sessionID)` is called from, add `dropPendingPermissionsOf(sessionID)` next to it. On `session.deleted` drop the session's requests.

Seeding/recovery:
- Startup and sidebar seed: in `seedSidebarState`/`seedPendingForms` add `seedPendingPermissions()` using `listAllPendingPermissions()`. If it returns empty while busy top-level sessions exist, fall back to per-session `listPendingPermissions` for busy sessions **and their children**, as `seedPendingForms` does for forms.
- `openSession(id)`: after the form recovery, call `listPendingPermissions(id)` and merge into the map (only if `activeSessionId() === id`; failure is non-fatal, logged with `dbg('error', ...)`). Also query the active session's known children so a reload while a subagent waits recovers the request (the location-wide list in the startup seed normally covers this; the per-child query is the fallback).
- `newSession()` and `afterRemoval()` need no clearing (the map is location-wide), but a removed session's requests are dropped.

Actions:
- `replyPermission(decision: PermissionDecision, message?: string)`: take `pendingPermission()`, guard null, `this.error.set(null)`, call `api.replyPermission(req.sessionID, req.id, decision, message)`. On success, remove the request (the `permission.replied` event may also arrive; both are idempotent). On **404** treat as already settled: remove silently, no error banner. Other errors: `this.error.set(this.describe('replyPermission', err))` and keep the card so the user can retry. Guard against double submit while a reply is in flight (a per-request `replyingPermissions` signal set; the card disables its buttons).
- The reply always uses the **request's own** `sessionID` (the child's when the request came from a subagent), never the active session id.

After a `once`/`always` reply the blocked tool resumes through the normal `session.tool.*` events. After `reject` the tool fails (`session.tool.failed`) and the agent continues; no special handling is needed.

### 3.4 Approval card (`components/permission-card.component.ts` + `.html` + `.scss`)
Selector `svy-permission-card`; standalone, `OnPush`, signals, modeled on `FormCardComponent` and its SCSS tokens.
- Inputs: `request: PermissionRequest`, `busy: boolean`, `sourceLabel?: string | null` (e.g. the subagent title when the request is from a child session). Outputs: `decide: { decision: PermissionDecision; message?: string }`.
- Content: a heading ("Permission required"); the **action** as a friendly name when known (mirror `part-utils` friendly tool names, otherwise show the raw action string, e.g. `servoy-git_gitCommit` or `bash`); the optional `message`; the **resources** as a list (monospace, wrapped, long lists truncated with "show all"); a line "Requested by <subagent title>" when the request's session is not the active one; and the tool part's collapsed arguments are **not** duplicated (the transcript row already shows them).
- Buttons: **Allow once** (`once`, primary), **Always allow** (`always`), **Reject** (`reject`). When `save` is non-empty, give "Always allow" a hint/tooltip listing the patterns that will be saved so the user knows the scope. Reject has an optional reason field (collapsed "Add a reason" toggle), sent as `message`; empty means omitted.
- Accessibility: `role="alertdialog"`-style region with `aria-labelledby`/`aria-describedby`, focus moved to the primary button on render (same `afterNextRender` approach as the form card), buttons reachable and operable by keyboard, `Escape` does **not** auto-reject (destructive default must be explicit), disabled state with `aria-busy` while a reply is in flight.
- Never render values with `[innerHTML]`; action and resources are untrusted text, shown with interpolation.

### 3.5 Shell wiring (`app.component.html` / `.ts`)
- Project `svy-permission-card` into both `svy-message-list` and `svy-agent-view` slots next to the form card (`@if (store.pendingPermission(); as req)`), with `(decide)="onPermissionDecide($event)"`.
- `[trailingKey]` on both lists must change when a permission or a form appears so the list scrolls to the card: bind it to a combined key (`store.pendingForm()?.id ?? store.pendingPermission()?.id ?? null`).
- A form and a permission can be pending at once (different tools in parallel subagents). Show the permission card first (it gates a tool call); the form card stays below it. Both must be answerable.
- Composer: `[disabled]="!!store.pendingForm() || !!store.pendingPermission()"` and a matching `[disabledHint]` ("Answer the question above to continue." for a form, "Approve or reject the request above to continue." for a permission). While the user is in a child session view, `svy-agent-footer` is shown instead of the composer, so nothing else changes there.
- `onPermissionDecide(e)` calls `store.replyPermission(e.decision, e.message)`.

### 3.6 Cancellation, interrupt and reload edge cases
- opencode emits no `permission.cancelled`. The blocked tool is released when the turn is aborted (Stop button -> `interrupt`), when the session errors, or on `/api/location/reload` ("pending permissions and forms are cancelled", `location.shutdown`). The store must therefore drop a session's pending requests when its turn ends or is interrupted (3.3) and clear all of them on `location.shutdown`. Without this a stale card would remain and a reply would 404.
- A 404 on reply means the request is already gone: remove it silently (3.3).
- The Stop button stays usable while a permission is pending (Stop is on the composer; the composer is disabled with a form, so give Stop an exception while a permission is pending, otherwise the user can neither approve nor abort). Decision: Stop remains enabled; interrupting drops the pending permission cards of that session tree.
- Page reload while pending: the startup seed and `openSession` recovery re-show the card (3.3).
- An `ask` request in a session the user is not viewing and that is not a child of the active session: only the sidebar marker is shown, same as forms.

### 3.7 Git history
No prior change touched permissions (`docs/SVY-21973-triage.md` "Git history findings"). The relevant precedent is SVY-21488 (Form flow), whose store and card code is reused as a pattern. The gap dates from SVY-21461 (commit `dfb00398`), where a permission UI was a stated non-goal. No `git blame` target applies, since the change is additive.

### 3.8 BFF
No servlet change. As a confirm-only item, add assertions to `OpencodeChatServletTest` (plain JUnit fragment) that `isApiRequest` is true for `rest_api/session/ses_x/permission`, `.../permission/per_y/reply` and `rest_api/permission/request`, that `toUpstreamPath` maps them to `/api/...`, and that none is caught by the `fs/**` block (`isBlockedApiPath`). This mirrors SVY-21488 §3.7. Also do one manual test that a real `POST .../reply` passes through the proxy and returns 204.

## 4. Implementation plan
1. Confirm the contract against the pinned 2.5.1 server: trigger an `ask` permission (e.g. set an agent permission for a harmless tool to `ask`), capture `permission.asked` with `?debug_view=true`, `GET rest_api/session/{id}/permission` and `GET rest_api/permission/request`, and verify `data` field names, the `once|always|reject` values, and the reply 204. Record deviations in the spec's open questions.
2. `models/opencode.models.ts` — add the permission types (3.1).
3. `services/opencode-api.service.ts` — add `listPendingPermissions`, `listAllPendingPermissions`, `replyPermission` (3.2) and extend `opencode-api.service.spec.ts` (paths, verbs, body `{ decision }` with and without `message`, `{ data }` unwrap, never-fails behavior of the all-list).
4. `services/chat-store.service.ts` — state, computeds, event cases, seeding with trackers, `openSession` recovery, `replyPermission`, cleanup hooks (3.3, 3.6). Extend `chat-store.service.spec.ts`: asked adds, replied (via `requestID`) removes, malformed payload ignored, idempotency, child-session request surfaces for the parent and not for an unrelated session, grandchild, reply uses the request's own session id, 404 removes silently, other error keeps the card and sets the error, double-submit guard, interrupt / idle / `location.shutdown` / session deleted drop requests, `openSession` recovery, seed does not overwrite an event that arrived mid-flight, sidebar set includes permission sessions.
5. `components/permission-card.component.*` (3.4) + `permission-card.component.spec.ts`: renders action/resources/message, each button emits the right decision, reject with a reason emits `message`, no `message` when empty, buttons disabled while busy, "requested by" line, long resource list truncation, no HTML injection (a resource containing `<img onerror>` renders as text), focus on render, NG0600 guard (`expect(() => fixture.detectChanges()).not.toThrow()`).
6. `app.component.html` / `.ts` — wire the card into both slots, combined `trailingKey`, composer disabled and hint, Stop stays enabled, sidebar set (3.5). Update `app.component.spec.ts` (the store mock needs `pendingPermission`, `pendingPermissions`, `replyPermission`).
7. `part-utils.ts` — optional: no change is required; the blocked tool row simply completes after the reply.
8. `OpencodeChatServletTest` — confirm-only assertions (3.8).
9. Run `ng test` (Vitest) in `webui/`, then `pnpm run build` (production) before finishing, per `AGENTS.md`.
10. Manual verification in Servoy Developer: set the git commit rule in the orchestrator agent to `ask`, ask the AI to commit, and check the card appears, **Allow once** commits, **Reject** lets the agent continue, **Always allow** stops later prompts, a reload while pending re-shows the card, and a subagent-raised request appears in the parent view.

## 5. Acceptance criteria
- [ ] With a tool rule set to `ask`, the chat shows an approval card (action, resources, optional message) instead of freezing; the tool row completes after approval.
- [ ] **Allow once**, **Always allow** and **Reject** send `POST rest_api/session/{sessionID}/permission/{requestID}/reply` with `decision` `once` / `always` / `reject`; the optional reject reason is sent as `message` and omitted when empty.
- [ ] The reply is sent to the request's own `sessionID`, including when the request belongs to a subagent session.
- [ ] A request raised by a child (or grandchild) session is shown in the parent session view and in the child's own view; a request from an unrelated session is not shown in the active view but is marked in the sidebar.
- [ ] `permission.replied` (keyed by `requestID`) removes the matching card, including when answered by another client.
- [ ] A 404 on reply removes the card silently; other reply errors show the error and keep the card for retry.
- [ ] Stop/interrupt, a session going idle or erroring, session deletion and `location.shutdown` clear the affected pending requests; no stale card remains.
- [ ] Reloading the app while a permission is pending re-shows the card (startup seed and `openSession` recovery).
- [ ] A permission and a form pending at the same time are both answerable; the composer is disabled with a matching hint while either is pending; Stop stays usable.
- [ ] The card is keyboard-operable and screen-reader labeled, does not auto-reject on Escape, and renders untrusted action/resource text as plain text.
- [ ] New Vitest specs (api, store, permission-card, app shell) pass; the full `ng test` and the production `ng build` pass; no new `NG0600` errors.
- [ ] `OpencodeChatServletTest` asserts the permission endpoints' classification and mapping and is not caught by `isBlockedApiPath`; no servlet code change.
- [ ] No Java/BFF production code changes.

## 6. Out of scope
- Changing agent rules (`orchestrator.md`) or the interim workaround of setting the rule to `allow`.
- Managing saved permission rules (`/api/permission/saved*`), editing the ruleset, or the `session.permissions` event.
- Showing an "agent" field on the card (the request does not carry one).
- A permission auto-accept toggle or a "trust this session" mode.
- A multi-request list/queue UI (one card at a time is enough).
- Any Java, BFF or MCP change, and the opencode version bump.

## 7. Open questions
| Question | Owner | Status |
|----------|-------|--------|
| Do the `permission.*` events, the `once`/`always`/`reject` values and the reply endpoint match in the pinned `@opencode/cli` 2.5.1? (Verified only against the public v2 OpenAPI and the local checkout `v2.0.0-1089`.) | Dev | open (step 1 of the plan) |
| Does a turn interrupt/idle really emit no event for pending permissions, so that the client cleanup in 3.6 is required? Check with a live capture while pressing Stop on a pending request. | Dev | open |
| Does `GET /api/permission/request` (location list) include requests of child sessions, and is it reliable on 2.5.1? If not, rely on the per-session fallback. | Dev | open |
| Should "Always allow" show the `save` patterns inline instead of a tooltip? | Product | open |
| Should the card show the owning agent or subagent name beyond the session title (needs `source.messageID` lookup)? | Product | open |
