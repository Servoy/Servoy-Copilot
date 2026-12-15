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

import java.util.Collections;
import java.util.List;
import java.util.Map;

import com.servoy.eclipse.opencode.skilltest.outcome.OutcomeAssertion;

/**
 * A golden-fixture baseline: the {@code baseline.json} sidecar metadata plus
 * the parsed golden {@link SessionTranscript} loaded from its
 * {@code export.json}.
 * <p>
 * The prompt to replay is {@link #promptOverride()} if set, otherwise the
 * prompt extracted from the golden transcript. Compare tuning lives in the
 * nested {@link Compare} record.
 * </p>
 * <p>
 * A baseline may also declare {@link #expected() expected outcomes}
 * ({@code expect.persists} in the sidecar): Servoy persists that must exist in
 * the active solution after the replay. When present, the runner treats these
 * as authoritative and the transcript comparison becomes informational
 * (SVY-21366 "focus on the outcome").
 * </p>
 */
public final class Baseline {

	/**
	 * A tool identity (server + tool) used in {@code forbidden} lists.
	 *
	 * @param server the MCP server name (may be {@code null} to match any server)
	 * @param tool   the tool name
	 */
	public record ToolRef(String server, String tool) {
	}

	/**
	 * Declares where the baseline's initial-state solution(s) come from, so the
	 * runner can return the workspace to a clean, known starting point before each
	 * replay. Parsed from the {@code precondition.source} block of the sidecar.
	 * <ul>
	 * <li>{@code GIT} - clone {@code location} (optionally at {@code ref}) and
	 * import the solution project(s) found in it.</li>
	 * <li>{@code FOLDER} - import the solution project(s) found under the
	 * {@code location} folder on disk.</li>
	 * <li>{@code EMPTY} - create a new empty solution named after the baseline's
	 * {@code solution} (via the MCP {@code createSolution} tool).</li>
	 * </ul>
	 *
	 * @param type     the source kind (never {@code null})
	 * @param location git repo URL or on-disk folder path; {@code null} for
	 *                 {@code EMPTY}
	 * @param ref      optional git branch/tag/commit; {@code null} = default branch
	 */
	public record Source(Type type, String location, String ref) {

		public enum Type {
			GIT, FOLDER, EMPTY
		}

		public Source {
			if (type == null) {
				type = Type.EMPTY;
			}
		}

		/** @return an EMPTY source (create a fresh empty solution). */
		public static Source empty() {
			return new Source(Type.EMPTY, null, null);
		}
	}

	/**
	 * A baseline-owned input file staged into the agent's working directory before
	 * each replay, so a prompt that refers to a file "in this workspace" (e.g. a UI
	 * mockup under {@code specs/}) finds it regardless of the machine or the
	 * {@code source} kind - including {@code empty}, which has no checkout.
	 * <p>
	 * Owned by the <b>baseline</b>, not the solution (the same way the JSUnit
	 * {@link JsUnitVerify#scripts} are): the file lives under the baseline folder
	 * and is copied in at setup time, so nothing is committed into the solution
	 * repo and the input travels with the test.
	 * </p>
	 *
	 * @param from the source path <b>relative to the baseline folder</b> (e.g.
	 *             {@code inputs/specs/03_order_tabs.html}); must stay inside the
	 *             baseline folder
	 * @param to   the destination path <b>relative to the active solution's
	 *             project folder</b> (e.g. {@code specs/03_order_tabs.html} lands
	 *             in {@code <solution>/specs/}); must stay inside that folder.
	 *             When blank, defaults to the
	 *             {@code from} path with its leading {@code inputs/} segment
	 *             stripped.
	 */
	public record Input(String from, String to) {
	}

