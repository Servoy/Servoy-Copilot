# SVY-21688 review summary

**Risk: HIGH.** The Origin guard in `BearerTokenAuthenticationFilter` resolves the Origin host with a DNS lookup and accepts it when it points to loopback. A DNS-rebinding page therefore passes the guard, although the commit and the code comments say this case is blocked.

**Scope:** Servoy-Copilot master, commits `3aa9eca6` (entitlement gate, loopback only, 404 on deny) and `99e8f395` (login token for the `@servoy.com` bypass, Origin guard). Production file: `bundles/com.servoy.eclipse.developer.mcp/src/com/servoy/eclipse/developer/mcp/auth/BearerTokenAuthenticationFilter.java`.

**Release-target check: INDETERMINATE** for 2026.12. Both commits are in tags `2026.12_RC1` and `2026.3.3`, but an RC is not a release and 2026.12 has not shipped. The merge-forward ancestry between the two commits was not confirmed.

## Findings
1. **High: Origin DNS-rebinding bypass.** `isOriginLocalOrAbsent` (lines 215-233) resolves the Origin host with `InetAddress.getByName`. Proposed fix: compare the Origin string against exact loopback origins (`http://127.0.0.1:<port>`, `http://localhost:<port>`, `http://[::1]:<port>`) and check the Host header. This also removes a blocking DNS lookup on every browser request.
2. **Medium: `@servoy.com` bypass proved by a presence check.** `isServoyInternalUser` (lines 253-272) accepts any non-blank `SERVOY_LOGIN_TOKEN`. There is no signature, expiry, audience or server check. The token-free bypass is a documented decision (commit 1c4b7bc); the reviewer asked for the bearer check to stay, and this was not done.
3. **Medium: silent 404 for non-entitled local developers.** Every `/dev_mcp` endpoint returns a bare 404. The opencode side logs nothing, so users see missing tools without a reason.
4. **Low: 401 to 404 change.** Clients that treat 401 as re-auth may behave differently. Not checked: opencode's MCP client, and the skilltest `McpToolClient` / `McpProbeApplication`.
5. **Low: entitlement falls back to the `-D GENAI_API_KEY` system property,** contrary to the comment at line 138.

## Manual test plan
1. Rebinding check: from a page served by a DNS name you control that resolves to 127.0.0.1, call `http://127.0.0.1:<port>/dev_mcp/servoy-dev` with a valid bearer token. Expect 404 after the fix.
2. `curl` with `Origin: http://example.com` and a valid token returns 404.
3. Exact loopback origins (`localhost`, `127.0.0.1`, `[::1]`) still reach the endpoint with a valid token.
4. Off-box request returns 404.
5. `@servoy.com` user with a stored login token reaches the endpoint with no Authorization header. Without a stored token, it returns 404.
6. Entitled external user: a valid bearer token gets 200; a wrong or missing token gets 404.
7. Non-entitled local developer with a valid token gets 404. Check how the opencode MCP client reports the missing tools.
8. Logout then login takes effect on the next request, without restart.
9. Headless skilltest flow still reaches `/dev_mcp` (it sets `GENAI_API_KEY` as a system property).
10. Embedded chat at `/servoy_ai/` still starts for a non-entitled user.

## Open questions
1. Should the Origin check compare exact loopback strings instead of resolving hostnames, and does the embedded browser always send a loopback Origin?
2. Is a presence-only login token acceptable proof for the internal bypass, given the reviewer's requested fix?
3. Is Fix Version 2026.12 still right?
4. Does Cloud return a key for seat-less `@servoy.com` users, and does `ServoyLoginDialog` write the token only after an HTTP 200? (Outside this repo.)

## Not verified in this review
- No tests or builds were run. The 51/51 figure comes from the commit message.
- `ProviderConfigWriter.getApiKey()` and `BearerTokenAuthenticationFilterTest` were not read.
- Whether Tomcat validates the Host header, and whether the 404 differs from Tomcat's own not-found page, were not checked.
- Whether the Windows secure store is readable only by the owning user was not checked.
- Logout does not clear `GENAI_API_KEY` (open triage question, outside this repo).

## Reviewed commits
- Servoy-Copilot `3aa9eca6`, `99e8f395` (master)