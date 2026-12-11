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
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Saves the global scope files ({@code <solution>/<scope>.js}) of the active
 * solution when a skill-test trial fails (SVY-21659), so a CI failure such as
 * "row 1 display must be Open, but was [Open,open]" can be traced to the code the
 * agent actually wrote. Without this the agent session is deleted and the
 * workspace reset before anyone can look. The copies go to
 * {@code <outputDir>/failed-trials/<baselineId>/trial-<n>/}, which the Jenkins
 * job archives.
 */
final class FailedTrialArtifacts {

	/** Sub-folder of the report output directory that holds the saved files. */
	static final String DIR = "failed-trials"; //$NON-NLS-1$

	/** Suffix of the saved session export; the file is {@code <baselineId>.session-export.json}. */
	static final String TRANSCRIPT_SUFFIX = "session-export.json"; //$NON-NLS-1$

	/** Suffix of the saved last assistant message; the file is {@code <baselineId>.final-answer.md}. */
	static final String FINAL_ANSWER_SUFFIX = "final-answer.md"; //$NON-NLS-1$

	private FailedTrialArtifacts() {
	}

	/**
	 * Copies the root-level {@code .js} files (the global scopes) of
	 * {@code solutionDir} into {@code targetDir}, skipping {@code excludedScopes}
	 * (the injected JSUnit verify scopes, which are the test, not the agent's work).
	 *
	 * @param solutionDir    the solution project folder
	 * @param excludedScopes scope names (case-insensitive, without {@code .js}) to skip
	 * @param targetDir      created if needed
	 * @return the copied file names, sorted
	 * @throws IOException when listing or copying fails
	 */
	static List<String> copyScopes(Path solutionDir, Set<String> excludedScopes, Path targetDir) throws IOException {
		Set<String> excluded = new TreeSet<>();
		for (String s : excludedScopes) {
			excluded.add(s.toLowerCase(Locale.ROOT));
		}
		List<Path> sources = new ArrayList<>();
		try (DirectoryStream<Path> stream = Files.newDirectoryStream(solutionDir, "*.js")) { //$NON-NLS-1$
			for (Path p : stream) {
				String name = p.getFileName().toString();
				String scope = name.substring(0, name.length() - ".js".length()).toLowerCase(Locale.ROOT); //$NON-NLS-1$
				if (Files.isRegularFile(p) && !excluded.contains(scope)) {
					sources.add(p);
				}
			}
		}
		List<String> copied = new ArrayList<>();
		if (sources.isEmpty()) {
			return copied;
		}
		Files.createDirectories(targetDir);
		for (Path p : sources) {
			Files.copy(p, targetDir.resolve(p.getFileName()), StandardCopyOption.REPLACE_EXISTING);
			copied.add(p.getFileName().toString());
		}
		copied.sort(null);
		return copied;
	}

	/**
	 * Writes the agent's session transcript of a failed trial into {@code targetDir}:
	 * {@code <baselineId>.session-export.json} (the full {@code opencode export} shape)
	 * and {@code <baselineId>.final-answer.md} (the agent's last message), so a run
	 * that stopped before building anything (e.g. at a plan or approval gate) can be
	 * read from the CI artifacts after the session is deleted. The baseline id is in
	 * the file names because the Jenkins job page lists artifacts by file name only,
	 * so two failing scenarios would otherwise show identical rows.
	 *
	 * @param targetDir   created if needed
	 * @param baselineId  the baseline id, used as the file name prefix
	 * @param export      the session export, may be {@code null}
	 * @param finalAnswer the agent's last assistant text, may be {@code null}
	 * @return the written file names, sorted
	 * @throws IOException when writing fails
	 */
	static List<String> writeTranscript(Path targetDir, String baselineId, JsonNode export, String finalAnswer)
			throws IOException {
		List<String> written = new ArrayList<>();
		if (export == null && (finalAnswer == null || finalAnswer.isBlank())) {
			return written;
		}
		String prefix = safe(baselineId) + "."; //$NON-NLS-1$
		Files.createDirectories(targetDir);
		if (export != null) {
			Files.writeString(targetDir.resolve(prefix + TRANSCRIPT_SUFFIX),
					new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(export), StandardCharsets.UTF_8);
			written.add(prefix + TRANSCRIPT_SUFFIX);
		}
		if (finalAnswer != null && !finalAnswer.isBlank()) {
			Files.writeString(targetDir.resolve(prefix + FINAL_ANSWER_SUFFIX), finalAnswer, StandardCharsets.UTF_8);
			written.add(prefix + FINAL_ANSWER_SUFFIX);
		}
		written.sort(null);
		return written;
	}

	/**
	 * @param baseline the baseline
	 * @return the scope names its JSUnit verify injects into the solution root
	 */
	static Set<String> injectedVerifyScopes(Baseline baseline) {
		Set<String> scopes = new TreeSet<>();
		if (baseline.hasJsUnitVerify()) {
			for (String rel : baseline.jsUnitVerify().scripts()) {
				String name = new File(rel).getName();
				scopes.add(name.toLowerCase(Locale.ROOT).endsWith(".js") ? name.substring(0, name.length() - 3) : name); //$NON-NLS-1$
			}
		}
		return scopes;
	}

	/**
	 * @param outputDir  the report output directory ({@code -Dservoy.skilltest.outputDir}
	 *                   on CI), or {@code null} for the workspace reports folder
	 * @param baselineId the baseline id
	 * @param trial      the 1-based trial number
	 * @return {@code <outputDir>/failed-trials/<baselineId>/trial-<n>}
	 */
	static Path targetDir(Path outputDir, String baselineId, int trial) {
		Path base = outputDir != null ? outputDir : SkillTestPaths.reportsRoot().toPath();
		return base.resolve(DIR).resolve(safe(baselineId)).resolve("trial-" + trial); //$NON-NLS-1$
	}

	/** @return {@code -Dservoy.skilltest.outputDir}, or {@code null} when unset */
	static Path configuredOutputDir() {
		String out = System.getProperty("servoy.skilltest.outputDir"); //$NON-NLS-1$
		return out != null && !out.isBlank() ? Paths.get(out) : null;
	}

	/** Keeps a baseline id usable as one path segment. */
	static String safe(String id) {
		return id == null || id.isBlank() ? "unknown" : id.replaceAll("[^A-Za-z0-9._-]", "_"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
	}
}