	/**
	 * One SQL statement the runner executes against a database server before
	 * replay, after the solution is materialized and activated (SVY-21955). It
	 * puts the database in a state a {@code .dbi}/git source cannot express, e.g. a
	 * column that exists only in the database, for a negative test that checks the
	 * agent leaves it alone. Parsed from {@code precondition.setupSql}; run in
	 * order through the {@code servoy-dev/executeSQL} MCP tool.
	 *
	 * @param server   the database server name (e.g. {@code udm})
	 * @param sql      the statement (DDL or DML, no SELECT)
	 * @param optional when {@code true} a failing statement is logged and skipped
	 *                 (e.g. a DROP COLUMN that resets a previous run's state);
	 *                 otherwise a failure fails the setup
	 */
	public record SetupSql(String server, String sql, boolean optional) {
	}

	/**
	 * The workspace fixture to reset before each replay attempt, JUnit
	 * {@code @Before}-style, so every run starts from the same state the golden was
	 * recorded against. Parsed from the {@code precondition} block of the sidecar.
	 * <p>
	 * All paths are relative to the {@code solution} project's root. {@code delete}
	 * paths are removed if present (files the agent creates, e.g.
	 * {@code forms/test1_.frm}); {@code restore} paths are reverted to their
	 * committed git {@code HEAD} content (tracked files the agent modifies, e.g.
	 * {@code solution_settings.obj}).
	 * </p>
	 *
	 * @param solution the Servoy solution/project name whose working tree to reset
	 * @param delete   project-relative paths to delete if present
	 * @param restore  project-relative paths to revert to git {@code HEAD}
	 */
	public record Fixture(String solution, List<String> delete, List<String> restore) {

		public Fixture {
			delete = delete == null ? Collections.emptyList() : List.copyOf(delete);
			restore = restore == null ? Collections.emptyList() : List.copyOf(restore);
		}

		/** @return {@code true} if there is nothing to reset */
		public boolean isEmpty() {
			return delete.isEmpty() && restore.isEmpty();
		}
	}

	/**
	 * Comparison tuning parsed from the {@code compare} block of the sidecar.
	 *
	 * @param ordered      whether tool-call order must match the baseline
	 * @param strict       whether any tool not in the baseline fails the run
	 * @param forbidden    tools that must never be called
	 * @param argOverrides per-tool, per-argument matcher overrides keyed by
	 *                     {@code "server.tool"} (or just {@code "tool"})
	 */
	public record Compare(boolean ordered, boolean strict, List<ToolRef> forbidden,
			Map<String, Map<String, ArgMatcher>> argOverrides) {

		public Compare {
			forbidden = forbidden == null ? Collections.emptyList() : List.copyOf(forbidden);
			argOverrides = argOverrides == null ? Collections.emptyMap() : Map.copyOf(argOverrides);
		}

		public static Compare defaults() {
			return new Compare(false, false, Collections.emptyList(), Collections.emptyMap());
		}
	}

