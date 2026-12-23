# SVY-21679 peer-review summary

**Risk: ELEVATED.** The fix itself (a committed `pnpm-workspace.yaml` that allows the build script of exactly `@opencode/cli@<pin>`, plus `.npmrc` `ignore-scripts=false`) is sound on Windows. The risk is in the new placeholder check: on macOS/Linux in pnpm mode it probably treats the small pnpm `.bin/opencode` shim as the placeholder, so Servoy AI would not start in the first session after each clean reinstall (`OpencodeFolderCreatorJob.java:193-202`, `:384`). Not reproduced on a Mac.

Reviewed scope: Servoy-Copilot `master`, `fbff7cdd` (fix) and `5fc65fa5` (pin 2.2.0 + `allowBuilds` sync); current master state (pin 2.5.1) also checked.

Release-target check: **INDETERMINATE**. Fix Version 2026.12 (unreleased). The fix is on `origin/master` and in tags `2026.12_RC1` and `2026.3.3` (first shipped in 2026.3.3), but the bundle source version is `2026.3.2.qualifier`, so no branch maps to 2026.12 by source version.

## Manual test plan

Verifying the fix:
1. On Windows, set `servoy.jsRuntime=pnpm`, delete `{eclipse-state}/com.servoy.eclipse.opencode/opencode/` (including `package_copy.json` and `.fullygenerated`), then start Servoy Developer with Servoy AI configured.
2. Check that `pnpm-workspace.yaml` and `.npmrc` exist in the opencode state dir, that `node_modules/@opencode/cli/bin/opencode.exe` is MB-sized, and that `opencode.exe --version` prints the pinned version.
3. Open the Servoy AI view: the chat loads without CreateProcess error=216, and the console shows "opencode installed successfully." with no placeholder warning.

Regression checks:
1. Repeat on macOS (and Linux if available) in pnpm mode: Servoy AI must start in the first session after the reinstall, with no "did not produce a real native binary" warning.
2. Repeat on macOS in npm mode: unchanged.
3. Repeat on Windows in npm mode: install as before, both config files present.
4. Windows negative path: after a good install, overwrite `bin/opencode.exe` with a small text file starting with `echo "Error:`, delete `.fullygenerated`, restart: the warning appears. Restart again unchanged and note the result (error=216 expected to return without a warning).
5. Upgrade path: start with a build pinned to an older opencode, then install the current build: clean reinstall, both files copied in.

## Possible improvements / follow-ups

- Exclude the `.bin` shim from the size check, or resolve the real `bin/opencode.exe` on every OS (the package's `bin` entry is `bin/opencode.exe` on all platforms; the `resolveOpencodeExecutable` Javadoc says `opencode` on non-Windows).
- Write `.fullygenerated` only after the binary passes the placeholder check, so the warning (and a reinstall) repeats instead of falling back to the opaque error=216.
- Don't let a `null` executable stop the job: `RunOpencodeCommand` already has an `npm exec` fallback for that case.
- Confirm the pnpm bundled on the servoy-eclipse `lts_2026` branch honours `allowBuilds` with a `name@version` key (pnpm 10 used `onlyBuiltDependencies`).
- Product call: the project `.npmrc` silently overrides a user or company `ignore-scripts=true` for this install dir. Consider a note in the `.npmrc` comment, and a check in the update-opencode skill that a new pin adds no dependency with install scripts (also needed because `strictDepBuilds: true` would fail the pnpm install).
- `RealOpencodeServer` covers only the npm path; the pnpm path has no automated end-to-end check.
- Confirm 2026.12 is the intended Fix Version, given that the fix already shipped in 2026.3.3.
