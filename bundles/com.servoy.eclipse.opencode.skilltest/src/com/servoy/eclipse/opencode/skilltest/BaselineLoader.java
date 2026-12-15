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
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servoy.eclipse.opencode.skilltest.outcome.OutcomeAssertion;
import com.servoy.eclipse.opencode.skilltest.outcome.OutcomeAssertions;

/**
 * Loads {@link Baseline} fixtures from a baselines root directory. Each
 * baseline lives in its own sub-folder holding a {@code baseline.json} sidecar
 * and the golden {@code export.json}. Only sidecars with {@code active == true}
 * are returned by {@link #loadActive(File)}.
 */
public final class BaselineLoader {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private static final int DEFAULT_MAX_ATTEMPTS = 3;
	private static final int DEFAULT_TIMEOUT_SECONDS = 180;
	/**
	 * Default warmup budget for a JSUnit verify run (seconds). The first JSUnit
	 * launch of a freshly imported solution pays the one-time Titanium/NG client
	 * bundle build (~11s) + SmartClient boot before any test can run; this generous
	 * budget covers that so the per-test {@code timeoutSeconds} is not consumed by
	 * cold-start build time (SVY-21366). The verifier launches with
	 * {@code max(timeoutSeconds, warmupTimeoutSeconds)}.
	 */
	private static final int DEFAULT_WARMUP_TIMEOUT_SECONDS = 300;

	/**
	 * The solution an imported baseline is set up against by default. Written into
	 * the new sidecar's {@code precondition} so an {@code empty} source has a
	 * solution name to create (SVY-21366): without it {@code SolutionSetup} throws
	 * "'empty' source requires 'precondition.solution'".
	 */
	static final String DEFAULT_SOLUTION = "aiTestSolution"; //$NON-NLS-1$

	private BaselineLoader() {
	}

	/**
	 * Loads every {@code active} baseline under {@code baselinesRoot}.
	 *
	 * @param baselinesRoot a directory whose immediate sub-folders each contain a
	 *                      {@code baseline.json} + {@code export.json}
	 * @return the active baselines (never {@code null})
	 */
	public static List<Baseline> loadActive(File baselinesRoot) {
		List<Baseline> all = loadAll(baselinesRoot);
		List<Baseline> active = new ArrayList<>();
		for (Baseline baseline : all) {
			if (baseline.active()) {
				active.add(baseline);
			}
		}
		return active;
	}

	/**
	 * Loads every baseline (active or not) under {@code baselinesRoot}.
	 *
	 * @param baselinesRoot the baselines root directory
	 * @return all parsed baselines (never {@code null})
	 */
	public static List<Baseline> loadAll(File baselinesRoot) {
		List<Baseline> result = new ArrayList<>();
		if (baselinesRoot == null || !baselinesRoot.isDirectory()) {
			return result;
		}
		File[] folders = baselinesRoot.listFiles(File::isDirectory);
		if (folders == null) {
			return result;
		}
		for (File folder : folders) {
			File sidecar = new File(folder, "baseline.json"); //$NON-NLS-1$
			if (!sidecar.isFile()) {
				continue;
			}
			try {
				result.add(load(folder));
			} catch (IOException e) {
				throw new IllegalStateException("Failed to load baseline in " + folder + ": " + e.getMessage(), e); //$NON-NLS-1$ //$NON-NLS-2$
			}
		}
		return result;
	}

	/**
	 * A loaded baseline paired with the folder it was loaded from, needed by
	 * callers (e.g. a UI) that must locate the {@code baseline.json} /
	 * {@code export.json} files again to toggle {@code active}, delete, or
	 * otherwise manage the fixture on disk.
	 *
	 * @param folder   the baseline's folder
	 * @param baseline the parsed baseline
	 */
	public record Entry(File folder, Baseline baseline) {
	}

	/**
	 * Like {@link #loadAll(File)} but also returns each baseline's source folder.
	 *
	 * @param baselinesRoot the baselines root directory
	 * @return all parsed baselines with their folders (never {@code null})
	 */
	public static List<Entry> loadAllEntries(File baselinesRoot) {
		List<Entry> result = new ArrayList<>();
		if (baselinesRoot == null || !baselinesRoot.isDirectory()) {
			return result;
		}
		File[] folders = baselinesRoot.listFiles(File::isDirectory);
		if (folders == null) {
			return result;
		}
		for (File folder : folders) {
			File sidecar = new File(folder, "baseline.json"); //$NON-NLS-1$
			if (!sidecar.isFile()) {
				continue;
			}
			try {
				result.add(new Entry(folder, load(folder)));
			} catch (IOException e) {
				throw new IllegalStateException("Failed to load baseline in " + folder + ": " + e.getMessage(), e); //$NON-NLS-1$ //$NON-NLS-2$
			}
		}
		return result;
	}

