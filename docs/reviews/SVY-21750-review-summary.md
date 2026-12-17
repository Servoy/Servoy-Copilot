# SVY-21750 review summary

**Risk: MODERATE.** The key moved from a JVM system property into Eclipse secure storage, behind one accessor, and the change is sound. Two servoy-eclipse readers still read only the system property, so an interactive user with only the secure-store key loses the AI spend refresh and the AI usage menu item.

**Scope:** Servoy-Copilot master, commit `c1175b66` (9 files, +1003/-91). Production: `ProviderConfigWriter.getApiKey()` (secure node first, then `-D GENAI_API_KEY`), `OpencodeFolderCreatorJob`, `OpenCodeView`, `BearerTokenAuthenticationFilter` (the SVY-21688 entitlement gate, now reading the accessor), and an `Import-Package` for `org.eclipse.equinox.security.storage`. Cross-check in servoy-eclipse master: `fa0e23d38f` writes `SVY_AI_KEY` at login.

**Release-target check: INDETERMINATE.** 2026.12: `c1175b66` is in tag `2026.12_RC1`, which is not a release. 2026.3.3 LTS: tag `2026.3.3` contains the commit, but Jira still says the version is unreleased. The servoy-eclipse writer and reader side has no release-target check.

## Findings
1. **Medium: two servoy-eclipse readers miss the secure-store key.** `GenaiUsageCache.refreshIfStale()` (line 91) and `ServoyLoginStatus` (line 146, the AI usage menu item) still read `System.getProperty("GENAI_API_KEY")`. On `master` the login flow no longer sets that property for interactive users, so the spend refresh stops and the menu item is hidden. These two readers are missing from the triage's reader list, which looks accidental.
2. **Medium: the `-D GENAI_API_KEY` fallback passes the entitlement gate.** Any process started with that property passes the SVY-21688 gate. Setting a JVM property needs control of the launch, so this is not remote. It was already true before the commit and is not widened. It is a product decision whether headless and CI keep it for the gate.
3. **Low: a failed secure-store write shows Not Enabled.** The `-D` fallback is absent in interactive use, so the view reports Not Enabled. SVY-21766 is linked; whether it covers this is unconfirmed.
4. **Unverified: the skilltest path.** `CloudLogin` sets the property and the Jenkins skilltest passes `-DGENAI_API_KEY`, so the gate should still pass through the fallback. Read by grep only; the skilltest bundle is not imported into the workspace.

Security: low. No new network surface or deserialiser. The gate fails closed: null, blank and secure-store exceptions all return not entitled. Key not logged. Not verified: that `opencode.json` contains only the `{env:GENAI_API_KEY}` reference.

## Manual test plan
1. Start Servoy Developer without `-DGENAI_API_KEY`, log in to Servoy Cloud with a key in the `svy_ai_key` field.
2. Help, About, Installation Details and Configuration: `GENAI_API_KEY` is not a system property.
3. The Servoy AI view shows configured, not Not Enabled.
4. The opencode child receives `GENAI_API_KEY`: check the child environment, or send one prompt that needs it.
5. Logout: the key is cleared from the node and the view returns to not configured.
6. Regression: with the key only in secure storage, the AI usage menu item and spend refresh. Expected: they work. Known gap: they hide or stop. Record the result.
7. `-DGENAI_API_KEY=<key>` with no secure-store key: the view shows configured and the child receives the key.
8. Headless CI run with `-DGENAI_API_KEY` and no keyring: the entitlement gate passes on `/mcp`.
9. Locked keyring or no secure store, no `-D` value: the view shows Not Enabled and the gate denies.
10. Skilltest headless run (`Jenkinsfile.skilltest`): the gate still passes via `-D`.

## Open questions
1. Is the servoy-eclipse writer change `fa0e23d38f` merged or in review on `lts_2026` and `release`, not only `master`?
2. Should `GenaiUsageCache` and `ServoyLoginStatus` read the accessor or the secure store as part of this case, or in a follow-up?
3. Should the entitlement gate keep the `-D` fallback for headless runs, or accept only the secure-store value?
4. Does SVY-21766 close the failed-write case?
5. Did the SVY-21688 `clearProperty` change (`3aa9eca6`) land, and does this change revert it? The spec still says SVY-21688 is Open; Jira shows it Resolved.

## Not verified in this review
- The servoy-eclipse writer and reader changes on branches other than `master`.
- The skilltest `CloudLogin` gate path and a headless build.
- Whether `opencode.json` contains only the env reference.
- No unit or integration tests were run; no static analysis.

## Reviewed commits
- Servoy-Copilot `c1175b66` (master); servoy-eclipse `fa0e23d38f` (cross-check only)