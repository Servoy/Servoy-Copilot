/*
 This file belongs to the Servoy development and deployment environment, Copyright (C) 2026 Servoy BV

 This program is free software; you can redistribute it and/or modify it under
 the terms of the GNU Affero General Public License as published by the Free
 Software Foundation; either version 3 of the License, or (at your option) any
 later version.

 This program is distributed in the hope that it will be useful, but WITHOUT
 ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 FOR A PARTICULAR PURPOSE. See the GNU Affero General Public License for more details.

 You should have received a copy of the GNU Affero General Public License along
 with this program; if not, see http://www.gnu.org/licenses or write to the Free
 Software Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301 USA.
*/
package com.servoy.eclipse.developer.mcp.servers;

import java.util.Optional;

import jakarta.inject.Inject;

import org.eclipse.e4.core.di.annotations.Creatable;

import com.servoy.eclipse.developer.mcp.annotations.McpServer;
import com.servoy.eclipse.developer.mcp.annotations.Tool;
import com.servoy.eclipse.developer.mcp.annotations.ToolParam;
import com.servoy.eclipse.developer.mcp.services.GitService;

/**
 * MCP server providing Git operations for the Servoy Developer MCP endpoint.
 * <p>
 * Endpoint: {@code /mcp/servoy-git}
 * </p>
 * <p>
 * Uses EGit/JGit APIs to interact with the Git repository associated with workspace projects.
 * </p>
 */
@Creatable
@McpServer(name = "servoy-git")
public class ServoyGitServer
{
	@Inject
	GitService gitService;

	/** Default constructor - required by E4 DI (ContextInjectionFactory.make). */
	public ServoyGitServer() { }

	/** Testing constructor - initialises services directly without E4 DI. */
	public ServoyGitServer(GitService gitService)
	{
		this.gitService = gitService;
	}

	private static final String REPO_PARAM_DESC = "Repository to target directly, by name (its working-tree folder name) or working-tree path, independent of any project. When given it takes precedence over projectName; use gitListRepositories to discover valid values. Default: resolve from projectName.";

