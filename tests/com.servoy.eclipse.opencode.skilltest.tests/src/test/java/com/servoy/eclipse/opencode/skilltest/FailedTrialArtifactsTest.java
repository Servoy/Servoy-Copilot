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

package com.servoy.eclipse.opencode.skilltest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FailedTrialArtifactsTest {

	@TempDir
	Path tmp;

	private Path write(Path dir, String name, String content) throws IOException {
		Files.createDirectories(dir);
		return Files.writeString(dir.resolve(name), content, StandardCharsets.UTF_8);
	}

	@Test
	@DisplayName("copies the root scope files, skips the injected verify scope and non-root files")
	void copiesRootScopes() throws IOException {
		Path solution = tmp.resolve("aiTestSolution"); //$NON-NLS-1$
		write(solution, "globals.js", "function getOrderStatusValues() {}"); //$NON-NLS-1$ //$NON-NLS-2$
		write(solution, "reports.js", "function x() {}"); //$NON-NLS-1$ //$NON-NLS-2$
		write(solution, "skilltest_verify.js", "function test_x() {}"); //$NON-NLS-1$ //$NON-NLS-2$
		write(solution, "rootmeta.obj", "{}"); //$NON-NLS-1$ //$NON-NLS-2$
		write(solution.resolve("forms"), "greeting.js", "var a;"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		Path target = tmp.resolve("out"); //$NON-NLS-1$

		List<String> copied = FailedTrialArtifacts.copyScopes(solution, Set.of("SkillTest_Verify"), target); //$NON-NLS-1$

		assertEquals(List.of("globals.js", "reports.js"), copied); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals("function getOrderStatusValues() {}", //$NON-NLS-1$
				Files.readString(target.resolve("globals.js"), StandardCharsets.UTF_8)); //$NON-NLS-1$
		assertFalse(Files.exists(target.resolve("skilltest_verify.js"))); //$NON-NLS-1$
	}

	@Test
	@DisplayName("no scope files: nothing copied and no empty target folder left behind")
	void noScopes() throws IOException {
		Path solution = tmp.resolve("empty"); //$NON-NLS-1$
		write(solution, "rootmeta.obj", "{}"); //$NON-NLS-1$ //$NON-NLS-2$
		Path target = tmp.resolve("out"); //$NON-NLS-1$
		assertTrue(FailedTrialArtifacts.copyScopes(solution, Set.of(), target).isEmpty());
		assertFalse(Files.exists(target));
	}

	@Test
	@DisplayName("target folder is <outputDir>/failed-trials/<safe id>/trial-<n>")
	void targetDir() {
		assertEquals(tmp.resolve("failed-trials").resolve("global-method-for-orderstatusvl").resolve("trial-1"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
				FailedTrialArtifacts.targetDir(tmp, "global-method-for-orderstatusvl", 1)); //$NON-NLS-1$
		assertEquals("a_b_.._c", FailedTrialArtifacts.safe("a/b\\..:c")); //$NON-NLS-1$ //$NON-NLS-2$
		assertEquals("unknown", FailedTrialArtifacts.safe(" ")); //$NON-NLS-1$ //$NON-NLS-2$
	}
}