	/**
	 * Optional behavioural verification via Servoy JSUnit, parsed from the
	 * {@code verify.jsunit} block of the sidecar (SVY-21366 §3.4b). The tests are
	 * owned by the <b>baseline</b>, not the solution: {@link #scripts} are copied
	 * from the baseline folder into the active solution after the skill run, then
	 * {@link #scope}/{@link #method} tell {@code JSUnitRunnerService} what to run.
	 *
	 * @param scripts              baseline-relative {@code .js} files to inject
	 *                             into the active solution before running (path
	 *                             each declares is relative to the solution project
	 *                             root, e.g. {@code scopes/skilltest_verify.js});
	 *                             empty = do not inject - either run
	 *                             {@link #existingScripts} or the declared
	 *                             {@link #scope}
	 * @param existingScripts      solution-relative {@code .js} files that ALREADY
	 *                             exist in a non-empty (git/folder) solution and
	 *                             should be run WITHOUT injecting anything (e.g.
	 *                             {@code globals.js}, {@code forms/customers.js}).
	 *                             When non-empty the verifier skips injection and
	 *                             runs each file's scope, aggregating the results.
	 *                             Mutually exclusive with {@link #scripts} in
	 *                             practice; empty = fall back to injection /
	 *                             {@link #scope}
	 * @param scope                the scope/form/{@code ALL}/{@code MODULES}/
	 *                             {@code FORMS} to run
	 * @param method               optional single {@code test_} method to run, else
	 *                             all in {@code scope}
	 * @param timeoutSeconds       JSUnit run timeout for the test execution itself
	 * @param warmupTimeoutSeconds generous timeout that must also cover the
	 *                             first-time Titanium/NG client bundle build and
	 *                             SmartClient boot a freshly imported solution pays
	 *                             on its first JSUnit launch. The verifier runs
	 *                             with
	 *                             {@code max(timeoutSeconds, warmupTimeoutSeconds)}
	 *                             so that cold-start build time is not charged
	 *                             against {@code timeoutSeconds} (SVY-21366). A
	 *                             value {@code <= 0} means "no extra warmup
	 *                             budget".
	 * @param required             if {@code false}, JSUnit failures are reported
	 *                             but do not fail the baseline
	 */
	public record JsUnitVerify(List<String> scripts, List<String> existingScripts, String scope, String method,
			int timeoutSeconds, int warmupTimeoutSeconds, boolean required) {

		public JsUnitVerify {
			scripts = scripts == null ? Collections.emptyList() : List.copyOf(scripts);
			existingScripts = existingScripts == null ? Collections.emptyList() : List.copyOf(existingScripts);
		}

		/**
		 * @return {@code true} when existing solution test files should be run instead
		 *         of injecting.
		 */
		public boolean usesExistingScripts() {
			return existingScripts != null && !existingScripts.isEmpty();
		}

		/**
		 * The timeout the verifier should actually launch with: the larger of the
		 * test-execution timeout and the cold-start warmup budget, so the first run of
		 * a freshly imported solution has room to build the NG bundle + boot the
		 * SmartClient before the tests run.
		 */
		public int effectiveTimeoutSeconds() {
			return Math.max(timeoutSeconds, warmupTimeoutSeconds);
		}
	}

	/**
	 * Optional acceptance-criteria verification graded by an automated LLM judge,
	 * parsed from the {@code verify.acceptanceCriteria} block of the sidecar
	 * (SVY-21366). Natural-language criteria authored by a human at baseline-setup
	 * time; at run time a judge - running in a separate opencode session, which may
	 * use the same model as the builder - reads the built form's source artifacts
	 * (the {@code .frm} JSON, the form and solution {@code .less}/{@code css}, the
	 * form's {@code .js} with its {@code onShow} handler) plus the UI mockup and
	 * decides pass/fail per criterion - the way an SDD review agent signs off,
	 * rather than asserting a frozen persist tree that a valid LLM run reproduces a
	 * different way.
	 *
	 * @param criteria   the natural-language acceptance criteria, each a single
	 *                   must-hold statement (never {@code null})
	 * @param judgeModel the model to grade with (e.g.
	 *                   {@code anthropic/claude-...}); MUST differ from the
	 *                   baseline's builder {@link #model()} so the form's author is
	 *                   not its own judge. {@code null}/blank = let the runner pick
	 *                   a default judge model that is not the builder model
	 * @param required   if {@code false}, a judge FAIL is reported but does not
	 *                   fail the baseline (advisory); default {@code true} (gates)
	 */
	public record AcceptanceVerify(List<String> criteria, String judgeModel, boolean required) {

		public AcceptanceVerify {
			criteria = criteria == null ? Collections.emptyList() : List.copyOf(criteria);
		}

		/** @return {@code true} when there is at least one criterion to grade. */
		public boolean hasCriteria() {
			return !criteria.isEmpty();
		}
	}

