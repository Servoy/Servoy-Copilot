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
package com.servoy.eclipse.developer.mcp.services;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.StoredConfig;
import org.eclipse.jgit.revwalk.RevCommit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.servoy.eclipse.developer.mcp.McpToolResult;

/**
 * The structured part of the git list tools (SVY-21784 phase 2), driven through the {@code GitService} cores that
 * take an already-resolved repository: the data matches the repository and the text stays what the prose renderer
 * produced before.
 */
public class GitServiceStructuredResultTest
{
	@TempDir
	Path tempDir;

	private Git git;
	private Repository repository;

	@BeforeEach
	void setUp() throws Exception
	{
		git = Git.init().setDirectory(tempDir.toFile()).setInitialBranch("main").call();
		repository = git.getRepository();
	}

	@AfterEach
	void tearDown()
	{
		if (git != null) git.close();
	}

	private RevCommit commitFile(String name, String content, String message) throws Exception
	{
		Path file = tempDir.resolve(name);
		Files.createDirectories(file.getParent());
		Files.writeString(file, content);
		git.add().addFilepattern(".").call();
		return git.commit().setMessage(message).call();
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> data(McpToolResult result)
	{
		return (Map<String, Object>)result.structured();
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> list(McpToolResult result, String key)
	{
		return (List<Map<String, Object>>)data(result).get(key);
	}

	@Test
	@DisplayName("status lists each change in both path vocabularies; filePath is null outside the project")
	void statusCarriesBothPathForms() throws Exception
	{
		commitFile("proj/a.txt", "one\n", "initial");
		Files.writeString(tempDir.resolve("proj/a.txt"), "two\n");
		Files.writeString(tempDir.resolve("proj/new.txt"), "new\n");
		Files.writeString(tempDir.resolve("root.txt"), "root\n");
		git.add().addFilepattern("proj/new.txt").call();

		McpToolResult result = GitService.statusResult(repository, "proj");
		Map<String, Object> d = data(result);
		List<Map<String, Object>> staged = list(result, "staged");
		List<Map<String, Object>> unstaged = list(result, "unstaged");
		List<Map<String, Object>> untracked = list(result, "untracked");

		assertAll(
			() -> assertTrue(result.text().startsWith("On branch main"), result.text()),
			() -> assertEquals("main", d.get("branch")),
			() -> assertEquals(Boolean.FALSE, d.get("clean")),
			() -> assertEquals(3, d.get("totalChanges")),
			() -> assertEquals(Map.of("repoPath", "proj/new.txt", "filePath", "new.txt", "changeType", "ADDED"), staged.get(0)),
			() -> assertEquals("proj/a.txt", unstaged.get(0).get("repoPath")),
			() -> assertEquals("a.txt", unstaged.get(0).get("filePath")),
			() -> assertEquals("MODIFIED", unstaged.get(0).get("changeType")),
			() -> assertEquals("root.txt", untracked.get(0).get("repoPath")),
			() -> assertNull(untracked.get(0).get("filePath"), "a file outside the project has no project-relative path"));
	}

	@Test
	@DisplayName("status on the repository-centric path has no filePath; a clean tree says so")
	void statusWithoutProject() throws Exception
	{
		commitFile("a.txt", "one\n", "initial");
		McpToolResult clean = GitService.statusResult(repository, null);
		assertAll(
			() -> assertEquals(Boolean.TRUE, data(clean).get("clean")),
			() -> assertTrue(clean.text().contains("nothing to commit, working tree clean")),
			() -> assertNull(data(clean).get("upstreamBranch")));

		Files.writeString(tempDir.resolve("a.txt"), "two\n");
		Map<String, Object> change = list(GitService.statusResult(repository, null), "unstaged").get(0);
		assertAll(
			() -> assertEquals("a.txt", change.get("repoPath")),
			() -> assertNull(change.get("filePath")));
	}

	@Test
	@DisplayName("a project at the repository root uses the repository path as its project path")
	void statusProjectAtRoot() throws Exception
	{
		commitFile("a.txt", "one\n", "initial");
		Files.writeString(tempDir.resolve("a.txt"), "two\n");
		assertEquals("a.txt", list(GitService.statusResult(repository, ""), "unstaged").get(0).get("filePath"));
	}

	@Test
	@DisplayName("branches: current branch and each branch, with the text unchanged")
	void branches() throws Exception
	{
		commitFile("a.txt", "one\n", "initial");
		git.branchCreate().setName("feature").call();
		McpToolResult result = GitService.branchListResult(repository, false);
		List<Map<String, Object>> branches = list(result, "branches");
		assertAll(
			() -> assertEquals("  feature\n* main\n", result.text()),
			() -> assertEquals("main", data(result).get("currentBranch")),
			() -> assertEquals(Map.of("name", "feature", "current", false, "remote", false), branches.get(0)),
			() -> assertEquals(Map.of("name", "main", "current", true, "remote", false), branches.get(1)));
	}

	@Test
	@DisplayName("tags: lightweight and annotated, with the full target id")
	void tags() throws Exception
	{
		RevCommit commit = commitFile("a.txt", "one\n", "initial");
		git.tag().setName("light").setAnnotated(false).call();
		git.tag().setName("rel").setMessage("release one").call();
		McpToolResult result = GitService.tagListResult(repository);
		List<Map<String, Object>> tags = list(result, "tags");
		assertAll(
			() -> assertEquals(GitService.renderTagList(repository), result.text()),
			() -> assertEquals("light", tags.get(0).get("name")),
			() -> assertEquals(Boolean.FALSE, tags.get(0).get("annotated")),
			() -> assertEquals(commit.getName(), tags.get(0).get("target")),
			() -> assertEquals("rel", tags.get(1).get("name")),
			() -> assertEquals(Boolean.TRUE, tags.get(1).get("annotated")),
			() -> assertEquals(commit.getName(), tags.get(1).get("target")),
			() -> assertEquals("release one", tags.get(1).get("message")));
	}

	@Test
	@DisplayName("remotes: the structured URLs are redacted like the text")
	void remotesAreRedacted() throws Exception
	{
		StoredConfig config = repository.getConfig();
		config.setString("remote", "origin", "url", "https://user:secret@example.invalid/repo.git");
		config.save();
		McpToolResult result = GitService.remoteListResult(repository);
		Map<String, Object> origin = list(result, "remotes").get(0);
		assertAll(
			() -> assertEquals("origin", origin.get("name")),
			() -> assertFalse(String.valueOf(origin.get("fetchUrl")).contains("secret"), "fetchUrl must be redacted: " + origin),
			() -> assertFalse(String.valueOf(origin.get("pushUrl")).contains("secret"), "pushUrl must be redacted: " + origin),
			() -> assertFalse(result.text().contains("secret")));
	}

	@Test
	@DisplayName("empty lists: the text keeps its 'no ...' sentence and the list is empty")
	void emptyLists() throws Exception
	{
		commitFile("a.txt", "one\n", "initial");
		assertAll(
			() -> assertEquals("No tags.", GitService.tagListResult(repository).text()),
			() -> assertTrue(list(GitService.tagListResult(repository), "tags").isEmpty()),
			() -> assertEquals("No remotes configured.", GitService.remoteListResult(repository).text()),
			() -> assertTrue(list(GitService.remoteListResult(repository), "remotes").isEmpty()),
			() -> assertEquals("No stashes found.", GitService.stashListResult(repository).text()),
			() -> assertTrue(list(GitService.stashListResult(repository), "stashes").isEmpty()));
	}

	@Test
	@DisplayName("stashes: index, ref, id and message")
	void stashes() throws Exception
	{
		commitFile("a.txt", "one\n", "initial");
		Files.writeString(tempDir.resolve("a.txt"), "two\n");
		RevCommit stash = git.stashCreate().setWorkingDirectoryMessage("wip").call();
		McpToolResult result = GitService.stashListResult(repository);
		Map<String, Object> entry = list(result, "stashes").get(0);
		assertAll(
			() -> assertEquals("stash@{0}: wip\n", result.text()),
			() -> assertEquals(0, entry.get("index")),
			() -> assertEquals("stash@{0}", entry.get("ref")),
			() -> assertEquals(stash.getName(), entry.get("id")),
			() -> assertEquals("wip", entry.get("message")));
	}

	@Test
	@DisplayName("fileChange maps the two vocabularies on a path-segment boundary")
	void fileChangeBoundary()
	{
		assertAll(
			() -> assertEquals("x.js", GitService.fileChange("p", "p/x.js", "ADDED").get("filePath")),
			() -> assertNull(GitService.fileChange("p", "p-tests/x.js", "ADDED").get("filePath"), "a sibling with the same prefix is outside"),
			() -> assertNull(GitService.fileChange(null, "p/x.js", "ADDED").get("filePath")),
			() -> assertEquals("p/x.js", GitService.fileChange("", "p/x.js", "ADDED").get("filePath")));
	}
}
