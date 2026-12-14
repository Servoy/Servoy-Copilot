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

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;

import com.servoy.eclipse.model.ServoyModelFinder;
import com.servoy.eclipse.model.extensions.IServoyModel;
import com.servoy.eclipse.model.nature.ServoyProject;

/**
 * Stages a baseline's declared input files into the <b>active solution's project
 * folder</b> before each replay attempt, so a prompt that refers to a file of the
 * solution (e.g. a UI mockup under {@code specs/}) finds it regardless of the
 * machine or the baseline's {@code source} kind - including {@code empty}, which
 * has no checkout to carry such a file (SVY-21366).
 * <p>
 * The destination is the solution folder, not the opencode working directory: on
 * CI the opencode server starts before any solution is active, so its working
 * directory is the opencode install folder, and the workspace-boundary guard
 * blocks the folders above it. The solution folder is inside the Eclipse
 * workspace, which the guard allows and the Servoy MCP tools ({@code findFiles},
 * {@code getProjectLayout}) list, so the agent reaches the file the same way on
 * CI and in the IDE. The project is refreshed after the copy so those tools see
 * the new file.
 * </p>
 * <p>
 * The inputs are owned by the <b>baseline</b>, exactly like the JSUnit verify
 * scripts: each {@link Baseline.Input} names a file under the baseline folder
 * ({@code from}) and a destination relative to the solution folder
 * ({@code to}). Both ends are validated to stay inside their roots (no
 * {@code ../} escape), mirroring {@link WorkspaceFixture}. A missing source file
 * or no active solution throws {@link IOException}: the runner treats that as an
 * invalid test rather than replaying against a prompt whose input is absent.
 * </p>
 */
public final class WorkspaceInputs {

	private final SkillTestRunner.Logger logger;

	/**
	 * @param logger sink for progress messages (may be {@code null})
	 */
	public WorkspaceInputs(SkillTestRunner.Logger logger) {
		this.logger = logger != null ? logger : msg -> {
		};
	}

	/**
	 * Copies each declared input from the baseline folder into the active
	 * solution's project folder, creating parent folders as needed and overwriting
	 * any file left by a previous attempt, then refreshes the project.
	 *
	 * @param inputs         the baseline's declared inputs (ignored when
	 *                       {@code null}/empty)
	 * @param baselineFolder the baseline's on-disk folder (the {@code from} root);
	 *                       required when {@code inputs} is non-empty
	 * @throws IOException if no solution is active, a source file is missing, a
	 *                     path escapes its root, or a copy fails
	 */
	public void stage(List<Baseline.Input> inputs, File baselineFolder) throws IOException {
		if (inputs == null || inputs.isEmpty()) {
			return;
		}
		IProject project = activeSolutionProject();
		IPath location = project != null ? project.getLocation() : null;
		if (location == null) {
			throw new IOException("cannot stage inputs: no active solution project (is a solution active?)"); //$NON-NLS-1$
		}
		stage(inputs, baselineFolder, location.toFile());
		refresh(project);
	}

	/**
	 * Copies each declared input into {@code targetDir}. Package-private so the
	 * copy and the path checks can be unit-tested without a running workspace.
	 *
	 * @param inputs         the baseline's declared inputs (ignored when {@code null}/empty)
	 * @param baselineFolder the baseline's on-disk folder (the {@code from} root)
	 * @param targetDir      the folder the {@code to} paths are relative to
	 * @return the absolute destination files, in input order
	 * @throws IOException if a folder is missing, a source file is missing, a path
	 *                     escapes its root, or a copy fails
	 */
	List<File> stage(List<Baseline.Input> inputs, File baselineFolder, File targetDir) throws IOException {
		if (inputs == null || inputs.isEmpty()) {
			return List.of();
		}
		if (baselineFolder == null || !baselineFolder.isDirectory()) {
			throw new IOException("baseline declares inputs but its folder is not available: " + baselineFolder); //$NON-NLS-1$
		}
		if (targetDir == null || !targetDir.isDirectory()) {
			throw new IOException("cannot stage inputs: target folder does not exist: " + targetDir); //$NON-NLS-1$
		}
		List<File> staged = new java.util.ArrayList<>();
		for (Baseline.Input input : inputs) {
			staged.add(stageOne(input, baselineFolder, targetDir));
		}
		return staged;
	}

	private File stageOne(Baseline.Input input, File baselineFolder, File targetDir) throws IOException {
		File source = new File(baselineFolder, input.from());
		if (!isInside(baselineFolder, source)) {
			throw new IOException("input 'from' path escapes the baseline folder: " + input.from()); //$NON-NLS-1$
		}
		if (!source.isFile()) {
			throw new IOException("input source file not found in baseline: " + input.from()); //$NON-NLS-1$
		}
		File dest = new File(targetDir, input.to());
		if (!isInside(targetDir, dest)) {
			throw new IOException("input 'to' path escapes the solution folder: " + input.to()); //$NON-NLS-1$
		}
		File parent = dest.getParentFile();
		if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
			throw new IOException("cannot create input destination folder: " + parent); //$NON-NLS-1$
		}
		Files.copy(source.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
		// The absolute path: a relative one hid where the file landed (build 110).
		logger.log("[skilltest] staged input " + input.from() + " -> " + dest.getAbsolutePath()); //$NON-NLS-1$ //$NON-NLS-2$
		return dest;
	}

	/**
	 * Refreshes the project so the Eclipse-based MCP tools see the copied files.
	 * Best effort: a failed refresh is logged, since the native file tools still
	 * read the file from disk.
	 */
	private void refresh(IProject project) {
		try {
			project.refreshLocal(IResource.DEPTH_INFINITE, null);
		} catch (CoreException | RuntimeException e) {
			logger.log("[skilltest] could not refresh project '" + project.getName() + "' after staging inputs: " //$NON-NLS-1$ //$NON-NLS-2$
					+ e.getMessage());
		}
	}

	/**
	 * The active solution's Eclipse project. Degrades to {@code null} outside OSGi
	 * or with no active solution so this class does not hard-fail in a plain
	 * unit-test JVM.
	 */
	private static IProject activeSolutionProject() {
		try {
			IServoyModel model = ServoyModelFinder.getServoyModel();
			ServoyProject active = model != null ? model.getActiveProject() : null;
			return active != null ? active.getProject() : null;
		} catch (RuntimeException | LinkageError e) {
			return null;
		}
	}

	private static boolean isInside(File parent, File child) {
		try {
			Path p = parent.getCanonicalFile().toPath();
			Path c = child.getCanonicalFile().toPath();
			return c.startsWith(p);
		} catch (IOException e) {
			return false;
		}
	}
}