	/**
	 * Optional, WARN-only per-baseline soft budget (SVY-21660), parsed from the
	 * {@code budget} block of the sidecar. It flags a cost regression beyond a
	 * configurable threshold as a <b>warning only</b> - it never changes the
	 * PASS/FAIL verdict, the JUnit failure/error counts or a {@code <testcase>}
	 * body. A baseline may declare <b>several</b> budgets (one per metric), parsed
	 * into {@link Baseline#budgets()}. Shape (single object or an array):
	 *
	 * <pre>
	 * "budget": { "metric": "tokens", "baselineValue": 390111, "tolerancePct": 25 }
	 * "budget": [
	 *   { "metric": "tokens",    "baselineValue": 390111, "tolerancePct": 25 },
	 *   { "metric": "toolCalls", "baselineValue": 9,      "tolerancePct": 100 },
	 *   { "metric": "credits",   "baselineValue": 5,      "tolerancePct": 25 }
	 * ]
	 * </pre>
	 *
	 * @param metric        the budgeted metric: {@code "toolCalls"} (default),
	 *                      {@code "tokens"} or {@code "credits"}
	 * @param max           an absolute ceiling, or {@code null} when not set
	 * @param baselineValue a reference value, or {@code null} when not set
	 * @param tolerancePct  the tolerance percentage applied to
	 *                      {@code baselineValue}, or {@code null} when not set
	 */
	public record Budget(String metric, Integer max, Integer baselineValue, Integer tolerancePct) {

		public Budget {
			if (metric == null || metric.isBlank()) {
				metric = "toolCalls"; //$NON-NLS-1$
			}
		}

		/** @return {@code true} when the budget targets token usage. */
		public boolean isTokenMetric() {
			return "tokens".equalsIgnoreCase(metric); //$NON-NLS-1$
		}

		/** @return {@code true} when the budget targets the Kiro credits estimate. */
		public boolean isCreditMetric() {
			return "credits".equalsIgnoreCase(metric); //$NON-NLS-1$
		}
	}

	private final String id;
	private final String title;
	private final boolean active;
	private final String promptOverride;
	private final String agent;
	private final String model;
	private final int maxAttempts;
	private final int timeoutSeconds;
	private final String solution;
	private final Source source;
	private final List<String> cleanProjects;
	private final List<Input> inputs;
	private final List<SetupSql> setupSql;
	private final Fixture fixture;
	private final Compare compare;
	private final List<OutcomeAssertion> expected;
	private final JsUnitVerify jsUnitVerify;
	private final AcceptanceVerify acceptanceVerify;
	private final List<Budget> budgets;;
	private final SessionTranscript goldenTranscript;

	/**
	 * Backwards-compatible constructor (no acceptance-criteria verification), for
	 * the call sites that predate {@link AcceptanceVerify} (SVY-21366); delegates
	 * with {@code acceptanceVerify = null}.
	 */
	public Baseline(String id, String title, boolean active, String promptOverride, String agent, String model,
			int maxAttempts, int timeoutSeconds, String solution, Source source, List<String> cleanProjects,
			List<Input> inputs, Fixture fixture, Compare compare, List<OutcomeAssertion> expected,
			JsUnitVerify jsUnitVerify, SessionTranscript goldenTranscript) {
		this(id, title, active, promptOverride, agent, model, maxAttempts, timeoutSeconds, solution, source,
				cleanProjects, inputs, fixture, compare, expected, jsUnitVerify, null, goldenTranscript);
	}

	/**
	 * Backwards-compatible constructor (no soft budget, SVY-21660), for the call
	 * sites that predate {@link Budget}; delegates with {@code budget = null}.
	 */
	public Baseline(String id, String title, boolean active, String promptOverride, String agent, String model,
			int maxAttempts, int timeoutSeconds, String solution, Source source, List<String> cleanProjects,
			List<Input> inputs, Fixture fixture, Compare compare, List<OutcomeAssertion> expected,
			JsUnitVerify jsUnitVerify, AcceptanceVerify acceptanceVerify, SessionTranscript goldenTranscript) {
		this(id, title, active, promptOverride, agent, model, maxAttempts, timeoutSeconds, solution, source,
				cleanProjects, inputs, fixture, compare, expected, jsUnitVerify, acceptanceVerify,
				Collections.<Budget>emptyList(), goldenTranscript);
	}

