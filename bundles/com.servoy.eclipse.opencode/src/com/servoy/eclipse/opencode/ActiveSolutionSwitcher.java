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

import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Decides what to do when the active Servoy solution changes: reload the chat
 * UI when the working directory actually changed and run the per-solution setup
 * when a solution (not the fallback) is now active. Has no SWT or model
 * dependency so it can be unit tested.
 *
 * @since 2026.12
 */
final class ActiveSolutionSwitcher {

	private final Supplier<String> workingDirectory;
	private final Consumer<String> reload;
	private final Consumer<String> setupForSolution;
	private final Supplier<String> activeProjectPath;

	private volatile String lastApplied;

	ActiveSolutionSwitcher(Supplier<String> workingDirectory, Consumer<String> reload,
			Consumer<String> setupForSolution, Supplier<String> activeProjectPath) {
		this.workingDirectory = workingDirectory;
		this.reload = reload;
		this.setupForSolution = setupForSolution;
		this.activeProjectPath = activeProjectPath;
	}

	/** Records the working directory the chat UI is currently showing. */
	void markApplied(String directory) {
		lastApplied = directory;
	}

	/** To be called whenever the active solution was activated or deactivated. */
	void activeProjectChanged() {
		String directory = workingDirectory.get();
		synchronized (this) {
			if (Objects.equals(directory, lastApplied))
				return;
			lastApplied = directory;
		}
		reload.accept(directory);
		String solutionPath = activeProjectPath.get();
		if (solutionPath != null)
			setupForSolution.accept(solutionPath);
	}
}