	@Tool(name = "gitStatus", description = "Shows the working tree status of the Git repository. Displays staged, unstaged, untracked files and current branch info. Target the repository with 'repo', or an Eclipse project with 'projectName'. Returns: text as 'git status' prints it, also as structuredContent {branch,upstreamBranch,aheadCount,behindCount,staged,unstaged,untracked,conflicting,totalChanges,clean}; each file is {repoPath,filePath,changeType}: repoPath repository-relative, filePath project-relative (null outside the project or without projectName).", type = "object")
	public Object gitStatus(
		@ToolParam(name = "projectName", description = "The Eclipse project name (use listProjects to find it). Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo)
	{
		return gitService.getStatusResult(projectName, repo);
	}

	@Tool(name = "gitShow", description = "Shows one commit and the change it introduced against its first parent - what 'git show' prints. A root commit is diffed against an empty tree; a merge commit lists both parents while the diff follows the first. Target the repository with 'repo', or an Eclipse project with 'projectName'.", type = "object")
	public String gitShow(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo,
		@ToolParam(name = "revision", description = "Branch, tag or commit sha to show. Default: HEAD", required = false) String revision,
		@ToolParam(name = "pathFilter", description = "Comma-separated paths; when given, only those appear in the diff. With 'projectName', each is either project-relative or repository-relative (a path copied from gitStatus works), and must be inside that project: a repository path of an existing file outside it is refused - pass 'repo' and leave 'projectName' empty to reach it. Omit it and the commit's WHOLE diff is shown, not just the project's part; pass '.' for the project only.", required = false) String pathFilter)
	{
		return gitService.showCommit(projectName, repo, revision, pathFilter);
	}

	@Tool(name = "gitTagList", description = "Lists the repository's tags, marking annotated ones and showing their message. Target the repository with 'repo', or an Eclipse project with 'projectName'. Returns: text, also as structuredContent {tags:[{name,annotated,target,message}]}.", type = "object")
	public Object gitTagList(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo)
	{
		return gitService.listTagsResult(projectName, repo);
	}

	@Tool(name = "gitTag", description = "Creates a tag at a revision (HEAD by default): annotated when a message is given, lightweight otherwise. Target the repository with 'repo', or an Eclipse project with 'projectName'.", type = "object")
	public String gitTag(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo,
		@ToolParam(name = "tagName", description = "The tag name (e.g. 'v1.2.0')", required = true) String tagName,
		@ToolParam(name = "message", description = "When given, the tag is annotated and carries this message", required = false) String message,
		@ToolParam(name = "revision", description = "Branch, tag or commit to tag. Default: HEAD", required = false) String revision)
	{
		return gitService.createTag(projectName, repo, tagName, message, revision);
	}

	@Tool(name = "gitDeleteTag", description = "Deletes a local tag, reporting what it pointed at before it went. Target the repository with 'repo', or an Eclipse project with 'projectName'.", type = "object")
	public String gitDeleteTag(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo,
		@ToolParam(name = "tagName", description = "The tag name to delete", required = true) String tagName)
	{
		return gitService.deleteTag(projectName, repo, tagName);
	}

	@Tool(name = "gitRemoteList", description = "Lists the remotes configured for the repository with their fetch and push URLs. Use this to discover a valid remote name instead of assuming 'origin'. Target the repository with 'repo', or an Eclipse project with 'projectName'. Returns: text, also as structuredContent {remotes:[{name,fetchUrl,pushUrl}]} (credentials redacted).", type = "object")
	public Object gitRemoteList(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo)
	{
		return gitService.listRemotesResult(projectName, repo);
	}

	@Tool(name = "gitDiscardChanges", description = "DESTRUCTIVE AND IRREVERSIBLE: discards uncommitted modifications of tracked files by restoring their working-tree content from the index ('git checkout -- <path>'). The discarded content was never committed, so it is NOT in Local History and CANNOT be recovered - use gitStash instead when there is any doubt. Staged changes and untracked files are left alone. Paths may be project-relative or repository-relative and may be comma-separated. With 'projectName', '.' means THAT PROJECT only and a path must be inside it - a repository path outside the project is refused, naming the project; to reach a file outside any project, pass 'repo' and leave 'projectName' empty. Target the repository with 'repo', or an Eclipse project with 'projectName'.", type = "object")
	public String gitDiscardChanges(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo,
		@ToolParam(name = "filePattern", description = "Comma-separated files or folders to discard, or '.' for the whole project. With 'projectName', each path must be inside that project, either project-relative ('src/Foo.java') or repository-relative as gitStatus prints it ('bundles/my.project/src/Foo.java'). A repository path outside the project is refused, naming the project; to reach it, pass 'repo' and leave 'projectName' empty.", required = true) String filePattern)
	{
		return gitService.discardChanges(projectName, repo, filePattern);
	}

	@Tool(name = "gitResetToRevision", description = "Moves the checked-out branch to a revision ('git reset'). SOFT keeps the index and working tree, so the commits between become staged changes - the way to undo a commit while keeping its work. MIXED (the default) also resets the index. HARD also rewrites the working tree, which DISCARDS UNCOMMITTED WORK, and is how a conflicted merge or cherry-pick is abandoned. Target the repository with 'repo', or an Eclipse project with 'projectName'.", type = "object")
	public String gitResetToRevision(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo,
		@ToolParam(name = "revision", description = "Branch, tag or commit to move to (e.g. 'HEAD~1', a sha). Default: HEAD", required = false) String revision,
		@ToolParam(name = "mode", description = "SOFT, MIXED or HARD. Default: MIXED", required = false) String mode)
	{
		return gitService.resetToRevision(projectName, repo, revision, mode);
	}

	@Tool(name = "gitLog", description = "Shows the commit history of a Git repository. Optionally walk back from a given revision, and/or list only the commits touching some paths (see 'pathFilter' for which paths are accepted with a 'projectName'). Target the repository with 'repo', or an Eclipse project with 'projectName'. Returns: text as 'git log' prints it, also as structuredContent {commits:[{id,shortId,authorName,authorEmail,date,message}]} (date ISO-8601).", type = "object")
	public Object gitLog(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo,
		@ToolParam(name = "maxCount", description = "Maximum number of commits to show (default: 20)", required = false) String maxCount,
		@ToolParam(name = "revision", description = "Branch, tag or commit to walk back from. Default: the current branch", required = false) String revision,
		@ToolParam(name = "pathFilter", description = "Comma-separated paths; when given, only commits touching them are listed. With 'projectName', each is either project-relative or repository-relative (a path copied from gitStatus works), and must be inside that project: a repository path of an existing file outside it is refused - pass 'repo' and leave 'projectName' empty to reach it. Omit it and the WHOLE repository's history is listed, not just the project's; pass '.' for the project only.", required = false) String pathFilter)
	{
		int count = Optional.ofNullable(maxCount).map(Integer::parseInt).orElse(20);
		return gitService.getLogResult(projectName, repo, count, revision, pathFilter);
	}

	@Tool(name = "gitAdd", description = "Stages files for the next commit. With 'projectName', '.' means THAT PROJECT only and a path must be inside it - a repository path outside the project is refused, naming the project. To stage a file outside any project (a repo-root 'docs/' or 'handoff/' file), target the repository instead: pass 'repo' and leave 'projectName' empty, where '.' then means the whole repository. Reports the files it actually staged, so staging nothing is visible rather than reported as success.", type = "object")
	public String gitAdd(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo,
		@ToolParam(name = "filePattern", description = "Comma-separated files or folders to stage, or '.' for the whole project. With 'projectName', each path must be inside that project, either project-relative ('src/Foo.java') or repository-relative as gitStatus prints it ('bundles/my.project/src/Foo.java'). A repository path outside the project is refused, naming the project; to reach it, pass 'repo' and leave 'projectName' empty.", required = true) String filePattern)
	{
		return gitService.addFiles(projectName, repo, filePattern);
	}

	@Tool(name = "gitCommit", description = "Commits the currently staged changes with the given message. With 'all' every tracked file's modifications and deletions are staged first, repository-wide ('git commit -a'; new files still need gitAdd). With 'amend' the previous commit is replaced instead of a new one being added - history rewriting, so only safe on a commit that has not been pushed. Target the repository with 'repo', or an Eclipse project with 'projectName'.", type = "object")
	public String gitCommit(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo,
		@ToolParam(name = "message", description = "The commit message", required = true) String message,
		@ToolParam(name = "amend", description = "If 'true', replaces the previous commit. Default: false", required = false) String amend,
		@ToolParam(name = "all", description = "If 'true', stages all tracked modifications and deletions before committing. Default: false", required = false) String all)
	{
		boolean amendPrevious = Optional.ofNullable(amend).map(Boolean::parseBoolean).orElse(false);
		boolean stageTracked = Optional.ofNullable(all).map(Boolean::parseBoolean).orElse(false);
		return gitService.commit(projectName, repo, message, amendPrevious, stageTracked);
	}

	@Tool(name = "gitDiff", description = "Shows a unified diff. Without revisions it compares the index with the working tree, or with staged 'true' HEAD with the index. With 'fromRevision' and/or 'toRevision' it compares two revisions, or a revision with the working tree when toRevision is omitted (fromRevision defaults to HEAD when only toRevision is given). Optionally limited to some paths with 'pathFilter' (see its description for which paths are accepted with a 'projectName'), and whitespace-only differences ignored with 'ignoreWhitespace'. Target the repository with 'repo', or an Eclipse project with 'projectName'.", type = "object")
	public String gitDiff(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo,
		@ToolParam(name = "staged", description = "If 'true', shows staged (cached) changes instead of unstaged. Ignored when a revision is given. Default: false", required = false) String staged,
		@ToolParam(name = "pathFilter", description = "Comma-separated paths to limit the diff to, with 'projectName', each is either project-relative or repository-relative (a path copied from gitStatus works) and must be inside that project: a repository path of an existing file outside it is refused - pass 'repo' and leave 'projectName' empty to reach it. Omit it and the WHOLE repository is diffed, not just the project; pass '.' for the project only.", required = false) String pathFilter,
		@ToolParam(name = "ignoreWhitespace", description = "If 'true', ignores whitespace-only differences, so a reindented line is not reported as changed. Default: false", required = false) String ignoreWhitespace,
		@ToolParam(name = "fromRevision", description = "Older side of the comparison: branch, tag or commit (e.g. 'main', 'HEAD~3')", required = false) String fromRevision,
		@ToolParam(name = "toRevision", description = "Newer side of the comparison; the working tree when omitted", required = false) String toRevision)
	{
		boolean isStagedDiff = Optional.ofNullable(staged).map(Boolean::parseBoolean).orElse(false);
		boolean skipWhitespace = Optional.ofNullable(ignoreWhitespace).map(Boolean::parseBoolean).orElse(false);
		boolean comparingRevisions = (fromRevision != null && !fromRevision.isBlank()) ||
			(toRevision != null && !toRevision.isBlank());
		return comparingRevisions
			? gitService.getRevisionDiff(projectName, repo, fromRevision, toRevision, pathFilter, skipWhitespace)
			: gitService.getDiff(projectName, repo, isStagedDiff, pathFilter, skipWhitespace);
	}

	@Tool(name = "gitBranch", description = "Lists branches in the repository. The current branch is marked with an asterisk (*). Target the repository with 'repo', or an Eclipse project with 'projectName'. Returns: text, also as structuredContent {currentBranch,branches:[{name,current,remote}]}.", type = "object")
	public Object gitBranch(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo,
		@ToolParam(name = "includeRemote", description = "If 'true', includes remote-tracking branches. Default: false", required = false) String includeRemote)
	{
		boolean remote = Optional.ofNullable(includeRemote).map(Boolean::parseBoolean).orElse(false);
		return gitService.listBranchesResult(projectName, repo, remote);
	}

	@Tool(name = "gitCreateBranch", description = "Creates a new branch. Does not switch to it - use gitCheckout to switch. Target the repository with 'repo', or an Eclipse project with 'projectName'.", type = "object")
	public String gitCreateBranch(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo,
		@ToolParam(name = "branchName", description = "Name of the new branch to create", required = true) String branchName,
		@ToolParam(name = "startPoint", description = "Start point (branch name, tag, or commit SHA). Defaults to HEAD.", required = false) String startPoint)
	{
		return gitService.createBranch(projectName, repo, branchName, startPoint);
	}

	@Tool(name = "gitDeleteBranch", description = "Deletes a branch. Cannot delete the currently checked-out branch. Target the repository with 'repo', or an Eclipse project with 'projectName'.", type = "object")
	public String gitDeleteBranch(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo,
		@ToolParam(name = "branchName", description = "Name of the branch to delete", required = true) String branchName,
		@ToolParam(name = "force", description = "If 'true', force-deletes even if the branch is not fully merged. Default: false", required = false) String force)
	{
		boolean forceDelete = Optional.ofNullable(force).map(Boolean::parseBoolean).orElse(false);
		return gitService.deleteBranch(projectName, repo, branchName, forceDelete);
	}

	@Tool(name = "gitCheckout", description = "Checks out a branch, switching the working tree to that branch. Target the repository with 'repo', or an Eclipse project with 'projectName'.", type = "object")
	public String gitCheckout(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo,
		@ToolParam(name = "branchName", description = "The branch name to checkout", required = true) String branchName)
	{
		return gitService.checkoutBranch(projectName, repo, branchName);
	}

	@Tool(name = "gitReset", description = "Unstages files from the index (equivalent to 'git reset HEAD <file>'). Does not modify the working tree. With 'projectName', '.' means THAT PROJECT only and a path must be inside it - a repository path outside the project is refused, naming the project. To unstage a file outside any project, target the repository instead: pass 'repo' and leave 'projectName' empty, where '.' then unstages everything in the index (the working tree is never touched). Reports the files it actually unstaged.", type = "object")
	public String gitReset(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo,
		@ToolParam(name = "filePattern", description = "Comma-separated files or folders to unstage, or '.' for the whole project. With 'projectName', each path must be inside that project, either project-relative ('src/Foo.java') or repository-relative as gitStatus prints it ('bundles/my.project/src/Foo.java'). A repository path outside the project is refused, naming the project; to reach it, pass 'repo' and leave 'projectName' empty.", required = true) String filePattern)
	{
		return gitService.resetFiles(projectName, repo, filePattern);
	}

	@Tool(name = "gitStash", description = "Stashes the current working directory and index changes, reverting the working tree to HEAD. Target the repository with 'repo', or an Eclipse project with 'projectName'.", type = "object")
	public String gitStash(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo,
		@ToolParam(name = "message", description = "Message to describe the stash", required = false) String message)
	{
		return gitService.stash(projectName, repo, message);
	}

	@Tool(name = "gitStashPop", description = "Applies and removes the most recent stash entry, restoring previously stashed changes. Target the repository with 'repo', or an Eclipse project with 'projectName'.", type = "object")
	public String gitStashPop(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo)
	{
		return gitService.stashPop(projectName, repo);
	}

	@Tool(name = "gitStashList", description = "Lists all stash entries. Target the repository with 'repo', or an Eclipse project with 'projectName'. Returns: text, also as structuredContent {stashes:[{index,ref,id,message}]}.", type = "object")
	public Object gitStashList(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo)
	{
		return gitService.stashListResult(projectName, repo);
	}

	@Tool(name = "gitListRepositories", description = "Lists the Git repositories known to the workspace, each with its name, working-tree path and current branch. Use this to discover a valid 'repo' target for the other git tools, instead of guessing a project name. Returns: text, also as structuredContent {repositories:[{name,path,branch}]}.", type = "object")
	public Object gitListRepositories()
	{
		return gitService.listRepositoriesResult();
	}

	@Tool(name = "gitStagePatch", description = "Stages specific changes from a unified diff patch into the index without modifying the working tree. Use this to stage partial file changes for selective commits. The patch must be in standard unified diff format with file headers (--- a/path and +++ b/path) and @@ hunk headers. Target the repository with 'repo', or an Eclipse project with 'projectName'.", type = "object")
	public String gitStagePatch(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo,
		@ToolParam(name = "patch", description = "A unified diff patch string to stage. Must include file headers (--- a/path, +++ b/path) and @@ hunk headers.", required = true) String patch)
	{
		return gitService.stagePatch(projectName, repo, patch);
	}

	@Tool(name = "gitReadFile", description = "Reads a UTF-8 text file from a Git revision without changing the working tree. Use revision 'INDEX' to read the staged version; otherwise revision defaults to HEAD and may be a branch, tag, or commit. The path is relative to the Eclipse project. Target the repository with 'repo', or an Eclipse project with 'projectName'.", type = "object")
	public String gitReadFile(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo,
		@ToolParam(name = "filePath", description = "File path relative to the Eclipse project", required = true) String filePath,
		@ToolParam(name = "revision", description = "Git branch, tag, commit, or 'INDEX' for the staged version. Default: HEAD", required = false) String revision)
	{
		return gitService.readFileAtRevision(projectName, repo, filePath, revision);
	}

	@Tool(name = "gitRemove", description = "Removes files from the index only ('git rm --cached <file>'), so Git stops tracking them while the files stay on disk as untracked. The working tree is never touched. Paths may be project-relative or repository-relative and may be comma-separated; '.' covers every tracked file under the project. With 'projectName', '.' means THAT PROJECT only and a path must be inside it - a repository path outside the project is refused, naming the project; to reach a file outside any project, pass 'repo' and leave 'projectName' empty. Target the repository with 'repo', or an Eclipse project with 'projectName'.", type = "object")
	public String gitRemove(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo,
		@ToolParam(name = "filePattern", description = "Comma-separated files or folders, or '.' for every tracked file under the project. With 'projectName', each path must be inside that project, either project-relative or repository-relative as gitStatus prints it. A repository path outside the project is refused, naming the project; to reach it, pass 'repo' and leave 'projectName' empty.", required = true) String filePattern)
	{
		return gitService.removeFromIndex(projectName, repo, filePattern);
	}

	@Tool(name = "gitMerge", description = "Merges a branch, tag or commit into the checked-out branch. Reports FAST_FORWARD, MERGED, ALREADY_UP_TO_DATE, MERGED_NOT_COMMITTED (a squash: the result is staged, gitCommit it), CONFLICTED (conflict markers are in the working tree and the named files must be resolved, gitAdd-ed and gitCommit-ed, or the merge abandoned with gitResetToRevision HEAD mode HARD), BLOCKED (local changes to the named files would be overwritten; nothing was merged) or FAILED. Target the repository with 'repo', or an Eclipse project with 'projectName'.", type = "object")
	public String gitMerge(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo,
		@ToolParam(name = "ref", description = "The branch, tag or commit to merge into the current branch", required = true) String ref,
		@ToolParam(name = "fastForward", description = "FF (fast-forward when possible, the default), NO_FF (always create a merge commit) or FF_ONLY (refuse unless a fast-forward)", required = false) String fastForward,
		@ToolParam(name = "squash", description = "If 'true', stages the merged result without committing it. Default: false", required = false) String squash,
		@ToolParam(name = "message", description = "Message for the merge commit", required = false) String message)
	{
		boolean squashResult = Optional.ofNullable(squash).map(Boolean::parseBoolean).orElse(false);
		return gitService.merge(projectName, repo, ref, fastForward, squashResult, message);
	}

	@Tool(name = "gitRebase", description = "HISTORY REWRITING: rebases the checked-out branch onto an upstream, or drives a rebase already in progress. Replayed commits get new shas, so this is only safe on commits that have not been pushed. operation BEGIN (the default, needs 'upstream') starts it; on a conflict it reports STOPPED with the commit being replayed and the conflicting files, and the repository STAYS mid-rebase - resolve and gitAdd them, then call again with operation CONTINUE, or SKIP that commit, or ABORT to put the branch back. Other outcomes: OK, UP_TO_DATE, FAST_FORWARD, ABORTED, NOTHING_TO_COMMIT (the replayed commit became empty: SKIP or ABORT), UNCOMMITTED_CHANGES and BLOCKED (local changes stop it; commit or stash them first) and FAILED. Target the repository with 'repo', or an Eclipse project with 'projectName'.", type = "object")
	public String gitRebase(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo,
		@ToolParam(name = "upstream", description = "The branch, tag or commit to rebase onto (e.g. 'main', 'origin/main'). Required for BEGIN, ignored otherwise", required = false) String upstream,
		@ToolParam(name = "operation", description = "BEGIN, CONTINUE, SKIP or ABORT. Default: BEGIN", required = false) String operation)
	{
		return gitService.rebase(projectName, repo, upstream, operation);
	}

	@Tool(name = "gitCherryPick", description = "Applies the changes of one or more existing commits to the checked-out branch as new commits. Reports APPLIED with the commits created, CONFLICTED (a commit did not apply cleanly: the named files hold conflict markers and the repository stays mid-operation until they are resolved, staged and committed, or abandoned with gitResetToRevision HEAD mode HARD) or BLOCKED (local changes to the named files would be overwritten; nothing was applied). Target the repository with 'repo', or an Eclipse project with 'projectName'.", type = "object")
	public String gitCherryPick(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo,
		@ToolParam(name = "commits", description = "Comma-separated commit shas or refs to apply, oldest first", required = true) String commits)
	{
		return gitService.cherryPick(projectName, repo, commits);
	}

	@Tool(name = "gitRevert", description = "Undoes the changes of one or more existing commits with new commits that apply the reverse patch, leaving history intact - the safe alternative to gitResetToRevision on commits that have been pushed. Reports APPLIED with the commits created, CONFLICTED (a reverse patch did not apply cleanly: the named files hold conflict markers and the repository stays mid-operation until they are resolved, staged and committed, or abandoned with gitResetToRevision HEAD mode HARD) or BLOCKED (local changes to the named files would be overwritten; nothing was applied). Target the repository with 'repo', or an Eclipse project with 'projectName'.", type = "object")
	public String gitRevert(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo,
		@ToolParam(name = "commits", description = "Comma-separated commit shas or refs to undo", required = true) String commits)
	{
		return gitService.revert(projectName, repo, commits);
	}

	@Tool(name = "gitFetch", description = "Fetches from a remote without touching the working tree, and reports every remote-tracking ref that moved. A remote that cannot be reached, or that refuses the credentials, is reported as FAILED with the reason rather than throwing. HTTPS credentials come from EGit's secure store, the same place the IDE's own fetch uses; SSH uses the IDE's keys and agent. Target the repository with 'repo', or an Eclipse project with 'projectName'.", type = "object")
	public String gitFetch(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo,
		@ToolParam(name = "remote", description = "The remote name. Default: origin - use gitRemoteList to see what is configured", required = false) String remote,
		@ToolParam(name = "prune", description = "If 'true', removes remote-tracking refs the remote no longer has. Default: false", required = false) String prune)
	{
		boolean pruneRefs = Optional.ofNullable(prune).map(Boolean::parseBoolean).orElse(false);
		return gitService.fetch(projectName, repo, remote, pruneRefs);
	}

	@Tool(name = "gitPull", description = "Fetches and then merges - or with 'rebase' rebases onto - the upstream of the checked-out branch. Reports FAST_FORWARD, MERGED, REBASED, ALREADY_UP_TO_DATE, CONFLICTED (the named files hold conflict markers and the repository is mid-merge or mid-rebase: finish it with gitAdd and gitCommit or gitRebase CONTINUE, or abandon it), BLOCKED (local changes to the named files would be overwritten; only the fetch happened) or FAILED. A branch with no configured upstream needs 'remoteBranch', or a gitPush with setUpstream 'true' first. Target the repository with 'repo', or an Eclipse project with 'projectName'.", type = "object")
	public String gitPull(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo,
		@ToolParam(name = "remote", description = "The remote name. Default: the branch's configured remote, else origin", required = false) String remote,
		@ToolParam(name = "remoteBranch", description = "The branch on the remote. Default: the branch's configured upstream", required = false) String remoteBranch,
		@ToolParam(name = "rebase", description = "If 'true', rebases local commits onto the fetched ones instead of merging. Default: false", required = false) String rebase)
	{
		boolean rebaseLocal = Optional.ofNullable(rebase).map(Boolean::parseBoolean).orElse(false);
		return gitService.pull(projectName, repo, remote, remoteBranch, rebaseLocal);
	}

	@Tool(name = "gitPush", description = "Pushes a local branch - the checked-out one by default - to a remote. Reports PUSHED, UP_TO_DATE, REJECTED (the remote has commits the branch does not: gitPull first, or push again with force 'true' to overwrite) or FAILED (unreachable, or credentials refused), with each ref's outcome in Git's own words. WARNING: force 'true' OVERWRITES the remote branch and can destroy commits other people have. setUpstream 'true' records the pushed branch as the local branch's upstream, so later gitPull and gitPush calls need no arguments. HTTPS credentials come from EGit's secure store; SSH uses the IDE's keys and agent. Target the repository with 'repo', or an Eclipse project with 'projectName'.", type = "object")
	public String gitPush(
		@ToolParam(name = "projectName", description = "The Eclipse project name. Optional when 'repo' is given.", required = false) String projectName,
		@ToolParam(name = "repo", description = REPO_PARAM_DESC, required = false) String repo,
		@ToolParam(name = "remote", description = "The remote name. Default: origin", required = false) String remote,
		@ToolParam(name = "branch", description = "The local branch to push. Default: the checked-out branch", required = false) String branch,
		@ToolParam(name = "setUpstream", description = "If 'true', records the remote branch as the local branch's upstream ('git push -u'). Default: false", required = false) String setUpstream,
		@ToolParam(name = "force", description = "If 'true', OVERWRITES the remote branch even when it has commits the local one does not. Default: false", required = false) String force)
	{
		boolean trackUpstream = Optional.ofNullable(setUpstream).map(Boolean::parseBoolean).orElse(false);
		boolean forcePush = Optional.ofNullable(force).map(Boolean::parseBoolean).orElse(false);
		return gitService.push(projectName, repo, remote, branch, trackUpstream, forcePush);
	}

	@Tool(name = "gitInit", description = "Initializes a Git repository in the workspace root directory and connects all workspace projects to it. Creates a default .gitignore and an initial commit. If a repository already exists, connects the specified project to it.", type = "object")
	public String gitInit(
		@ToolParam(name = "projectName", description = "Any Eclipse project name in the workspace (used to identify the workspace)", required = true) String projectName)
	{
		return gitService.initRepository(projectName);
	}
}