	/**
	 * Single-budget constructor (SVY-21660), kept for the call sites and the
	 * persistence round-trip that predate multi-metric budgets; wraps the one
	 * budget (or none) into the budget list.
	 */
	public Baseline(String id, String title, boolean active, String promptOverride, String agent, String model,
			int maxAttempts, int timeoutSeconds, String solution, Source source, List<String> cleanProjects,
			List<Input> inputs, Fixture fixture, Compare compare, List<OutcomeAssertion> expected,
			JsUnitVerify jsUnitVerify, AcceptanceVerify acceptanceVerify, Budget budget,
			SessionTranscript goldenTranscript) {
		this(id, title, active, promptOverride, agent, model, maxAttempts, timeoutSeconds, solution, source,
				cleanProjects, inputs, fixture, compare, expected, jsUnitVerify, acceptanceVerify,
				budget == null ? Collections.emptyList() : List.of(budget), goldenTranscript);
	}

	/**
	 * Full constructor with a <b>list</b> of soft budgets (SVY-21660 multi-metric
	 * expansion): a baseline may budget several metrics at once (tokens, tool-calls
	 * and credits), each evaluated independently and each able to emit its own
	 * WARN-only line.
	 */
	public Baseline(String id, String title, boolean active, String promptOverride, String agent, String model,
			int maxAttempts, int timeoutSeconds, String solution, Source source, List<String> cleanProjects,
			List<Input> inputs, Fixture fixture, Compare compare, List<OutcomeAssertion> expected,
			JsUnitVerify jsUnitVerify, AcceptanceVerify acceptanceVerify, List<Budget> budgets,
			SessionTranscript goldenTranscript) {
		this(id, title, active, promptOverride, agent, model, maxAttempts, timeoutSeconds, solution, source,
				cleanProjects, inputs, Collections.<SetupSql>emptyList(), fixture, compare, expected, jsUnitVerify,
				acceptanceVerify, budgets, goldenTranscript);
	}

	/**
	 * Full constructor including the {@code precondition.setupSql} statements
	 * (SVY-21955).
	 */
	public Baseline(String id, String title, boolean active, String promptOverride, String agent, String model,
			int maxAttempts, int timeoutSeconds, String solution, Source source, List<String> cleanProjects,
			List<Input> inputs, List<SetupSql> setupSql, Fixture fixture, Compare compare,
			List<OutcomeAssertion> expected, JsUnitVerify jsUnitVerify, AcceptanceVerify acceptanceVerify,
			List<Budget> budgets, SessionTranscript goldenTranscript) {
		this.id = id;
		this.title = title;
		this.active = active;
		this.promptOverride = promptOverride;
		this.agent = agent;
		this.model = model;
		this.maxAttempts = maxAttempts;
		this.timeoutSeconds = timeoutSeconds;
		this.solution = solution;
		this.source = source == null ? Source.empty() : source;
		this.cleanProjects = cleanProjects == null ? Collections.emptyList() : List.copyOf(cleanProjects);
		this.inputs = inputs == null ? Collections.emptyList() : List.copyOf(inputs);
		this.setupSql = setupSql == null ? Collections.emptyList() : List.copyOf(setupSql);
		this.fixture = fixture;
		this.compare = compare == null ? Compare.defaults() : compare;
		this.expected = expected == null ? Collections.emptyList() : List.copyOf(expected);
		this.jsUnitVerify = jsUnitVerify;
		this.acceptanceVerify = acceptanceVerify;
		this.budgets = budgets == null ? Collections.emptyList() : List.copyOf(budgets);
		this.goldenTranscript = goldenTranscript;
	}

	public String id() {
		return id;
	}

	public String title() {
		return title;
	}

	public boolean active() {
		return active;
	}

	public String promptOverride() {
		return promptOverride;
	}

	public String agent() {
		return agent;
	}

