# SVY-21626 peer-review summary

**Risk: LOW.** The change is markdown only. The surviving findings are documentation inconsistencies: an agent following them makes one refused git call and then recovers.

Reviewed scope: skill4servoy `84a223f` (5 shipped skill files, +58/-33) and Servoy-Copilot `fb15bdb7` (triage + spec docs only), both on `master`.

## Manual test plan

Setup: Servoy Developer with MCP 2026.3.2 or newer, the updated skill pack, a workspace with a solution nested in a git repository, and a second git repository open in the workspace.

Verifying the fix:
1. Start an Orchestrator run. Check that the first git call is `servoy-git_gitListRepositories` or a call with `repo`, and that permissions do not deny it.
2. Ask the Developer agent to stage and commit `handoff/<KEY>/spec.md` at the repository root. Check that it uses `repo` and that the commit lands.
3. Commit with nothing staged. Expect `Nothing to commit - no staged changes.`

Regression checks:
1. Pass a solution name as `repo`. It should still resolve through the project-name fallback.
2. Pass an absolute working-tree path with backslashes, and one with a trailing slash. Both should resolve.
3. Pass a workspace-relative path with more than one segment (`group/repo`). Record whether it resolves, is refused, or throws.
4. As the Reviewer (read-only) role, run `gitListRepositories`, `gitStatus` and `gitLog` with `repo`. All three should be allowed, and no write tool should be reachable.
5. In a nested layout, give the Developer agent a task that ends in a commit. Note whether it passes `projectName` = solution name or uses `repo`.

## Possible improvements / follow-ups

- **Agent prompts still state the old rule.** At skill4servoy `origin/master`, `agents/Developer.md:330`, `Reviewer.md:275` and `Orchestrator.md:484` still say `servoy-git_*` wants the solution name. That contradicts `mcp-git-and-history.md` ("prefer `repo`"). The Orchestrator's Step 1 also names `listProjects` as the only source of the git target.
- **"Workspace-relative" `repo` paths are not supported by the MCP.** The pack (`mcp-git-and-history.md:23`, earlier `mcp-tooling.md:660`) and the `GitService` Javadoc (`GitService.java:185`) promise them. `getRepositoryByNameOrPath` matches only the exact absolute work-tree path or the folder name. Either drop the claim from the docs or implement it in the MCP.
- **servoy-guard's commit check reads only the session root.** Its staged-header check runs `git diff --cached` in the session root, not in the repository passed as `repo`. A commit to a second repository is therefore not checked. This is a quality guard, not a security boundary.
- **Release-gate evidence.** Spec §2.2 says the "Blocked until the new MCP ships" gate was "confirmed open" without citing a source. Today the MCP 2026.3.2 floor covers the contract.
- `GitService.java:182-191`: two Javadoc blocks sit stacked above `workspaceRepositories()`, so one is orphaned.

## Release target

Fix Version `2026.12`: **INDETERMINATE**.
- skill4servoy: no tags or release branches, so there is no ref to map to 2026.12. `84a223f` is on `origin/master`.
- Servoy-Copilot: `fb15bdb7` is docs only and is in tags `2026.3.3` and `2026.12_RC1`. The MCP contract it documents (`948be973`, `e34025c4`) is in the same tags and precedes the 2026.3.2 bundle bump (`559e2bd9`).
