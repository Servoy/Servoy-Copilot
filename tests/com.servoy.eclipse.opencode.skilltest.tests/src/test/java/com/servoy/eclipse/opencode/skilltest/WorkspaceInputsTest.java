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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkspaceInputsTest {

	@TempDir
	Path tmp;

	private File baselineWithMockup() throws IOException {
		Path baseline = tmp.resolve("baseline"); //$NON-NLS-1$
		Files.createDirectories(baseline.resolve("inputs/specs")); //$NON-NLS-1$
		Files.writeString(baseline.resolve("inputs/specs/03_order_tabs.html"), "<html>mockup</html>", //$NON-NLS-1$ //$NON-NLS-2$
				StandardCharsets.UTF_8);
		return baseline.toFile();
	}

	private File solutionFolder() throws IOException {
		return Files.createDirectories(tmp.resolve("aiTests3")).toFile(); //$NON-NLS-1$
	}

	@Test
	@DisplayName("the input lands in the solution folder under its 'to' path, and the log names the absolute path")
	void stagesIntoTheSolutionFolder() throws IOException {
		List<String> log = new ArrayList<>();
		File solution = solutionFolder();

		List<File> staged = new WorkspaceInputs(log::add).stage(
				List.of(new Baseline.Input("inputs/specs/03_order_tabs.html", "specs/03_order_tabs.html")), //$NON-NLS-1$ //$NON-NLS-2$
				baselineWithMockup(), solution);

		File expected = new File(solution, "specs/03_order_tabs.html"); //$NON-NLS-1$
		assertEquals(List.of(expected), staged);
		assertEquals("<html>mockup</html>", Files.readString(expected.toPath(), StandardCharsets.UTF_8)); //$NON-NLS-1$
		assertTrue(log.get(0).contains(expected.getAbsolutePath()), "logs where the file landed: " + log); //$NON-NLS-1$
	}

	@Test
	@DisplayName("a 'to' path that escapes the solution folder is refused and nothing is written outside")
	void refusesAnEscapingDestination() throws IOException {
		File solution = solutionFolder();
		WorkspaceInputs inputs = new WorkspaceInputs(null);
		IOException e = assertThrows(IOException.class, () -> inputs.stage(
				List.of(new Baseline.Input("inputs/specs/03_order_tabs.html", "../specs/03_order_tabs.html")), //$NON-NLS-1$ //$NON-NLS-2$
				baselineWithMockup(), solution));
		assertTrue(e.getMessage().contains("escapes the solution folder"), e.getMessage()); //$NON-NLS-1$
		assertFalse(Files.exists(tmp.resolve("specs/03_order_tabs.html"))); //$NON-NLS-1$
	}

	@Test
	@DisplayName("a missing source file in the baseline fails the staging")
	void missingSourceFails() throws IOException {
		File solution = solutionFolder();
		assertThrows(IOException.class, () -> new WorkspaceInputs(null).stage(
				List.of(new Baseline.Input("inputs/specs/absent.html", "specs/absent.html")), //$NON-NLS-1$ //$NON-NLS-2$
				baselineWithMockup(), solution));
	}

	@Test
	@DisplayName("a missing solution folder fails the staging instead of writing somewhere else")
	void missingTargetFails() throws IOException {
		File baseline = baselineWithMockup();
		assertThrows(IOException.class, () -> new WorkspaceInputs(null).stage(
				List.of(new Baseline.Input("inputs/specs/03_order_tabs.html", "specs/03_order_tabs.html")), //$NON-NLS-1$ //$NON-NLS-2$
				baseline, tmp.resolve("no-such-solution").toFile())); //$NON-NLS-1$
	}

	@Test
	@DisplayName("no inputs: nothing is staged")
	void noInputs() throws IOException {
		assertTrue(new WorkspaceInputs(null).stage(List.of(), null, null).isEmpty());
	}
}