	public String model() {
		return model;
	}

	public int maxAttempts() {
		return maxAttempts;
	}

	public int timeoutSeconds() {
		return timeoutSeconds;
	}

	public String solution() {
		return solution;
	}

	/**
	 * @return additional project names to clean (delete with content) before setup,
	 *         alongside {@link #solution()} - typically the Servoy resources
	 *         project (e.g. {@code servoy_resources}) and any modules, mirroring
	 *         the integration tests'
	 *         {@code deleteProjects(TEST_SOLUTION, SERVOY_RESOURCES)}. Parsed from
	 *         {@code precondition.cleanProjects}. Never {@code null}.
	 */
	public List<String> cleanProjects() {
		return cleanProjects;
	}

	/**
	 * @return the baseline-owned input files to stage into the agent's working
	 *         directory before each replay (parsed from
	 *         {@code precondition.inputs}). Never {@code null}; empty when the
	 *         baseline declares none.
	 */
	public List<Input> inputs() {
		return inputs;
	}

	/**
	 * @return the SQL statements to run before replay (parsed from
	 *         {@code precondition.setupSql}), in order. Never {@code null}; empty
	 *         when the baseline declares none.
	 */
	public List<SetupSql> setupSql() {
		return setupSql;
	}

	/**
	 * @return where the baseline's initial-state solution(s) come from (never
	 *         {@code null}; defaults to {@link Source#empty()})
	 */
	public Source source() {
		return source;
	}

	/**
	 * @return the workspace fixture to reset before each attempt, or {@code null}
	 *         if the baseline declares none
	 */
	public Fixture fixture() {
		return fixture;
	}

	public Compare compare() {
		return compare;
	}

	/**
	 * @return the expected outcome assertions ({@code expect.persists}); never
	 *         {@code null}. When non-empty the runner checks these against the
	 *         active solution's persist tree and treats them as authoritative.
	 */
	public List<OutcomeAssertion> expected() {
		return expected;
	}

	/**
	 * @return {@code true} if this baseline declares expected outcomes, in which
	 *         case outcome checking is authoritative over transcript comparison
	 */
	public boolean hasExpectedOutcomes() {
		return !expected.isEmpty();
	}

	/**
	 * @return the JSUnit behavioural verification declared by this baseline
	 *         ({@code verify.jsunit}), or {@code null} if none
	 */
	public JsUnitVerify jsUnitVerify() {
		return jsUnitVerify;
	}

	/**
	 * @return {@code true} if this baseline declares a JSUnit verification step to
	 *         run after the skill run + outcome check
	 */
	public boolean hasJsUnitVerify() {
		return jsUnitVerify != null;
	}

	/**
	 * @return the acceptance-criteria verification declared by this baseline
	 *         ({@code verify.acceptanceCriteria}), or {@code null} if none
	 */
	public AcceptanceVerify acceptanceVerify() {
		return acceptanceVerify;
	}

	/**
	 * @return {@code true} if this baseline declares acceptance criteria to be
	 *         graded by the LLM judge after the skill run
	 */
	public boolean hasAcceptanceVerify() {
		return acceptanceVerify != null && acceptanceVerify.hasCriteria();
	}

	/**
	 * @return the soft budgets declared by this baseline (SVY-21660), one per
	 *         budgeted metric; never {@code null}, empty when none are declared
	 */
	public List<Budget> budgets() {
		return budgets;
	}

	/** @return {@code true} if this baseline declares at least one soft budget. */
	public boolean hasBudget() {
		return !budgets.isEmpty();
	}

	public SessionTranscript goldenTranscript() {
		return goldenTranscript;
	}

	/**
	 * @return the prompt to replay: the override if present, else the golden
	 *         transcript's prompt
	 */
	public String effectivePrompt() {
		if (promptOverride != null && !promptOverride.isBlank()) {
			return promptOverride;
		}
		return goldenTranscript != null ? goldenTranscript.getPrompt() : null;
	}
}
