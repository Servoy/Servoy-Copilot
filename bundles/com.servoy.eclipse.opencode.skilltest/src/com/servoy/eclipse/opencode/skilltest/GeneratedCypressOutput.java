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

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Removes the Cypress output a skill-test run generated under
 * {@code <workspace>/jenkins-custom/e2e-test-scripts/cypress} (SVY-21659).
 * <p>
 * {@code jenkins-custom} is not a project, so the solution setup of a baseline
 * with an {@code empty} source never resets it: a spec or video left by an earlier
 * run stays, and the next run (or the judge) can pick up a spec this run did not
 * write. After each trial of such a baseline the runner calls
 * {@link #clean(Path, String)}, which removes:
 * <ul>
 * <li>{@code e2e/<solution>/} - the specs written for the solution;</li>
 * <li>the {@code <solution>.*} files in {@code cy-form/} and {@code cy-form-spec/};</li>
 * <li>everything in {@code screenshots/}, {@code videos/} and
 * {@code preserved-artifacts/} (run output).</li>
 * </ul>
 * The scaffold ({@code cypress.config.js}, {@code package.json}, {@code tsconfig.json},
 * {@code support/}, ...) and {@code node_modules} are kept, so the next run does
 * not have to install the toolchain again. Symbolic links are deleted, never
 * followed.
 */
final class GeneratedCypressOutput {

	/** The Cypress folder, relative to the workspace root. */
	static final String CYPRESS_DIR = "jenkins-custom/e2e-test-scripts/cypress"; //$NON-NLS-1$

	/** Run-output folders whose whole content is generated. */
	private static final List<String> OUTPUT_DIRS = List.of("screenshots", "videos", "preserved-artifacts"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

	/** Folders holding generated form specs, named {@code <solution>.<form>...}. */
	private static final List<String> FORM_SPEC_DIRS = List.of("cy-form", "cy-form-spec"); //$NON-NLS-1$ //$NON-NLS-2$

	private GeneratedCypressOutput() {
	}

	/**
	 * @param workspaceRoot the workspace root folder
	 * @param solution      the baseline's solution name
	 * @return the removed entries, relative to the Cypress folder (forward slashes),
	 *         in the order they were removed; empty when there was nothing to remove
	 *         or no Cypress folder at all
	 * @throws IOException when listing or deleting fails
	 */
	static List<String> clean(Path workspaceRoot, String solution) throws IOException {
		List<String> removed = new ArrayList<>();
		Path cypress = workspaceRoot.resolve(CYPRESS_DIR);
		if (!Files.isDirectory(cypress, LinkOption.NOFOLLOW_LINKS)) {
			return removed;
		}
		if (solution != null && !solution.isBlank() && isSafeSegment(solution)) {
			deleteEntry(cypress, cypress.resolve("e2e").resolve(solution), removed); //$NON-NLS-1$
			for (String dir : FORM_SPEC_DIRS) {
				for (Path p : children(cypress.resolve(dir))) {
					if (p.getFileName().toString().startsWith(solution + ".")) { //$NON-NLS-1$
						deleteEntry(cypress, p, removed);
					}
				}
			}
		}
		for (String dir : OUTPUT_DIRS) {
			for (Path p : children(cypress.resolve(dir))) {
				deleteEntry(cypress, p, removed);
			}
		}
		return removed;
	}

	/** A solution name used as a path segment: no separators and no {@code .}/{@code ..}. */
	static boolean isSafeSegment(String name) {
		return !name.contains("/") && !name.contains("\\") && !name.equals(".") && !name.equals(".."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
	}

	private static List<Path> children(Path dir) throws IOException {
		List<Path> list = new ArrayList<>();
		if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
			return list;
		}
		try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
			for (Path p : stream) {
				list.add(p);
			}
		}
		list.sort(null);
		return list;
	}

	/** Deletes a file, link or whole folder (depth first, links not followed). */
	private static void deleteEntry(Path cypress, Path entry, List<String> removed) throws IOException {
		if (!Files.exists(entry, LinkOption.NOFOLLOW_LINKS)) {
			return;
		}
		if (Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
			// Files.walk does not follow links by default, so a link inside is deleted itself.
			try (Stream<Path> walk = Files.walk(entry)) {
				for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
					Files.delete(p);
				}
			}
		} else {
			Files.delete(entry);
		}
		removed.add(cypress.relativize(entry).toString().replace('\\', '/'));
	}
}
