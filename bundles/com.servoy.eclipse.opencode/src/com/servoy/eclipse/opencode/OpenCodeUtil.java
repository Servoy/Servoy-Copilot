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

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IPath;

import com.servoy.eclipse.model.ServoyModelFinder;
import com.servoy.eclipse.model.extensions.IServoyModel;
import com.servoy.eclipse.model.nature.ServoyProject;
import com.servoy.eclipse.model.util.ServoyLog;

/**
 * Static utility methods shared by {@link OpenCodeView} and
 * {@link OpencodeFolderCreatorJob}.
 *
 * @author jcompagner
 * @since 2026.06
 */
public class OpenCodeUtil {

	/**
	 * Returns the path to open in opencode for the currently active Servoy
	 * solution project, walking up to the git root if found.
	 *
	 * @return the path string, or {@code null} if no solution is active
	 */
	public static String getActiveProjectPath() {
		IServoyModel model = ServoyModelFinder.getServoyModel();
		if (model == null)
			return null;
		ServoyProject activeProject = model.getActiveProject();
		if (activeProject == null)
			return null;
		IProject eclipseProject = activeProject.getProject();
		if (eclipseProject == null)
			return null;
		java.net.URI uri = eclipseProject.getLocationURI();
		if (uri == null)
			return null;
		try {
			Path projectDir = Paths.get(uri);
			Path gitRoot = findGitRoot(projectDir);
			return gitRoot != null ? gitRoot.toString() : projectDir.toString();
		} catch (Exception e) {
			ServoyLog.logError("OpenCodeUtil: cannot resolve active project path", e); //$NON-NLS-1$
			return null;
		}
	}

	/**
	 * Returns the directory opencode works in: the active solution's directory
	 * (see {@link #getActiveProjectPath()}) when a solution is active, otherwise
	 * the Eclipse workspace root, returned as is (not walked up to a git root).
	 * <p>
	 * Caveats of the workspace-root fallback: the codebase-index plugin may crawl
	 * it and write {@code .opencode/index} there, and no {@code AGENTS.MD} is
	 * written into it nor is the index ignorer run for it.
	 * </p>
	 *
	 * @return the working directory, or {@code null} if even the fallback cannot
	 *         be resolved
	 */
	public static String resolveWorkingDirectory() {
		return resolveWorkingDirectory(OpenCodeUtil::getActiveProjectPath, OpenCodeUtil::fallbackWorkingDirectory);
	}

	static String resolveWorkingDirectory(Supplier<String> activeProjectPath, Supplier<String> fallback) {
		String active = activeProjectPath.get();
		if (active != null && !active.isBlank())
			return active;
		String fb = fallback.get();
		return (fb != null && !fb.isBlank()) ? fb : null;
	}

	static String fallbackWorkingDirectory() {
		try {
			return workspaceRootPath(ResourcesPlugin.getWorkspace().getRoot());
		} catch (IllegalStateException e) {
			ServoyLog.logError("OpenCodeUtil: workspace not available for the fallback working directory", e); //$NON-NLS-1$
			return null;
		}
	}

	static String workspaceRootPath(IWorkspaceRoot root) {
		if (root == null)
			return null;
		IPath location = root.getLocation();
		if (location == null)
			return null;
		String path = location.toOSString();
		return path.isBlank() ? null : path;
	}

	/**
	 * Runs the per-solution setup for the given solution path: updates
	 * {@code AGENTS.MD} in its root and applies the index ignorer. Only to be
	 * called with a solution path, never with the workspace-root fallback.
	 */
	static void applyPerSolutionSetup(String activePath) {
		if (activePath == null)
			return;
		Path root = Path.of(activePath);
		SkillsZipExtractor.updateAgentsMdForProject(root);
		OpencodeIndexIgnorer.apply(root);
	}

	/**
	 * Returns the name of the currently active Servoy solution (the Eclipse
	 * project name, which is the solution name in Servoy).
	 *
	 * @return the solution name, or {@code null} if no solution is active
	 */
	public static String getActiveSolutionName() {
		IServoyModel model = ServoyModelFinder.getServoyModel();
		if (model == null)
			return null;
		ServoyProject activeProject = model.getActiveProject();
		if (activeProject == null)
			return null;
		IProject eclipseProject = activeProject.getProject();
		if (eclipseProject == null)
			return null;
		return normalizeSolutionName(eclipseProject.getName());
	}

	/**
	 * Trims the given project name; a {@code null} or blank name yields {@code null}.
	 */
	public static String normalizeSolutionName(String projectName) {
		if (projectName == null)
			return null;
		String trimmed = projectName.trim();
		return trimmed.isEmpty() ? null : trimmed;
	}

	/**
	 * Returns the Servoy opencode config directory
	 * ({@code ~/.servoy/opencode/}). This is the single source of truth for the
	 * literal; all sites that need the config dir resolve it through this helper.
	 *
	 * @return the config directory path
	 */
	public static Path getServoyOpencodeConfigDir() {
		return Path.of(System.getProperty("user.home"), ".servoy", "opencode"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
	}

	/**
	 * Walks up from {@code dir} looking for a {@code .git} directory.
	 *
	 * @return the git root, or {@code null} if none found
	 */
	public static Path findGitRoot(Path dir) {
		Path current = dir;
		while (current != null) {
			if (Files.isDirectory(current.resolve(".git"))) { //$NON-NLS-1$
				return current;
			}
			current = current.getParent();
		}
		return null;
	}

	/** Private constructor - static utility class. */
	private OpenCodeUtil() {
	}
}
