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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GeneratedCypressOutputTest {

	@TempDir
	Path workspace;

	private Path scripts;
	private Path cypress;

	private void write(Path file) throws IOException {
		Files.createDirectories(file.getParent());
		Files.writeString(file, "x", StandardCharsets.UTF_8); //$NON-NLS-1$
	}

	@BeforeEach
	void layout() throws IOException {
		scripts = workspace.resolve("jenkins-custom/e2e-test-scripts"); //$NON-NLS-1$
		cypress = scripts.resolve("cypress"); //$NON-NLS-1$
		// scaffold that must survive
		write(scripts.resolve("cypress.config.js")); //$NON-NLS-1$
		write(scripts.resolve("package.json")); //$NON-NLS-1$
		write(scripts.resolve("tsconfig.json")); //$NON-NLS-1$
		write(scripts.resolve("node_modules/typescript/package.json")); //$NON-NLS-1$
		write(cypress.resolve("support/commands.js")); //$NON-NLS-1$
		write(cypress.resolve("support/index.d.ts")); //$NON-NLS-1$
		// generated for aiTestSolution
		write(cypress.resolve("e2e/aiTestSolution/greeting.cy.ts")); //$NON-NLS-1$
		write(cypress.resolve("cy-form/aiTestSolution.greeting.spec.cy.js")); //$NON-NLS-1$
		write(cypress.resolve("cy-form-spec/aiTestSolution.greeting.spec.js")); //$NON-NLS-1$
		write(cypress.resolve("screenshots/greeting.cy.ts/failed.png")); //$NON-NLS-1$
		write(cypress.resolve("videos/greeting.cy.ts.mp4")); //$NON-NLS-1$
		write(cypress.resolve("preserved-artifacts/greeting-1/video.mp4")); //$NON-NLS-1$
		// another solution's specs
		write(cypress.resolve("e2e/otherSolution/orders.cy.ts")); //$NON-NLS-1$
		write(cypress.resolve("cy-form/otherSolution.orders.spec.cy.js")); //$NON-NLS-1$
	}

	@Test
	@DisplayName("removes the solution's specs, form specs and all run output")
	void removesGeneratedOutput() throws IOException {
		List<String> removed = GeneratedCypressOutput.clean(workspace, "aiTestSolution"); //$NON-NLS-1$

		assertEquals(List.of("e2e/aiTestSolution", "cy-form/aiTestSolution.greeting.spec.cy.js", //$NON-NLS-1$ //$NON-NLS-2$
				"cy-form-spec/aiTestSolution.greeting.spec.js", "screenshots/greeting.cy.ts", //$NON-NLS-1$ //$NON-NLS-2$
				"videos/greeting.cy.ts.mp4", "preserved-artifacts/greeting-1"), removed); //$NON-NLS-1$ //$NON-NLS-2$
		assertFalse(Files.exists(cypress.resolve("e2e/aiTestSolution"))); //$NON-NLS-1$
		assertFalse(Files.exists(cypress.resolve("screenshots/greeting.cy.ts"))); //$NON-NLS-1$
		// the run-output folders themselves stay
		assertTrue(Files.isDirectory(cypress.resolve("videos"))); //$NON-NLS-1$
	}

	@Test
	@DisplayName("keeps the scaffold, node_modules and other solutions' specs")
	void keepsScaffoldAndOtherSolutions() throws IOException {
		GeneratedCypressOutput.clean(workspace, "aiTestSolution"); //$NON-NLS-1$

		for (String kept : List.of("cypress.config.js", "package.json", "tsconfig.json", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
				"node_modules/typescript/package.json", "cypress/support/commands.js", "cypress/support/index.d.ts", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
				"cypress/e2e/otherSolution/orders.cy.ts", "cypress/cy-form/otherSolution.orders.spec.cy.js")) { //$NON-NLS-1$ //$NON-NLS-2$
			assertTrue(Files.exists(scripts.resolve(kept)), kept);
		}
	}

	@Test
	@DisplayName("a solution name that is a prefix of another solution's name does not touch the other's form specs")
	void prefixSolutionName() throws IOException {
		write(cypress.resolve("cy-form/aiTestSolution2.greeting.spec.cy.js")); //$NON-NLS-1$

		GeneratedCypressOutput.clean(workspace, "aiTestSolution"); //$NON-NLS-1$

		assertTrue(Files.exists(cypress.resolve("cy-form/aiTestSolution2.greeting.spec.cy.js"))); //$NON-NLS-1$
	}

	@Test
	@DisplayName("an unsafe or blank solution name only clears the run output")
	void unsafeSolutionName() throws IOException {
		for (String name : new String[] { "..", "../jenkins-custom", "a\\b", " ", null }) { //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
			GeneratedCypressOutput.clean(workspace, name);
			assertTrue(Files.exists(cypress.resolve("e2e/aiTestSolution/greeting.cy.ts")), String.valueOf(name)); //$NON-NLS-1$
			assertTrue(Files.exists(cypress.resolve("cy-form/aiTestSolution.greeting.spec.cy.js")), String.valueOf(name)); //$NON-NLS-1$
		}
		assertFalse(Files.exists(cypress.resolve("videos/greeting.cy.ts.mp4"))); //$NON-NLS-1$
		assertTrue(Files.exists(scripts.resolve("cypress.config.js"))); //$NON-NLS-1$
	}

	@Test
	@DisplayName("cleans the active solution's specs too when its name differs from the baseline's")
	void cleansActiveSolutionName() throws IOException {
		write(cypress.resolve("cy-form/aiSkilltest_empty.greeting.spec.cy.js")); //$NON-NLS-1$
		write(cypress.resolve("cy-form-spec/aiSkilltest_empty.greeting.spec.js")); //$NON-NLS-1$

		GeneratedCypressOutput.clean(workspace, List.of("aiTestSolution", "aiSkilltest_empty")); //$NON-NLS-1$ //$NON-NLS-2$

		assertFalse(Files.exists(cypress.resolve("cy-form/aiSkilltest_empty.greeting.spec.cy.js"))); //$NON-NLS-1$
		assertFalse(Files.exists(cypress.resolve("cy-form-spec/aiSkilltest_empty.greeting.spec.js"))); //$NON-NLS-1$
		assertTrue(Files.exists(cypress.resolve("cy-form/otherSolution.orders.spec.cy.js"))); //$NON-NLS-1$
	}

	@Test
	@DisplayName("generatedFiles lists the solution's specs but not run output or other solutions' specs")
	void generatedFilesListsOnlySpecs() throws IOException {
		List<java.nio.file.Path> files = GeneratedCypressOutput.generatedFiles(workspace, List.of("aiTestSolution")); //$NON-NLS-1$

		assertEquals(List.of(cypress.resolve("cy-form-spec/aiTestSolution.greeting.spec.js"), //$NON-NLS-1$
				cypress.resolve("cy-form/aiTestSolution.greeting.spec.cy.js"), //$NON-NLS-1$
				cypress.resolve("e2e/aiTestSolution/greeting.cy.ts")), files); //$NON-NLS-1$
	}

	@Test
	@DisplayName("describeForJudge quotes each file with its path, truncates a long one, and is empty when there are none")
	void describeForJudgeQuotesFiles() throws IOException {
		Files.writeString(cypress.resolve("cy-form/aiTestSolution.greeting.spec.cy.js"), "cy.get('[data-cy=\"x\"]')"); //$NON-NLS-1$ //$NON-NLS-2$
		Files.writeString(cypress.resolve("e2e/aiTestSolution/greeting.cy.ts"), //$NON-NLS-1$
				"y".repeat(GeneratedCypressOutput.MAX_QUOTED_CHARS + 50)); //$NON-NLS-1$

		String text = GeneratedCypressOutput.describeForJudge(workspace, List.of("aiTestSolution")); //$NON-NLS-1$

		assertTrue(text.contains("jenkins-custom/e2e-test-scripts/cypress/cy-form/aiTestSolution.greeting.spec.cy.js")); //$NON-NLS-1$
		assertTrue(text.contains("cy.get('[data-cy=\"x\"]')")); //$NON-NLS-1$
		assertTrue(text.contains("cypress/e2e/aiTestSolution/greeting.cy.ts` (truncated)")); //$NON-NLS-1$
		assertFalse(text.contains("y".repeat(GeneratedCypressOutput.MAX_QUOTED_CHARS + 1))); //$NON-NLS-1$
		assertFalse(text.contains("otherSolution")); //$NON-NLS-1$
		assertEquals("", GeneratedCypressOutput.describeForJudge(workspace, List.of("nobody"))); //$NON-NLS-1$ //$NON-NLS-2$
	}

	@Test
	@DisplayName("no Cypress folder: nothing removed, no error")
	void noCypressFolder(@TempDir Path emptyWorkspace) throws IOException {
		assertTrue(GeneratedCypressOutput.clean(emptyWorkspace, "aiTestSolution").isEmpty()); //$NON-NLS-1$
	}

	@Test
	@DisplayName("a second clean finds nothing left to remove")
	void idempotent() throws IOException {
		GeneratedCypressOutput.clean(workspace, "aiTestSolution"); //$NON-NLS-1$
		assertTrue(GeneratedCypressOutput.clean(workspace, "aiTestSolution").isEmpty()); //$NON-NLS-1$
	}
}
