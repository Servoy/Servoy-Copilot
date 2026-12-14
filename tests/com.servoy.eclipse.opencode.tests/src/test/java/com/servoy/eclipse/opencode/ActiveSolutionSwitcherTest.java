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

package com.servoy.eclipse.opencode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ActiveSolutionSwitcherTest {

	private static final String WORKSPACE = "/workspace";
	private static final String SOLUTION = "/solution";

	private String workingDirectory = WORKSPACE;
	private String activeProjectPath;
	private final List<String> reloads = new ArrayList<>();
	private final List<String> setups = new ArrayList<>();

	private ActiveSolutionSwitcher switcher() {
		return new ActiveSolutionSwitcher(() -> workingDirectory, reloads::add, setups::add, () -> activeProjectPath);
	}

	@Test
	@DisplayName("activating a solution reloads onto it and runs the setup for it")
	void activation() {
		ActiveSolutionSwitcher switcher = switcher();
		switcher.markApplied(WORKSPACE);

		workingDirectory = SOLUTION;
		activeProjectPath = SOLUTION;
		switcher.activeProjectChanged();

		assertEquals(List.of(SOLUTION), reloads);
		assertEquals(List.of(SOLUTION), setups);
	}

	@Test
	@DisplayName("deactivating a solution reloads onto the fallback without running the setup")
	void deactivation() {
		ActiveSolutionSwitcher switcher = switcher();
		switcher.markApplied(SOLUTION);

		workingDirectory = WORKSPACE;
		activeProjectPath = null;
		switcher.activeProjectChanged();

		assertEquals(List.of(WORKSPACE), reloads);
		assertTrue(setups.isEmpty());
	}

	@Test
	@DisplayName("the same directory reported twice reloads only once")
	void sameDirectoryTwice() {
		ActiveSolutionSwitcher switcher = switcher();
		switcher.markApplied(WORKSPACE);
		workingDirectory = SOLUTION;
		activeProjectPath = SOLUTION;

		switcher.activeProjectChanged();
		switcher.activeProjectChanged();

		assertEquals(List.of(SOLUTION), reloads);
		assertEquals(List.of(SOLUTION), setups);
	}

	@Test
	@DisplayName("a directory equal to the marked baseline does not reload")
	void baselineRespected() {
		ActiveSolutionSwitcher switcher = switcher();
		switcher.markApplied(WORKSPACE);

		switcher.activeProjectChanged();

		assertTrue(reloads.isEmpty());
		assertTrue(setups.isEmpty());
	}

	@Test
	@DisplayName("without a baseline the first event reloads")
	void noBaseline() {
		switcher().activeProjectChanged();

		assertEquals(List.of(WORKSPACE), reloads);
	}

	@Test
	@DisplayName("switching back and forth keeps reloading, the setup runs only for solutions")
	void repeatedSwitching() {
		ActiveSolutionSwitcher switcher = switcher();
		switcher.markApplied(WORKSPACE);

		workingDirectory = SOLUTION;
		activeProjectPath = SOLUTION;
		switcher.activeProjectChanged();
		workingDirectory = WORKSPACE;
		activeProjectPath = null;
		switcher.activeProjectChanged();
		workingDirectory = "/other";
		activeProjectPath = "/other";
		switcher.activeProjectChanged();

		assertEquals(Arrays.asList(SOLUTION, WORKSPACE, "/other"), reloads);
		assertEquals(Arrays.asList(SOLUTION, "/other"), setups);
	}

	@Test
	@DisplayName("an unresolvable directory is reloaded once and never runs the setup")
	void nullDirectory() {
		ActiveSolutionSwitcher switcher = switcher();
		switcher.markApplied(WORKSPACE);
		workingDirectory = null;

		switcher.activeProjectChanged();
		switcher.activeProjectChanged();

		assertEquals(Arrays.asList((String) null), reloads);
		assertTrue(setups.isEmpty());
	}

	@Test
	@DisplayName("the fallback directory never triggers the setup")
	void fallbackNoSetup() {
		ActiveSolutionSwitcher switcher = switcher();
		switcher.markApplied(SOLUTION);
		workingDirectory = WORKSPACE;
		activeProjectPath = null;

		switcher.activeProjectChanged();

		assertEquals(List.of(WORKSPACE), reloads);
		assertTrue(setups.isEmpty());
	}
}
