/*
 This file belongs to the Servoy development and deployment environment, Copyright (C) 1997-2026 Servoy BV

 This program is free software; you can redistribute it and/or modify it under
 the terms of the GNU Affero General Public License as published by the Free
 Software Foundation; either version 3 of the License, or (at your option) any
 later version.

 This program is distributed in the hope that it will be useful, but WITHOUT
 ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 FOR A PARTICULAR PURPOSE. See the GNU Affero General Public License for more details.

 You should have received a copy of the GNU Affero General Public License along
 with this program; if not, see http://www.gnu.org/licenses or write to the Free
 Software Foundation,Inc., 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301
*/

package com.servoy.eclipse.opencode.skilltest.headless;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.util.FileUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SolutionSetupGitResetTest {

	@TempDir
	Path tmp;

	private final List<String> log = new ArrayList<>();
	private final SetupLogger logger = log::add;

	private static void commitFile(Git git, String name, String content) throws Exception {
		File f = new File(git.getRepository().getWorkTree(), name);
		f.getParentFile().mkdirs();
		Files.writeString(f.toPath(), content, StandardCharsets.UTF_8);
		git.add().addFilepattern(name).call();
		git.commit().setMessage("add " + name).setSign(Boolean.FALSE).call();
	}

	private Git initRemote() throws Exception {
		Git remote = Git.init().setDirectory(tmp.resolve("remote").toFile()).setInitialBranch("master").call();
		commitFile(remote, "solutions/a/.project", "a");
		return remote;
	}

	private Git cloneOf(Git remote) throws Exception {
		return Git.cloneRepository().setURI(remote.getRepository().getDirectory().toURI().toString())
				.setDirectory(tmp.resolve("checkout").toFile()).setBranch("master").call();
	}

	@Test
	@DisplayName("a reused checkout picks up commits pushed to the remote after the clone")
	void picksUpNewRemoteCommits() throws Exception {
		try (Git remote = initRemote(); Git checkout = cloneOf(remote)) {
			commitFile(remote, "solutions/b/.project", "b");

			assertTrue(SolutionSetup.resetToRemote(checkout, "master", null, logger));

			File work = checkout.getRepository().getWorkTree();
			assertTrue(new File(work, "solutions/b/.project").isFile(), "new solution from the remote is checked out");
			assertEquals(remote.getRepository().resolve("HEAD"), checkout.getRepository().resolve("HEAD"));
		}
	}

	@Test
	@DisplayName("a shallow (depth 1) checkout, as the harness clones it, also picks up new remote commits")
	void shallowCheckoutPicksUpNewRemoteCommits() throws Exception {
		try (Git remote = initRemote();
				Git checkout = Git.cloneRepository().setURI(remote.getRepository().getDirectory().toURI().toString())
						.setDirectory(tmp.resolve("shallow").toFile()).setBranch("master")
						.setBranchesToClone(List.of("refs/heads/master")).setDepth(1).call()) {
			commitFile(remote, "solutions/b/.project", "b");

			assertTrue(SolutionSetup.resetToRemote(checkout, "master", null, logger));

			assertTrue(new File(checkout.getRepository().getWorkTree(), "solutions/b/.project").isFile());
			assertEquals(remote.getRepository().resolve("HEAD"), checkout.getRepository().resolve("HEAD"));
		}
	}

	@Test
	@DisplayName("local changes to tracked files are reverted to the remote state")
	void revertsLocalChanges() throws Exception {
		try (Git remote = initRemote(); Git checkout = cloneOf(remote)) {
			File tracked = new File(checkout.getRepository().getWorkTree(), "solutions/a/.project");
			Files.writeString(tracked.toPath(), "changed by agent", StandardCharsets.UTF_8);

			assertTrue(SolutionSetup.resetToRemote(checkout, "master", null, logger));

			assertEquals("a", Files.readString(tracked.toPath(), StandardCharsets.UTF_8));
		}
	}

	@Test
	@DisplayName("a blank ref follows the checkout's current branch")
	void blankRefUsesCurrentBranch() throws Exception {
		try (Git remote = initRemote(); Git checkout = cloneOf(remote)) {
			commitFile(remote, "solutions/b/.project", "b");

			assertTrue(SolutionSetup.resetToRemote(checkout, "", null, logger));

			assertTrue(new File(checkout.getRepository().getWorkTree(), "solutions/b/.project").isFile());
		}
	}

	@Test
	@DisplayName("when the fetch fails the checkout is reset to its local HEAD and a warning is logged")
	void fetchFailureFallsBackToLocalHead() throws Exception {
		Git remote = initRemote();
		try (Git checkout = cloneOf(remote)) {
			File remoteDir = remote.getRepository().getWorkTree();
			remote.close();
			FileUtils.delete(remoteDir, FileUtils.RECURSIVE);
			File tracked = new File(checkout.getRepository().getWorkTree(), "solutions/a/.project");
			Files.writeString(tracked.toPath(), "changed by agent", StandardCharsets.UTF_8);

			assertFalse(SolutionSetup.resetToRemote(checkout, "master", null, logger));

			assertEquals("a", Files.readString(tracked.toPath(), StandardCharsets.UTF_8));
			assertTrue(log.stream().anyMatch(l -> l.contains("WARN: fetch of 'master' failed")), log.toString());
		}
	}
}