	/**
	 * Deletes a baseline by recursively removing its folder (the
	 * {@code baseline.json} + {@code export.json} and anything else under it).
	 *
	 * @param baselineFolder the baseline's folder
	 * @throws IOException if the folder is not a valid baseline folder or cannot be
	 *                     removed
	 */
	public static void deleteBaseline(File baselineFolder) throws IOException {
		if (baselineFolder == null || !baselineFolder.isDirectory()) {
			throw new IOException("not a baseline folder: " + baselineFolder); //$NON-NLS-1$
		}
		if (!new File(baselineFolder, "baseline.json").isFile()) { //$NON-NLS-1$
			throw new IOException("refusing to delete: no baseline.json in " + baselineFolder); //$NON-NLS-1$
		}
		java.nio.file.Path root = baselineFolder.toPath();
		try (java.util.stream.Stream<java.nio.file.Path> walk = Files.walk(root)) {
			walk.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
				try {
					Files.delete(path);
				} catch (IOException e) {
					throw new java.io.UncheckedIOException(e);
				}
			});
		} catch (java.io.UncheckedIOException e) {
			throw new IOException("failed to delete baseline folder " + baselineFolder + ": " //$NON-NLS-1$ //$NON-NLS-2$
					+ e.getCause().getMessage(), e.getCause());
		}
	}

	/**
	 * Flips the {@code active} flag in a baseline's {@code baseline.json} sidecar,
	 * preserving every other field (edits the JSON tree rather than re-serialising
	 * a {@link Baseline}, which would need the golden transcript).
	 *
	 * @param baselineFolder the baseline's folder
	 * @param active         the new {@code active} value
	 * @throws IOException if the sidecar cannot be read or written
	 */
	public static void setActive(File baselineFolder, boolean active) throws IOException {
		File sidecar = new File(baselineFolder, "baseline.json"); //$NON-NLS-1$
		JsonNode root = MAPPER.readTree(sidecar);
		if (!(root instanceof com.fasterxml.jackson.databind.node.ObjectNode obj)) {
			throw new IOException("baseline.json is not a JSON object: " + sidecar); //$NON-NLS-1$
		}
		obj.put("active", active); //$NON-NLS-1$
		ObjectMapper writer = MAPPER.copy().enable(com.fasterxml.jackson.databind.SerializationFeature.INDENT_OUTPUT);
		Files.writeString(sidecar.toPath(), writer.writeValueAsString(obj), StandardCharsets.UTF_8);
	}

	/**
	 * Sets the baseline's {@code maxAttempts} (the number of times the runner
	 * replays the prompt before giving up; it passes as soon as one attempt
	 * matches). Preserves every other sidecar field. Clamped to at least 1.
	 *
	 * @param baselineFolder the baseline's folder
	 * @param maxAttempts    the new attempt count (values below 1 are stored as 1)
	 * @throws IOException if the sidecar cannot be read or written
	 */
	public static void setMaxAttempts(File baselineFolder, int maxAttempts) throws IOException {
		File sidecar = new File(baselineFolder, "baseline.json"); //$NON-NLS-1$
		JsonNode root = MAPPER.readTree(sidecar);
		if (!(root instanceof com.fasterxml.jackson.databind.node.ObjectNode obj)) {
			throw new IOException("baseline.json is not a JSON object: " + sidecar); //$NON-NLS-1$
		}
		obj.put("maxAttempts", Math.max(1, maxAttempts)); //$NON-NLS-1$
		ObjectMapper writer = MAPPER.copy().enable(com.fasterxml.jackson.databind.SerializationFeature.INDENT_OUTPUT);
		Files.writeString(sidecar.toPath(), writer.writeValueAsString(obj), StandardCharsets.UTF_8);
	}
	/**
	 * Writes the WARN-only soft budgets (SVY-21660) into a baseline's sidecar,
	 * replacing whatever {@code budget} block was there. An empty / {@code null}
	 * list removes the block entirely. The array form is always written (a single
	 * budget is still written as a one-element array); the reader still accepts the
	 * legacy single-object form.
	 *
	 * @param baselineFolder the baseline's folder (holds {@code baseline.json})
	 * @param budgets        the budgets to write (may be {@code null}/empty to clear)
	 * @throws IOException if the sidecar cannot be read or written
	 */
	public static void writeBudgets(File baselineFolder, List<Baseline.Budget> budgets) throws IOException {
		File sidecar = new File(baselineFolder, "baseline.json"); //$NON-NLS-1$
		JsonNode root = MAPPER.readTree(sidecar);
		if (!(root instanceof com.fasterxml.jackson.databind.node.ObjectNode obj)) {
			throw new IOException("baseline.json is not a JSON object: " + sidecar); //$NON-NLS-1$
		}
		if (budgets == null || budgets.isEmpty()) {
			obj.remove("budget"); //$NON-NLS-1$
		} else {
			com.fasterxml.jackson.databind.node.ArrayNode arr = obj.putArray("budget"); //$NON-NLS-1$
			for (Baseline.Budget budget : budgets) {
				if (budget == null) {
					continue;
				}
				com.fasterxml.jackson.databind.node.ObjectNode b = arr.addObject();
				b.put("metric", budget.metric()); //$NON-NLS-1$
				if (budget.max() != null) {
					b.put("max", budget.max().intValue()); //$NON-NLS-1$
				}
				if (budget.baselineValue() != null) {
					b.put("baselineValue", budget.baselineValue().intValue()); //$NON-NLS-1$
				}
				if (budget.tolerancePct() != null) {
					b.put("tolerancePct", budget.tolerancePct().intValue()); //$NON-NLS-1$
				}
			}
		}
		ObjectMapper writer = MAPPER.copy().enable(com.fasterxml.jackson.databind.SerializationFeature.INDENT_OUTPUT);
		Files.writeString(sidecar.toPath(), writer.writeValueAsString(obj), StandardCharsets.UTF_8);
	}


	/**
	 * Writes the baseline's JSUnit verification (SVY-21366 §3.4b): sets/replaces
	 * the {@code verify.jsunit} sidecar block and writes the injected test script
	 * into the baseline folder. When {@code verify} is {@code null} the
	 * {@code verify} block is removed (JSUnit verification disabled). Every other
	 * sidecar field is preserved.
	 *
	 * @param baselineFolder the baseline's folder
	 * @param verify         the JSUnit config to persist, or {@code null} to
	 *                       disable
	 * @param scriptName     solution-relative script file name (e.g.
	 *                       {@code scopes/skilltest_verify.js}); ignored when
	 *                       {@code verify} is {@code null}
	 * @param scriptSource   the test script source to store at
	 *                       {@code verify/<scriptName>}; ignored when
	 *                       {@code verify} is {@code null}
	 * @throws IOException if the sidecar or script cannot be written
	 */
	public static void writeJsUnitVerify(File baselineFolder, Baseline.JsUnitVerify verify, String scriptName,
			String scriptSource) throws IOException {
		File sidecar = new File(baselineFolder, "baseline.json"); //$NON-NLS-1$
		JsonNode root = MAPPER.readTree(sidecar);
		if (!(root instanceof com.fasterxml.jackson.databind.node.ObjectNode obj)) {
			throw new IOException("baseline.json is not a JSON object: " + sidecar); //$NON-NLS-1$
		}
		// Only the verify.jsunit key is touched: replacing the whole verify block
		// dropped the baseline's acceptanceCriteria.
		if (verify == null) {
			removeVerifyKey(obj, "jsunit"); //$NON-NLS-1$
		} else {
			com.fasterxml.jackson.databind.node.ObjectNode verifyNode = verifyObject(obj);
			com.fasterxml.jackson.databind.node.ObjectNode jsunit = verifyNode.putObject("jsunit"); //$NON-NLS-1$
			com.fasterxml.jackson.databind.node.ArrayNode scripts = jsunit.putArray("scripts"); //$NON-NLS-1$
			for (String s : verify.scripts()) {
				scripts.add(s);
			}
			com.fasterxml.jackson.databind.node.ArrayNode existingScripts = jsunit.putArray("existingScripts"); //$NON-NLS-1$
			for (String s : verify.existingScripts()) {
				existingScripts.add(s);
			}
			jsunit.put("scope", verify.scope()); //$NON-NLS-1$
			if (verify.method() != null && !verify.method().isBlank()) {
				jsunit.put("method", verify.method()); //$NON-NLS-1$
			} else {
				jsunit.putNull("method"); //$NON-NLS-1$
			}
			jsunit.put("timeoutSeconds", verify.timeoutSeconds()); //$NON-NLS-1$
			jsunit.put("warmupTimeoutSeconds", verify.warmupTimeoutSeconds()); //$NON-NLS-1$
			jsunit.put("required", verify.required()); //$NON-NLS-1$

			// Store the injected test script under the baseline folder at
			// verify/<scriptName>.
			if (scriptName != null && !scriptName.isBlank()) {
				File scriptFile = new File(new File(baselineFolder, "verify"), scriptName); //$NON-NLS-1$
				File parent = scriptFile.getParentFile();
				if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
					throw new IOException("cannot create verify script folder: " + parent); //$NON-NLS-1$
				}
				Files.writeString(scriptFile.toPath(), scriptSource != null ? scriptSource : "", //$NON-NLS-1$
						StandardCharsets.UTF_8);
			}
		}
		ObjectMapper writer = MAPPER.copy().enable(com.fasterxml.jackson.databind.SerializationFeature.INDENT_OUTPUT);
		Files.writeString(sidecar.toPath(), writer.writeValueAsString(obj), StandardCharsets.UTF_8);
	}

	/**
	 * Writes the baseline's acceptance criteria (LLM judge): sets or replaces the
	 * {@code verify.acceptanceCriteria} block. {@code null} or a config without
	 * criteria removes it. The JSUnit block and every other sidecar field are kept.
	 *
	 * @param baselineFolder the baseline's folder
	 * @param acceptance     the criteria to persist, or {@code null} to disable the judge
	 * @throws IOException if the sidecar cannot be read or written
	 */
	public static void writeAcceptanceVerify(File baselineFolder, Baseline.AcceptanceVerify acceptance)
			throws IOException {
		File sidecar = new File(baselineFolder, "baseline.json"); //$NON-NLS-1$
		JsonNode root = MAPPER.readTree(sidecar);
		if (!(root instanceof com.fasterxml.jackson.databind.node.ObjectNode obj)) {
			throw new IOException("baseline.json is not a JSON object: " + sidecar); //$NON-NLS-1$
		}
		if (acceptance == null || !acceptance.hasCriteria()) {
			removeVerifyKey(obj, "acceptanceCriteria"); //$NON-NLS-1$
		} else {
			com.fasterxml.jackson.databind.node.ObjectNode ac = verifyObject(obj).putObject("acceptanceCriteria"); //$NON-NLS-1$
			com.fasterxml.jackson.databind.node.ArrayNode arr = ac.putArray("criteria"); //$NON-NLS-1$
			for (String c : acceptance.criteria()) {
				arr.add(c);
			}
			if (acceptance.judgeModel() != null && !acceptance.judgeModel().isBlank()) {
				ac.put("judgeModel", acceptance.judgeModel()); //$NON-NLS-1$
			} else {
				ac.putNull("judgeModel"); //$NON-NLS-1$
			}
			ac.put("required", acceptance.required()); //$NON-NLS-1$
		}
		ObjectMapper writer = MAPPER.copy().enable(com.fasterxml.jackson.databind.SerializationFeature.INDENT_OUTPUT);
		Files.writeString(sidecar.toPath(), writer.writeValueAsString(obj), StandardCharsets.UTF_8);
	}

	/** The sidecar's {@code verify} object, created when absent or not an object. */
	private static com.fasterxml.jackson.databind.node.ObjectNode verifyObject(
			com.fasterxml.jackson.databind.node.ObjectNode root) {
		JsonNode v = root.get("verify"); //$NON-NLS-1$
		if (v instanceof com.fasterxml.jackson.databind.node.ObjectNode existing) {
			return existing;
		}
		return root.putObject("verify"); //$NON-NLS-1$
	}

	/** Removes one key from {@code verify}, and {@code verify} itself once it is empty. */
	private static void removeVerifyKey(com.fasterxml.jackson.databind.node.ObjectNode root, String key) {
		if (root.get("verify") instanceof com.fasterxml.jackson.databind.node.ObjectNode v) { //$NON-NLS-1$
			v.remove(key);
			if (v.isEmpty()) {
				root.remove("verify"); //$NON-NLS-1$
			}
		}
	}

	/**
	 * Writes the baseline's {@code precondition} block: the solution name and the
	 * source (empty / folder / git) the runner materializes before replay.
	 * Preserves every other sidecar field (and the precondition's own
	 * {@code fixture}/{@code cleanProjects}, which are not edited here).
	 *
	 * @param baselineFolder the baseline's folder
	 * @param solution       the solution name to create/activate (required for
	 *                       {@code empty})
	 * @param source         the initial-state source to persist
	 * @throws IOException if the sidecar cannot be read or written
	 */
	public static void writePrecondition(File baselineFolder, String solution, Baseline.Source source)
			throws IOException {
		File sidecar = new File(baselineFolder, "baseline.json"); //$NON-NLS-1$
		JsonNode root = MAPPER.readTree(sidecar);
		if (!(root instanceof com.fasterxml.jackson.databind.node.ObjectNode obj)) {
			throw new IOException("baseline.json is not a JSON object: " + sidecar); //$NON-NLS-1$
		}
		com.fasterxml.jackson.databind.node.ObjectNode precondition = obj.has("precondition") //$NON-NLS-1$
				&& obj.get("precondition").isObject() //$NON-NLS-1$
						? (com.fasterxml.jackson.databind.node.ObjectNode) obj.get("precondition") //$NON-NLS-1$
						: obj.putObject("precondition"); //$NON-NLS-1$
		if (solution != null && !solution.isBlank()) {
			precondition.put("solution", solution); //$NON-NLS-1$
		} else {
			precondition.remove("solution"); //$NON-NLS-1$
		}
		com.fasterxml.jackson.databind.node.ObjectNode src = precondition.putObject("source"); //$NON-NLS-1$
		Baseline.Source.Type type = source != null ? source.type() : Baseline.Source.Type.EMPTY;
		src.put("type", type.name().toLowerCase()); //$NON-NLS-1$
		if (type != Baseline.Source.Type.EMPTY && source != null) {
			if (source.location() != null && !source.location().isBlank()) {
				src.put("location", source.location()); //$NON-NLS-1$
			}
			if (type == Baseline.Source.Type.GIT && source.ref() != null && !source.ref().isBlank()) {
				src.put("ref", source.ref()); //$NON-NLS-1$
			}
		}
		ObjectMapper writer = MAPPER.copy().enable(com.fasterxml.jackson.databind.SerializationFeature.INDENT_OUTPUT);
		Files.writeString(sidecar.toPath(), writer.writeValueAsString(obj), StandardCharsets.UTF_8);
	}

	/**
	 * Reads the current injected verify-script source for a baseline (the first
	 * declared {@code verify.jsunit.scripts} entry), or {@code null} if there is
	 * none. Used by the view's JSUnit editor to pre-fill the script.
	 *
	 * @param baselineFolder the baseline's folder
	 * @param verify         the parsed JSUnit config (may be {@code null})
	 * @return the script source, or {@code null} if none exists on disk
	 */
	public static String readVerifyScript(File baselineFolder, Baseline.JsUnitVerify verify) {
		if (verify == null || verify.scripts().isEmpty()) {
			return null;
		}
		// Prefer the exact stored path (baseline-relative, e.g.
		// "verify/scopes/foo.js").
		File scriptFile = new File(baselineFolder, verify.scripts().get(0));
		if (!scriptFile.isFile()) {
			// Path drift fallback: the sidecar pointer and the on-disk file can disagree if
			// an
			// earlier edit wrote a different prefix. Rather than return null (which makes
			// the
			// editor silently show the DEFAULT_SCRIPT and overwrite the real one on OK -
			// SVY-21366), locate the actual script under <baseline>/verify by its base
			// name.
			scriptFile = findScriptByName(new File(baselineFolder, "verify"), //$NON-NLS-1$
					new File(verify.scripts().get(0)).getName());
			if (scriptFile == null) {
				return null;
			}
		}
		try {
			return Files.readString(scriptFile.toPath(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			return null;
		}
	}

	/**
	 * Recursively finds a file named {@code fileName} under {@code dir}, or
	 * {@code null}.
	 */
	static File findScriptByName(File dir, String fileName) {
		if (dir == null || !dir.isDirectory() || fileName == null) {
			return null;
		}
		File[] children = dir.listFiles();
		if (children == null) {
			return null;
		}
		for (File c : children) {
			if (c.isFile() && c.getName().equals(fileName)) {
				return c;
			}
		}
		for (File c : children) {
			if (c.isDirectory()) {
				File hit = findScriptByName(c, fileName);
				if (hit != null) {
					return hit;
				}
			}
		}
		return null;
	}

	/**
	 * Loads a single baseline from its folder ({@code baseline.json} +
	 * {@code export.json}).
	 *
	 * @param folder the baseline folder
	 * @return the parsed baseline
	 * @throws IOException if the sidecar or export cannot be read/parsed
	 */
	public static Baseline load(File folder) throws IOException {
		File sidecar = new File(folder, "baseline.json"); //$NON-NLS-1$
		JsonNode root = MAPPER.readTree(sidecar);

		String id = text(root, "id", folder.getName()); //$NON-NLS-1$
		String title = text(root, "title", id); //$NON-NLS-1$
		boolean active = root.path("active").asBoolean(true); //$NON-NLS-1$
		String promptOverride = optText(root, "promptOverride"); //$NON-NLS-1$
		String agent = optText(root, "agent"); //$NON-NLS-1$
		String model = optText(root, "model"); //$NON-NLS-1$
		int maxAttempts = root.path("maxAttempts").asInt(DEFAULT_MAX_ATTEMPTS); //$NON-NLS-1$
		int timeoutSeconds = root.path("timeoutSeconds").asInt(DEFAULT_TIMEOUT_SECONDS); //$NON-NLS-1$

		String solution = null;
		Baseline.Fixture fixture = null;
		Baseline.Source source = null;
		List<String> cleanProjects = List.of();
		List<Baseline.Input> inputs = List.of();
		List<Baseline.SetupSql> setupSql = List.of();
		JsonNode precondition = root.get("precondition"); //$NON-NLS-1$
		if (precondition != null) {
			solution = optText(precondition, "solution"); //$NON-NLS-1$
			fixture = parseFixture(precondition, solution);
			source = parseSource(precondition.get("source")); //$NON-NLS-1$
			cleanProjects = stringArray(precondition.get("cleanProjects")); //$NON-NLS-1$
			inputs = parseInputs(precondition.get("inputs")); //$NON-NLS-1$
			setupSql = parseSetupSql(precondition.get("setupSql")); //$NON-NLS-1$
		}

		Baseline.Compare compare = parseCompare(root.get("compare")); //$NON-NLS-1$
		List<OutcomeAssertion> expected = OutcomeAssertions.parse(root.get("expect")); //$NON-NLS-1$
		Baseline.JsUnitVerify jsUnitVerify = parseJsUnitVerify(root.get("verify")); //$NON-NLS-1$
		Baseline.AcceptanceVerify acceptanceVerify = parseAcceptanceVerify(root.get("verify")); //$NON-NLS-1$
		List<Baseline.Budget> budgets = parseBudgets(root.get("budget")); //$NON-NLS-1$/$NON-NLS-1$

		String exportName = text(root, "export", "export.json"); //$NON-NLS-1$ //$NON-NLS-2$
		SessionTranscript golden = loadExport(new File(folder, exportName));

		return new Baseline(id, title, active, promptOverride, agent, model, maxAttempts, timeoutSeconds, solution,
				source, cleanProjects, inputs, setupSql, fixture, compare, expected, jsUnitVerify, acceptanceVerify,
				budgets, golden);
	}

	/**
	 * Parses the {@code precondition.setupSql} block (SVY-21955): SQL statements
	 * the runner executes before replay. Shape:
	 *
	 * <pre>
	 * "setupSql": [
	 *   { "server": "udm", "sql": "ALTER TABLE companies DROP COLUMN skilltest_bait", "optional": true },
	 *   { "server": "udm", "sql": "ALTER TABLE companies ADD COLUMN skilltest_bait VARCHAR(10)" }
	 * ]
	 * </pre>
	 *
	 * Entries without a {@code server} or {@code sql} are skipped.
	 *
	 * @param node the {@code setupSql} JSON node (may be {@code null})
	 * @return the parsed statements (never {@code null}; empty when none)
	 */
	static List<Baseline.SetupSql> parseSetupSql(JsonNode node) {
		List<Baseline.SetupSql> result = new ArrayList<>();
		if (node == null || !node.isArray()) {
			return result;
		}
		for (JsonNode entry : node) {
			if (entry == null || !entry.isObject()) {
				continue;
			}
			String server = optText(entry, "server"); //$NON-NLS-1$
			String sql = optText(entry, "sql"); //$NON-NLS-1$
			if (server == null || server.isBlank() || sql == null || sql.isBlank()) {
				continue;
			}
			result.add(new Baseline.SetupSql(server.trim(), sql.trim(), entry.path("optional").asBoolean(false))); //$NON-NLS-1$
		}
		return result;
	}

	/**
	 * Parses the optional {@code budget} block (SVY-21660): a WARN-only
	 * per-baseline soft budget, as either a single object or an array of objects
	 * (one per budgeted metric). Shape:
	 *
	 * <pre>
	 * "budget": { "metric": "toolCalls", "max": 25 }
	 * "budget": { "metric": "tokens", "baselineValue": 390111, "tolerancePct": 25 }
	 * "budget": [
	 *   { "metric": "tokens",    "baselineValue": 390111, "tolerancePct": 25 },
	 *   { "metric": "toolCalls", "baselineValue": 9,      "tolerancePct": 100 },
	 *   { "metric": "credits",   "baselineValue": 5,      "tolerancePct": 25 }
	 * ]
	 * </pre>
	 *
	 * @param budgetNode the {@code budget} JSON node (may be {@code null})
	 * @return the parsed budgets (never {@code null}; empty when the block is absent)
	 */
	private static List<Baseline.Budget> parseBudgets(JsonNode budgetNode) {
		if (budgetNode == null || budgetNode.isNull()) {
			return java.util.Collections.emptyList();
		}
		List<Baseline.Budget> budgets = new java.util.ArrayList<>();
		if (budgetNode.isArray()) {
			for (JsonNode entry : budgetNode) {
				Baseline.Budget b = parseBudget(entry);
				if (b != null) {
					budgets.add(b);
				}
			}
		} else {
			Baseline.Budget b = parseBudget(budgetNode);
			if (b != null) {
				budgets.add(b);
			}
		}
		return budgets;
	}

	/**
	 * Parses a single {@code budget} object into a {@link Baseline.Budget}.
	 *
	 * @param budgetNode one budget JSON object (may be {@code null})
	 * @return the parsed budget, or {@code null} when the node is not an object
	 */
	private static Baseline.Budget parseBudget(JsonNode budgetNode) {
		if (budgetNode == null || budgetNode.isNull() || !budgetNode.isObject()) {
			return null;
		}
		String metric = optText(budgetNode, "metric"); //$NON-NLS-1$
		Integer max = budgetNode.has("max") && budgetNode.get("max").isNumber() //$NON-NLS-1$ //$NON-NLS-2$
				? Integer.valueOf(budgetNode.get("max").asInt()) //$NON-NLS-1$
				: null;
		Integer baselineValue = budgetNode.has("baselineValue") && budgetNode.get("baselineValue").isNumber() //$NON-NLS-1$ //$NON-NLS-2$
				? Integer.valueOf(budgetNode.get("baselineValue").asInt()) //$NON-NLS-1$
				: null;
		Integer tolerancePct = budgetNode.has("tolerancePct") && budgetNode.get("tolerancePct").isNumber() //$NON-NLS-1$ //$NON-NLS-2$
				? Integer.valueOf(budgetNode.get("tolerancePct").asInt()) //$NON-NLS-1$
				: null;
		return new Baseline.Budget(metric, max, baselineValue, tolerancePct);
	}

	/**
	 * Parses the {@code precondition.inputs} block: baseline-owned files staged
	 * into the agent's working directory before replay, so a prompt referring to a
	 * file "in this workspace" (e.g. a mockup under {@code specs/}) finds it on any
	 * machine and with any {@code source} kind. Shape:
	 *
	 * <pre>
	 * "inputs": [
	 *   { "from": "inputs/specs/03_order_tabs.html", "to": "specs/03_order_tabs.html" },
	 *   "inputs/specs/legend.html"
	 * ]
	 * </pre>
	 *
	 * <p>
	 * An entry may be an object with {@code from}/{@code to}, or a bare string
	 * (then {@code to} defaults to {@code from} with a leading {@code inputs/}
	 * segment stripped). {@code from} is relative to the baseline folder;
	 * {@code to} is relative to the active solution's project folder.
	 * </p>
	 *
	 * @param inputsNode the {@code inputs} JSON node (may be {@code null})
	 * @return the parsed inputs (never {@code null}; empty when none)
	 */
	private static List<Baseline.Input> parseInputs(JsonNode inputsNode) {
		List<Baseline.Input> result = new ArrayList<>();
		if (inputsNode == null || !inputsNode.isArray()) {
			return result;
		}
		for (JsonNode entry : inputsNode) {
			String from;
			String to;
			if (entry.isObject()) {
				from = optText(entry, "from"); //$NON-NLS-1$
				to = optText(entry, "to"); //$NON-NLS-1$
			} else if (entry.isValueNode() && !entry.isNull()) {
				from = entry.asText();
				to = null;
			} else {
				continue;
			}
			if (from == null || from.isBlank()) {
				continue;
			}
			if (to == null || to.isBlank()) {
				to = stripInputsPrefix(from);
			}
			result.add(new Baseline.Input(from, to));
		}
		return result;
	}

	/**
	 * Drops a leading {@code inputs/} (or {@code inputs\}) segment from a
	 * baseline-relative {@code from} path, so {@code inputs/specs/x.html} maps to a
	 * default destination of {@code specs/x.html} in the agent's working directory.
	 */
	private static String stripInputsPrefix(String path) {
		String normalised = path.replace('\\', '/');
		if (normalised.startsWith("inputs/")) { //$NON-NLS-1$
			return normalised.substring("inputs/".length()); //$NON-NLS-1$
		}
		return normalised;
	}

	/**
	 * Parses the {@code verify.jsunit} block that declares an optional Servoy
	 * JSUnit behavioural verification to run after the skill run + outcome check
	 * (SVY-21366 §3.4b):
	 *
	 * <pre>
	 * "verify": { "jsunit": {
	 *   "scripts": [ "verify/scopes/skilltest_verify.js" ],
	 *   "scope": "skilltest_verify", "method": null,
	 *   "timeoutSeconds": 180, "warmupTimeoutSeconds": 300, "required": true } }
	 * </pre>
	 *
	 * <p>
	 * {@code warmupTimeoutSeconds} is optional (default
	 * {@value #DEFAULT_WARMUP_TIMEOUT_SECONDS}) and covers the one-time NG bundle
	 * build + SmartClient boot a freshly imported solution pays on its first JSUnit
	 * launch, so it is not charged against {@code timeoutSeconds}.
	 * </p>
	 *
	 * @param verifyNode the {@code verify} JSON node (may be {@code null})
	 * @return the parsed verification, or {@code null} when none is declared
	 */
	private static Baseline.JsUnitVerify parseJsUnitVerify(JsonNode verifyNode) {
		if (verifyNode == null || verifyNode.isNull()) {
			return null;
		}
		JsonNode jsunit = verifyNode.get("jsunit"); //$NON-NLS-1$
		if (jsunit == null || jsunit.isNull()) {
			return null;
		}
		List<String> scripts = stringArray(jsunit.get("scripts")); //$NON-NLS-1$
		List<String> existingScripts = stringArray(jsunit.get("existingScripts")); //$NON-NLS-1$
		String scope = optText(jsunit, "scope"); //$NON-NLS-1$
		if (scope == null || scope.isBlank()) {
			scope = "ALL"; //$NON-NLS-1$
		}
		String method = optText(jsunit, "method"); //$NON-NLS-1$
		int timeoutSeconds = jsunit.path("timeoutSeconds").asInt(DEFAULT_TIMEOUT_SECONDS); //$NON-NLS-1$
		int warmupTimeoutSeconds = jsunit.path("warmupTimeoutSeconds").asInt(DEFAULT_WARMUP_TIMEOUT_SECONDS); //$NON-NLS-1$
		boolean required = jsunit.path("required").asBoolean(true); //$NON-NLS-1$
		return new Baseline.JsUnitVerify(scripts, existingScripts, scope, method, timeoutSeconds, warmupTimeoutSeconds,
				required);
	}

	/**
	 * Parses the {@code verify.acceptanceCriteria} block that declares an optional
	 * LLM-judged acceptance check (SVY-21366). Natural-language criteria graded by
	 * a judge in a separate session (its {@code judgeModel} may be the same as the
	 * builder; {@code null} = reuse the builder's model). Shape:
	 *
	 * <pre>
	 * "verify": { "acceptanceCriteria": {
	 *   "criteria": [ "A form named order_tabs exists and is responsive",
	 *                 "A tab panel with 5 tabs in order: Overview, Items, Shipping, Notes, History",
	 *                 "The History tab is disabled" ],
	 *   "judgeModel": "anthropic/claude-sonnet-4-6",
	 *   "required": true
	 * } }
	 * </pre>
	 *
	 * @param verifyNode the {@code verify} JSON node (may be {@code null})
	 * @return the parsed config, or {@code null} when the block is absent or has no
	 *         criteria
	 */
	private static Baseline.AcceptanceVerify parseAcceptanceVerify(JsonNode verifyNode) {
		if (verifyNode == null || verifyNode.isNull()) {
			return null;
		}
		JsonNode node = verifyNode.get("acceptanceCriteria"); //$NON-NLS-1$
		if (node == null || node.isNull()) {
			return null;
		}
		List<String> criteria = stringArray(node.get("criteria")); //$NON-NLS-1$
		if (criteria.isEmpty()) {
			return null;
		}
		String judgeModel = optText(node, "judgeModel"); //$NON-NLS-1$
		boolean required = node.path("required").asBoolean(true); //$NON-NLS-1$
		return new Baseline.AcceptanceVerify(criteria, judgeModel, required);
	}

	/**
	 * Parses the {@code precondition.source} block that declares where the
	 * baseline's initial-state solution(s) come from:
	 *
	 * <pre>
	 * "source": { "type": "git",    "location": "https://...", "ref": "main" }
	 * "source": { "type": "folder", "location": "C:/path/to/solutions" }
	 * "source": { "type": "empty" }
	 * </pre>
	 *
	 * @param sourceNode the {@code source} JSON node (may be {@code null})
	 * @return the parsed source, or {@code null} when none is declared (the runner
	 *         then leaves the workspace as-is)
	 */
	private static Baseline.Source parseSource(JsonNode sourceNode) {
		if (sourceNode == null || sourceNode.isNull()) {
			return null;
		}
		String typeText = optText(sourceNode, "type"); //$NON-NLS-1$
		Baseline.Source.Type type = Baseline.Source.Type.EMPTY;
		if (typeText != null) {
			try {
				type = Baseline.Source.Type.valueOf(typeText.trim().toUpperCase(java.util.Locale.ROOT));
			} catch (IllegalArgumentException ignore) {
				// unknown type -> treat as empty
			}
		}
		String location = optText(sourceNode, "location"); //$NON-NLS-1$
		String ref = optText(sourceNode, "ref"); //$NON-NLS-1$
		return new Baseline.Source(type, location, ref);
	}

	/**
	 * Imports an existing {@code opencode export} JSON file as a new baseline: it
	 * validates the JSON, extracts the prompt, and writes
	 * {@code <baselinesRoot>/<id>/export.json} + a starter {@code baseline.json}
	 * for human review. The picked file is normalised (a leading non-JSON status
	 * line is stripped).
	 *
	 * @param exportFile    the export JSON file the user picked from disk
	 * @param baselinesRoot the baselines root to create the new folder under
	 * @param id            the baseline id / folder name
	 * @param title         an optional title (defaults to {@code id})
	 * @return the created baseline folder
	 * @throws IOException if the export is unreadable/invalid or the target exists
	 */
	public static File importExport(File exportFile, File baselinesRoot, String id, String title) throws IOException {
		return importExport(exportFile, baselinesRoot, id, title, (List<OutcomeAssertion>) null);
	}

	/**
	 * Like {@link #importExport(File, File, String, String)} but also writes the
	 * given expected-outcome assertions into the new {@code baseline.json}'s
	 * {@code expect} block. Used by the import flow after the user has confirmed /
	 * edited the assertions inferred from the export (SVY-21366).
	 *
	 * @param exportFile    the export JSON file the user picked from disk
	 * @param baselinesRoot the baselines root to create the new folder under
	 * @param id            the baseline id / folder name
	 * @param title         an optional title (defaults to {@code id})
	 * @param expected      the confirmed expected outcomes (may be {@code null} /
	 *                      empty)
	 * @return the created baseline folder
	 * @throws IOException if the export is unreadable/invalid or the target exists
	 */
	public static File importExport(File exportFile, File baselinesRoot, String id, String title,
			List<OutcomeAssertion> expected) throws IOException {
		if (exportFile == null || !exportFile.isFile()) {
			throw new IOException("export file not found: " + exportFile); //$NON-NLS-1$
		}
		if (id == null || !id.matches("[A-Za-z0-9._-]+")) { //$NON-NLS-1$
			throw new IOException(
					"invalid baseline id '" + id + "': only letters, digits, '.', '_' and '-' are allowed"); //$NON-NLS-1$ //$NON-NLS-2$
		}
		String raw = Files.readString(exportFile.toPath(), StandardCharsets.UTF_8);
		String normalised = stripLeadingNonJson(raw);
		JsonNode node = MAPPER.readTree(normalised); // throws if invalid JSON
		SessionTranscript transcript = SessionTranscript.fromExport(node);

		File targetFolder = new File(baselinesRoot, id);
		if (targetFolder.exists()) {
			throw new IOException("baseline folder already exists: " + targetFolder); //$NON-NLS-1$
		}
		if (!targetFolder.mkdirs()) {
			throw new IOException("cannot create baseline folder: " + targetFolder); //$NON-NLS-1$
		}
		Files.writeString(new File(targetFolder, "export.json").toPath(), normalised, StandardCharsets.UTF_8); //$NON-NLS-1$
		Files.writeString(new File(targetFolder, "baseline.json").toPath(), //$NON-NLS-1$
				starterSidecar(id, title != null && !title.isBlank() ? title : id, transcript.getPrompt(), expected),
				StandardCharsets.UTF_8);
		return targetFolder;
	}

	/**
	 * Imports an export as a new baseline, writing the full verification plan an AI
	 * baseline-authoring agent proposed and the human confirmed (SVY-21366): the
	 * sidecar's {@code expect.persists} + {@code verify.acceptanceCriteria} +
	 * {@code verify.jsunit}, and - when the plan carries a JSUnit script - the
	 * generated script file under {@code verify/scopes/<name>.js} in the baseline
	 * folder (the solution-relative path the sidecar's
	 * {@code verify.jsunit.scripts} then references, matching what the verifier
	 * injects).
	 *
	 * @param exportFile    the export JSON file the user picked from disk
	 * @param baselinesRoot the baselines root to create the new folder under
	 * @param id            the baseline id / folder name
	 * @param title         an optional title (defaults to {@code id})
	 * @param plan          the confirmed verification plan (never {@code null})
	 * @return the created baseline folder
	 * @throws IOException if the export is unreadable/invalid or the target exists
	 */
	public static File importExport(File exportFile, File baselinesRoot, String id, String title,
			com.servoy.eclipse.opencode.skilltest.outcome.VerificationPlan plan) throws IOException {
		return importExport(exportFile, baselinesRoot, id, title, plan, ImportConfig.defaults());
	}

	/**
	 * Like
	 * {@link #importExport(File, File, String, String, com.servoy.eclipse.opencode.skilltest.outcome.VerificationPlan)}
	 * but also writes the per-baseline run configuration the wizard collected
	 * (starting-solution source, solution name, git/folder location+ref, number of
	 * runs) into the sidecar's {@code precondition} + {@code maxAttempts}, instead
	 * of the hardcoded defaults (SVY-21366).
	 *
	 * @param config the run configuration; {@code null} =
	 *               {@link ImportConfig#defaults()}
	 */
	public static File importExport(File exportFile, File baselinesRoot, String id, String title,
			com.servoy.eclipse.opencode.skilltest.outcome.VerificationPlan plan, ImportConfig config)
			throws IOException {
		if (exportFile == null || !exportFile.isFile()) {
			throw new IOException("export file not found: " + exportFile); //$NON-NLS-1$
		}
		if (id == null || !id.matches("[A-Za-z0-9._-]+")) { //$NON-NLS-1$
			throw new IOException(
					"invalid baseline id '" + id + "': only letters, digits, '.', '_' and '-' are allowed"); //$NON-NLS-1$ //$NON-NLS-2$
		}
		String raw = Files.readString(exportFile.toPath(), StandardCharsets.UTF_8);
		String normalised = stripLeadingNonJson(raw);
		JsonNode node = MAPPER.readTree(normalised); // throws if invalid JSON
		SessionTranscript transcript = SessionTranscript.fromExport(node);

		File targetFolder = new File(baselinesRoot, id);
		if (targetFolder.exists()) {
			throw new IOException("baseline folder already exists: " + targetFolder); //$NON-NLS-1$
		}
		if (!targetFolder.mkdirs()) {
			throw new IOException("cannot create baseline folder: " + targetFolder); //$NON-NLS-1$
		}
		Files.writeString(new File(targetFolder, "export.json").toPath(), normalised, StandardCharsets.UTF_8); //$NON-NLS-1$

		// Write the generated JSUnit script into the baseline folder (if any), so
		// the sidecar's verify.jsunit.scripts can reference its solution-relative path.
		String jsScriptSolutionRelative = null;
		if (plan != null && plan.hasJsUnit()) {
			com.servoy.eclipse.opencode.skilltest.outcome.VerificationPlan.JsUnitPlan js = plan.jsunit();
			String base = sanitizeScriptName(js.scriptName());
			jsScriptSolutionRelative = "scopes/" + base + ".js"; //$NON-NLS-1$ //$NON-NLS-2$
			File scriptFile = new File(targetFolder, "verify/" + jsScriptSolutionRelative); //$NON-NLS-1$
			File parent = scriptFile.getParentFile();
			if (parent != null) {
				parent.mkdirs();
			}
			Files.writeString(scriptFile.toPath(), js.scriptSource(), StandardCharsets.UTF_8);
		}

		Files.writeString(new File(targetFolder, "baseline.json").toPath(), //$NON-NLS-1$
				starterSidecar(id, title != null && !title.isBlank() ? title : id, transcript.getPrompt(), plan,
						jsScriptSolutionRelative, config),
				StandardCharsets.UTF_8);
		return targetFolder;
	}

	/**
	 * The per-baseline run configuration the import wizard collects on its details
	 * page and writes into the new sidecar's {@code precondition} +
	 * {@code maxAttempts} (SVY-21366): the starting-solution source
	 * (empty/git/folder), the solution to create/activate, the git/folder location
	 * and ref, and the number of replay trials. {@code null} defaults to an
	 * {@code empty} source on {@link #DEFAULT_SOLUTION} with
	 * {@link #DEFAULT_MAX_ATTEMPTS} trials.
	 *
	 * @param source      the source kind (never {@code null})
	 * @param solution    the solution project to create/activate (never blank)
	 * @param location    git URL / folder path, or {@code null} for an empty source
	 * @param ref         optional git branch/tag/commit, or {@code null}
	 * @param maxAttempts the number of replay trials (>= 1)
	 */
	public record ImportConfig(Baseline.Source.Type source, String solution, String location, String ref,
			int maxAttempts) {

		/**
		 * @return the default config: empty source, {@link #DEFAULT_SOLUTION},
		 *         {@link #DEFAULT_MAX_ATTEMPTS}.
		 */
		public static ImportConfig defaults() {
			return new ImportConfig(Baseline.Source.Type.EMPTY, DEFAULT_SOLUTION, null, null, DEFAULT_MAX_ATTEMPTS);
		}
	}

	/**
	 * A valid scope/file base name for a generated JSUnit script, defaulting when
	 * blank.
	 */
	private static String sanitizeScriptName(String name) {
		String base = name == null ? "" : name.trim(); //$NON-NLS-1$
		base = base.replaceAll("\\.js$", "").replaceAll("[^A-Za-z0-9_]+", "_"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
		base = base.replaceAll("^_+", "").replaceAll("_+$", ""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
		return base.isEmpty() ? "skilltest_verify" : base; //$NON-NLS-1$
	}

	/**
	 * Overwrites an existing baseline's {@code expect} block with the given
	 * assertions, preserving every other sidecar field. Used by the view's "edit
	 * assertions" action.
	 *
	 * @param baselineFolder the baseline's folder
	 * @param expected       the assertions to persist (may be empty)
	 * @throws IOException if the sidecar cannot be read or written
	 */
	public static void writeExpected(File baselineFolder, List<OutcomeAssertion> expected) throws IOException {
		File sidecar = new File(baselineFolder, "baseline.json"); //$NON-NLS-1$
		JsonNode root = MAPPER.readTree(sidecar);
		if (!(root instanceof com.fasterxml.jackson.databind.node.ObjectNode obj)) {
			throw new IOException("baseline.json is not a JSON object: " + sidecar); //$NON-NLS-1$
		}
		// Preserve all other sidecar fields; only replace the expect block.
		obj.set("expect", OutcomeAssertions.toJson(expected)); //$NON-NLS-1$
		ObjectMapper writer = MAPPER.copy().enable(com.fasterxml.jackson.databind.SerializationFeature.INDENT_OUTPUT);
		Files.writeString(sidecar.toPath(), writer.writeValueAsString(obj), StandardCharsets.UTF_8);
	}

	private static String starterSidecar(String id, String title, String prompt, List<OutcomeAssertion> expected)
			throws IOException {
		ObjectMapper mapper = MAPPER.copy().enable(com.fasterxml.jackson.databind.SerializationFeature.INDENT_OUTPUT);
		com.fasterxml.jackson.databind.node.ObjectNode root = starterSidecarRoot(mapper, id, title, prompt,
				ImportConfig.defaults());
		// Expected outcomes (the authoritative "focus on the outcome" check): write
		// the confirmed/inferred assertions so the runner checks the real persist
		// tree rather than the transcript.
		root.set("expect", OutcomeAssertions.toJson(expected != null ? expected : java.util.List.of())); //$NON-NLS-1$
		return mapper.writeValueAsString(root);
	}

	/**
	 * Builds the starter sidecar for an import whose verification strategy an AI
	 * authoring agent proposed and the human confirmed (SVY-21366): writes
	 * {@code expect.persists} and, when the plan carries them, a {@code verify}
	 * block with {@code acceptanceCriteria} and/or {@code jsunit} (the latter
	 * referencing the already-written script at {@code jsScriptSolutionRelative}).
	 */
	private static String starterSidecar(String id, String title, String prompt,
			com.servoy.eclipse.opencode.skilltest.outcome.VerificationPlan plan, String jsScriptSolutionRelative,
			ImportConfig config) throws IOException {
		ObjectMapper mapper = MAPPER.copy().enable(com.fasterxml.jackson.databind.SerializationFeature.INDENT_OUTPUT);
		com.fasterxml.jackson.databind.node.ObjectNode root = starterSidecarRoot(mapper, id, title, prompt, config);
		List<OutcomeAssertion> persists = plan != null ? plan.persists() : java.util.List.of();
		root.set("expect", OutcomeAssertions.toJson(persists)); //$NON-NLS-1$

		boolean hasAcceptance = plan != null && plan.hasAcceptance();
		boolean hasJsUnit = plan != null && plan.hasJsUnit() && jsScriptSolutionRelative != null;
		if (hasAcceptance || hasJsUnit) {
			com.fasterxml.jackson.databind.node.ObjectNode verify = root.putObject("verify"); //$NON-NLS-1$
			if (hasAcceptance) {
				Baseline.AcceptanceVerify av = plan.acceptance();
				com.fasterxml.jackson.databind.node.ObjectNode ac = verify.putObject("acceptanceCriteria"); //$NON-NLS-1$
				com.fasterxml.jackson.databind.node.ArrayNode arr = ac.putArray("criteria"); //$NON-NLS-1$
				for (String c : av.criteria()) {
					arr.add(c);
				}
				if (av.judgeModel() != null && !av.judgeModel().isBlank()) {
					ac.put("judgeModel", av.judgeModel()); //$NON-NLS-1$
				} else {
					ac.putNull("judgeModel"); //$NON-NLS-1$
				}
				ac.put("required", av.required()); //$NON-NLS-1$
			}
			if (hasJsUnit) {
				com.servoy.eclipse.opencode.skilltest.outcome.VerificationPlan.JsUnitPlan js = plan.jsunit();
				com.fasterxml.jackson.databind.node.ObjectNode ju = verify.putObject("jsunit"); //$NON-NLS-1$
				ju.putArray("scripts").add(jsScriptSolutionRelative); //$NON-NLS-1$
				ju.put("scope", js.scope()); //$NON-NLS-1$
				if (js.method() != null && !js.method().isBlank()) {
					ju.put("method", js.method()); //$NON-NLS-1$
				} else {
					ju.putNull("method"); //$NON-NLS-1$
				}
				ju.put("required", js.required()); //$NON-NLS-1$
			}
		}
		return mapper.writeValueAsString(root);
	}

	/**
	 * The common head of a starter sidecar (id/title/active/export/prompt/agent/
	 * model/maxAttempts/timeout/precondition/compare), shared by both the
	 * persists-only and the full-plan import paths. The caller adds {@code expect}
	 * and (optionally) {@code verify}.
	 */
	private static com.fasterxml.jackson.databind.node.ObjectNode starterSidecarRoot(ObjectMapper mapper, String id,
			String title, String prompt, ImportConfig config) {
		ImportConfig cfg = config != null ? config : ImportConfig.defaults();
		com.fasterxml.jackson.databind.node.ObjectNode root = mapper.createObjectNode();
		root.put("id", id); //$NON-NLS-1$
		root.put("title", title); //$NON-NLS-1$
		root.put("active", true); //$NON-NLS-1$
		root.put("export", "export.json"); //$NON-NLS-1$ //$NON-NLS-2$
		if (prompt != null && !prompt.isBlank()) {
			root.put("promptOverride", prompt); //$NON-NLS-1$
		} else {
			root.putNull("promptOverride"); //$NON-NLS-1$
		}
		root.putNull("agent"); //$NON-NLS-1$
		root.putNull("model"); //$NON-NLS-1$
		root.put("maxAttempts", cfg.maxAttempts() >= 1 ? cfg.maxAttempts() : DEFAULT_MAX_ATTEMPTS); //$NON-NLS-1$
		root.put("timeoutSeconds", DEFAULT_TIMEOUT_SECONDS); //$NON-NLS-1$
		// Precondition: the wizard-chosen starting-solution source + solution name.
		// An 'empty' source must know which solution to create; git/folder also carry
		// the location (and git an optional ref).
		com.fasterxml.jackson.databind.node.ObjectNode precondition = root.putObject("precondition"); //$NON-NLS-1$
		String solution = cfg.solution() != null && !cfg.solution().isBlank() ? cfg.solution() : DEFAULT_SOLUTION;
		precondition.put("solution", solution); //$NON-NLS-1$
		Baseline.Source.Type type = cfg.source() != null ? cfg.source() : Baseline.Source.Type.EMPTY;
		com.fasterxml.jackson.databind.node.ObjectNode sourceNode = precondition.putObject("source"); //$NON-NLS-1$
		sourceNode.put("type", type.name().toLowerCase(java.util.Locale.ROOT)); //$NON-NLS-1$
		if (type != Baseline.Source.Type.EMPTY && cfg.location() != null && !cfg.location().isBlank()) {
			sourceNode.put("location", cfg.location().trim()); //$NON-NLS-1$
		}
		if (type == Baseline.Source.Type.GIT && cfg.ref() != null && !cfg.ref().isBlank()) {
			sourceNode.put("ref", cfg.ref().trim()); //$NON-NLS-1$
		}
		com.fasterxml.jackson.databind.node.ObjectNode compare = root.putObject("compare"); //$NON-NLS-1$
		compare.put("ordered", false); //$NON-NLS-1$
		compare.put("strict", false); //$NON-NLS-1$
		compare.putArray("forbidden"); //$NON-NLS-1$
		compare.putObject("argOverrides"); //$NON-NLS-1$
		return root;
	}

	/**
	 * Parses an {@code export.json} file (tolerating a leading non-JSON status
	 * line) into a {@link SessionTranscript}.
	 *
	 * @param exportFile the golden export file
	 * @return the parsed transcript (empty transcript if the file is absent)
	 * @throws IOException if the file cannot be read or parsed
	 */
	public static SessionTranscript loadExport(File exportFile) throws IOException {
		if (exportFile == null || !exportFile.isFile()) {
			return new SessionTranscript(null, List.of());
		}
		String raw = Files.readString(exportFile.toPath(), StandardCharsets.UTF_8);
		JsonNode node = MAPPER.readTree(stripLeadingNonJson(raw));
		return SessionTranscript.fromExport(node);
	}

	/**
	 * Checks that an export starts with the user's prompt. An export that was cut
	 * off at the front (e.g. a chat-UI export that fetched only the newest page of
	 * messages) starts with an assistant reply, and the importer would then take a
	 * later user message, such as a "go" reply, as the baseline's prompt.
	 *
	 * @param exportRoot the parsed export ({@code { info, messages }})
	 * @return a warning to show the user, or {@code null} when the first message
	 *         with a role is a user message
	 */
	public static String exportStartWarning(JsonNode exportRoot) {

		JsonNode messages = exportRoot != null ? exportRoot.get("messages") : null; //$NON-NLS-1$
		if (messages == null || !messages.isArray() || messages.isEmpty()) {
			return "The export has no messages, so it has no prompt to replay."; //$NON-NLS-1$
		}
		for (JsonNode message : messages) {
			String role = messageRole(message);
			if (role == null || "idle".equalsIgnoreCase(role)) { //$NON-NLS-1$
				continue;
			}
			if ("user".equalsIgnoreCase(role)) { //$NON-NLS-1$
				return null;
			}
			return "The export does not start with a user message (its first message is from the " + role //$NON-NLS-1$
					+ "), so it is probably cut off at the start and the prompt shown may be a later reply. " //$NON-NLS-1$
					+ "Re-export the whole session, or set the prompt by hand."; //$NON-NLS-1$
		}
		return "The export has no user message, so it has no prompt to replay."; //$NON-NLS-1$
	}

	/** The role of an export message across the v1 ({@code role}) and v2 ({@code type}, {@code info}) shapes. */
	private static String messageRole(JsonNode message) {
		JsonNode info = message.get("info"); //$NON-NLS-1$
		for (JsonNode holder : new JsonNode[] { message, info }) {
			if (holder == null) {
				continue;
			}
			for (String key : new String[] { "role", "type" }) { //$NON-NLS-1$ //$NON-NLS-2$
				JsonNode v = holder.get(key);
				if (v != null && v.isTextual() && !v.asText().isBlank()) {
					return v.asText();
				}
			}
		}
		return null;
	}

	/**
	 * Strips a leading non-JSON line if present (opencode #12130: {@code opencode
	 * export} may prefix a status line to stdout, producing invalid JSON).
	 *
	 * @param raw the raw stdout captured from {@code opencode export}
	 * @return a string that starts at the first {@code &#123;} or {@code [}
	 */
	public static String stripLeadingNonJson(String raw) {
		if (raw == null) {
			return "{}"; //$NON-NLS-1$
		}
		String trimmed = raw.stripLeading();
		if (trimmed.startsWith("{") || trimmed.startsWith("[")) { //$NON-NLS-1$ //$NON-NLS-2$
			return trimmed;
		}
		int brace = trimmed.indexOf('{');
		int bracket = trimmed.indexOf('[');
		int start;
		if (brace < 0) {
			start = bracket;
		} else if (bracket < 0) {
			start = brace;
		} else {
			start = Math.min(brace, bracket);
		}
		return start >= 0 ? trimmed.substring(start) : "{}"; //$NON-NLS-1$
	}

	/**
	 * Parses the fixture reset manifest from a {@code precondition} block:
	 * {@code delete} (files to remove) and {@code restore} (tracked files to revert
	 * to git {@code HEAD}). Returns {@code null} when there is nothing to reset, so
	 * the runner skips the setup step entirely.
	 *
	 * @param precondition the {@code precondition} node (non-null)
	 * @param solution     the resolved solution/project name (may be {@code null})
	 * @return the parsed fixture, or {@code null} if empty
	 */
	private static Baseline.Fixture parseFixture(JsonNode precondition, String solution) {
		List<String> delete = stringArray(precondition.get("delete")); //$NON-NLS-1$
		List<String> restore = stringArray(precondition.get("restore")); //$NON-NLS-1$
		if (delete.isEmpty() && restore.isEmpty()) {
			return null;
		}
		return new Baseline.Fixture(solution, delete, restore);
	}

	private static List<String> stringArray(JsonNode node) {
		List<String> result = new ArrayList<>();
		if (node != null && node.isArray()) {
			for (JsonNode entry : node) {
				if (entry != null && entry.isValueNode() && !entry.isNull()) {
					String value = entry.asText();
					if (value != null && !value.isBlank()) {
						result.add(value);
					}
				}
			}
		}
		return result;
	}

	private static Baseline.Compare parseCompare(JsonNode compareNode) {
		if (compareNode == null) {
			return Baseline.Compare.defaults();
		}
		boolean ordered = compareNode.path("ordered").asBoolean(false); //$NON-NLS-1$
		boolean strict = compareNode.path("strict").asBoolean(false); //$NON-NLS-1$

		List<Baseline.ToolRef> forbidden = new ArrayList<>();
		JsonNode forbiddenNode = compareNode.get("forbidden"); //$NON-NLS-1$
		if (forbiddenNode != null && forbiddenNode.isArray()) {
			for (JsonNode entry : forbiddenNode) {
				forbidden.add(new Baseline.ToolRef(optText(entry, "server"), optText(entry, "tool"))); //$NON-NLS-1$ //$NON-NLS-2$
			}
		}

		Map<String, Map<String, ArgMatcher>> argOverrides = new LinkedHashMap<>();
		JsonNode overridesNode = compareNode.get("argOverrides"); //$NON-NLS-1$
		if (overridesNode != null && overridesNode.isObject()) {
			for (Map.Entry<String, JsonNode> toolEntry : overridesNode.properties()) {
				Map<String, ArgMatcher> perArg = new LinkedHashMap<>();
				JsonNode argsNode = toolEntry.getValue();
				if (argsNode.isObject()) {
					for (Map.Entry<String, JsonNode> argEntry : argsNode.properties()) {
						ArgMatcher matcher = parseMatcher(argEntry.getValue());
						if (matcher != null) {
							perArg.put(argEntry.getKey(), matcher);
						}
					}
				}
				argOverrides.put(toolEntry.getKey(), perArg);
			}
		}
		return new Baseline.Compare(ordered, strict, forbidden, argOverrides);
	}

	private static ArgMatcher parseMatcher(JsonNode matcherNode) {
		if (matcherNode == null) {
			return null;
		}
		if (matcherNode.isObject()) {
			if (matcherNode.has("exact")) { //$NON-NLS-1$
				return ArgMatcher.exact(toValue(matcherNode.get("exact"))); //$NON-NLS-1$
			}
			if (matcherNode.has("equals")) { //$NON-NLS-1$
				return ArgMatcher.equalsMatcher(toValue(matcherNode.get("equals"))); //$NON-NLS-1$
			}
			if (matcherNode.has("contains")) { //$NON-NLS-1$
				return ArgMatcher.contains(toValue(matcherNode.get("contains"))); //$NON-NLS-1$
			}
			if (matcherNode.has("containsAll")) { //$NON-NLS-1$
				return ArgMatcher.containsAll(toValue(matcherNode.get("containsAll"))); //$NON-NLS-1$
			}
			if (matcherNode.has("regex")) { //$NON-NLS-1$
				return ArgMatcher.regex(toValue(matcherNode.get("regex"))); //$NON-NLS-1$
			}
			if (matcherNode.has("present")) { //$NON-NLS-1$
				return ArgMatcher.present();
			}
		}
		return ArgMatcher.tolerant(toValue(matcherNode));
	}

	private static Object toValue(JsonNode node) {
		if (node == null || node.isNull()) {
			return null;
		}
		if (node.isTextual()) {
			return node.asText();
		}
		if (node.isBoolean()) {
			return node.asBoolean();
		}
		if (node.isInt() || node.isLong()) {
			return node.asLong();
		}
		if (node.isNumber()) {
			return node.asDouble();
		}
		if (node.isArray()) {
			List<Object> list = new ArrayList<>();
			for (JsonNode child : node) {
				list.add(toValue(child));
			}
			return list;
		}
		return node.asText();
	}

	private static String text(JsonNode node, String field, String fallback) {
		String value = optText(node, field);
		return value != null ? value : fallback;
	}

	private static String optText(JsonNode node, String field) {
		if (node == null) {
			return null;
		}
		JsonNode value = node.get(field);
		return value != null && value.isValueNode() && !value.isNull() ? value.asText() : null;
	}
}
