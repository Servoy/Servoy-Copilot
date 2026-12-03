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

package com.servoy.eclipse.opencode.skilltest.outcome;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import com.servoy.eclipse.opencode.skilltest.ArgMatcher;
import com.servoy.j2db.persistence.AbstractBase;
import com.servoy.j2db.persistence.Form;
import com.servoy.j2db.persistence.IPersist;
import com.servoy.j2db.persistence.ISupportChilds;
import com.servoy.j2db.persistence.ISupportName;
import com.servoy.j2db.persistence.Solution;

/**
 * Verifies a baseline's expected outcomes ({@link OutcomeAssertion}s) against
 * the <b>real in-memory Servoy persist tree</b> of the active solution, rather
 * than against the transcript or {@code .frm}/{@code .val} file text
 * (SVY-21366).
 * <p>
 * This is the "focus on the outcome" check: it walks the active
 * {@link Solution}, finds each expected persist by kind + name (+ scope) or, for
 * child components, by kind + property matchers, and asserts the declared
 * property matchers and nested child expectations. Because it inspects the
 * resolved model, it is immune to the model reordering tools, taking a different
 * path (e.g. via a sub-agent), rephrasing prose, or emitting extra exploration
 * calls - only the resulting persists matter.
 * </p>
 * <p>
 * The checker is deliberately generic: persists are matched on
 * {@link AbstractBase#getTypeID()} + {@link ISupportName#getName()} +
 * {@link AbstractBase#getProperty(String)}, and children are walked via
 * {@link ISupportChilds#getAllObjects()}, so any Servoy-characteristic persist
 * an AI creates or modifies (forms, components, fields, value lists, relations,
 * menus, media, global/form methods and variables, calculations, aggregates)
 * can be asserted without a per-type checker.
 * </p>
 * <p>
 * The result is a structured tree ({@link Node}) carrying, for every assertion
 * and every property, the expected and the actual value plus a pass flag - so a
 * UI can render an expandable, per-assertion breakdown even on PASS - alongside
 * a flat {@code diff} string for the console / Markdown report.
 * </p>
 */
public final class PersistOutcomeChecker {

	/** A single expected-vs-actual property check. */
	public record PropCheck(String property, String expected, String actual, boolean pass) {
	}

	/**
	 * A structured result node for one assertion: whether the persist was found,
	 * the per-property checks, and nested child nodes. Mirrors the assertion tree.
	 *
	 * @param label    a human label for the asserted persist (e.g. {@code form
	 *                 'customerDetail'})
	 * @param found    whether a matching persist was located
	 * @param pass     whether this node and all its descendants passed
	 * @param message  a short status line (found / missing / must-not-exist)
	 * @param props    the per-property checks on the matched persist
	 * @param children nested child assertion results
	 */
	public record Node(String label, boolean found, boolean pass, String message, List<PropCheck> props,
			List<Node> children) {
		public Node {
			props = props == null ? Collections.emptyList() : List.copyOf(props);
			children = children == null ? Collections.emptyList() : List.copyOf(children);
		}
	}

	/**
	 * The result of checking all of a baseline's outcome assertions.
	 *
	 * @param match {@code true} if every assertion held
	 * @param diff  a flat human-readable explanation (empty when {@code match})
	 * @param nodes the structured per-assertion results (for an expandable UI)
	 */
	public record Result(boolean match, String diff, List<Node> nodes, boolean staleModelSuspected) {
		public Result {
			nodes = nodes == null ? Collections.emptyList() : List.copyOf(nodes);
		}

		/** A result with no stale-model suspicion. */
		public Result(boolean match, String diff, List<Node> nodes) {
			this(match, diff, nodes, false);
		}
	}

	/**
	 * Set while checking when a missing persist is diagnosed as a model that has not
	 * reloaded the agent's files yet (the file on disk declares it, or no persist of
	 * that kind is loaded at all). The caller then refreshes and checks again
	 * (SVY-21659), instead of failing a run whose files are correct.
	 */
	private boolean staleModelSuspected;

	private final Solution solution;
	private final com.servoy.j2db.FlattenedSolution flattened;

	/**
	 * @param solution the active editing solution to inspect (never {@code null})
	 */
	public PersistOutcomeChecker(Solution solution) {
		this(solution, null);
	}

	/**
	 * SVY-21659: root persists (forms, scope methods, ...) must be resolved against
	 * the editing <b>flattened</b> solution so objects living in modules are found.
	 *
	 * @param solution  the active editing solution (never {@code null})
	 * @param flattened the active project's editing flattened solution, or
	 *                  {@code null} to inspect the active solution's children only
	 */
	public PersistOutcomeChecker(Solution solution, com.servoy.j2db.FlattenedSolution flattened) {
		this.solution = solution;
		this.flattened = flattened;
	}

	/**
	 * Checks every assertion against the active solution.
	 *
	 * @param assertions the expected outcomes (may be empty)
	 * @return the aggregate result: match flag, flat diff, and structured nodes
	 */
	public Result check(List<OutcomeAssertion> assertions) {
		if (solution == null) {
			return new Result(false, "- no active solution to check outcomes against\n", List.of()); //$NON-NLS-1$
		}
		StringBuilder diff = new StringBuilder();
		List<Node> nodes = new ArrayList<>();
		boolean ok = true;
		for (OutcomeAssertion assertion : assertions) {
			Node node = checkOne(assertion, allRootPersists(), diff, "", null); //$NON-NLS-1$
			nodes.add(node);
			ok &= node.pass();
		}
		return new Result(ok, diff.toString(), nodes, !ok && staleModelSuspected);
	}

	/**
	 * Checks one assertion against a candidate pool of persists (root persists at
	 * the top level, a parent's children when recursing), returning a structured
	 * {@link Node} and appending any failures to {@code diff}.
	 *
	 * @param ownerForm the form whose children {@code pool} holds, or {@code null} at the
	 *                  top level and inside a global scope; a missing form variable or
	 *                  method is then diagnosed against {@code forms/<form>.js}, not a
	 *                  global {@code <scope>.js} (SVY-21659)
	 */
	private Node checkOne(OutcomeAssertion assertion, List<IPersist> pool, StringBuilder diff, String indent,
			Form ownerForm) {
		// SVY-21659: a global scope is not a persist of its own (it exists through the
		// scopeName of its methods/variables), so it can never be found by a persist
		// walk. Check it as a scope. An older baseline that recorded a scope as a
		// generic "other" persist with scriptmethod/scriptvariable children is treated
		// the same way when nothing else of that name exists but a scope does.
		if (assertion.kind() == PersistKind.SCOPE || isOtherThatIsAScope(assertion, pool)) {
			return checkScope(assertion, diff, indent);
		}
		IPersist match = findMatch(assertion, pool);

		if (!assertion.exists()) {
			boolean pass = match == null;
			String msg = pass ? "correctly absent" : "exists but should NOT"; //$NON-NLS-1$ //$NON-NLS-2$
			if (!pass) {
				diff.append(indent).append("- ").append(assertion.label()).append(" exists but should NOT\n"); //$NON-NLS-1$ //$NON-NLS-2$
			}
			return new Node(assertion.label(), match != null, pass, msg, List.of(), List.of());
		}

		if (match == null) {
			diff.append(indent).append("- missing expected ").append(assertion.label()).append('\n'); //$NON-NLS-1$
			// SVY-21366: a component/field/label assertion that "goes missing" while JSUnit
			// (which reads the same solution via solutionModel after a 300s warmup) sees the
			// binding is almost always a verify-time readiness race, not a genuine absence.
			// Classify what the candidate pool actually contained and probe the web-component
			// JSON read so a failing run names the cause - no matching-kind persist (model not
			// rebuilt yet), getFlattenedJson null (JSON not loaded yet) or a real matcher
			// mismatch - in BOTH the structured node (so it shows in the results UI, which
			// renders the node, not this diff) and the flat diff (text/CI report).
			if (isLeafElementKind(assertion.kind())) {
				MissingLeafDiag d = diagnoseMissingLeaf(assertion, pool);
				for (String line : d.diffLines()) {
					diff.append(indent).append("  ").append(line).append('\n'); //$NON-NLS-1$
				}
				return new Node(assertion.label(), false, false, d.message(), d.props(), List.of());
			}
			if (assertion.kind() == PersistKind.SCRIPTMETHOD || assertion.kind() == PersistKind.SCRIPTVARIABLE) {
				MissingLeafDiag d = ownerForm != null ? diagnoseMissingFormMember(assertion, pool, ownerForm)
						: diagnoseMissingScopeMember(assertion, pool);
				for (String line : d.diffLines()) {
					diff.append(indent).append("  ").append(line).append('\n'); //$NON-NLS-1$
				}
				return new Node(assertion.label(), false, false, d.message(), d.props(), List.of());
			}
			return new Node(assertion.label(), false, false, "missing", List.of(), List.of()); //$NON-NLS-1$
		}

		boolean ok = true;
		List<PropCheck> propChecks = new ArrayList<>();
		for (Map.Entry<String, ArgMatcher> entry : assertion.props().entrySet()) {
			// A still-unedited inference placeholder (e.g. a component's typeName left
			// at TYPE_NAME_PLACEHOLDER) is inert: skip it so the baseline passes on the
			// real properties (dataProviderID, ...) until the user fills in the type.
			if (isUneditedPlaceholder(entry.getValue())) {
				propChecks.add(new PropCheck(entry.getKey(), describeExpected(entry.getValue()),
						"(placeholder - not checked)", true)); //$NON-NLS-1$
				continue;
			}
			Object actual = readProperty(match, entry.getKey());
			boolean pass = entry.getValue().matches(actual);
			propChecks.add(new PropCheck(entry.getKey(), describeExpected(entry.getValue()), asString(actual), pass));
			if (!pass) {
				ok = false;
				diff.append(indent).append("- ").append(assertion.label()).append(" property '") //$NON-NLS-1$ //$NON-NLS-2$
						.append(entry.getKey()).append("' expected ").append(describeExpected(entry.getValue())) //$NON-NLS-1$
						.append(" but was ").append(asString(actual)).append('\n'); //$NON-NLS-1$
			}
		}

		List<Node> childNodes = new ArrayList<>();
		if (!assertion.children().isEmpty()) {
			for (OutcomeAssertion child : assertion.children()) {
				// On a responsive form the form's immediate children are layout
				// containers (rows/columns), and the real components live nested
				// several container levels below. Matching only the direct children
				// would report every component "missing" (SVY-21366). So for a child
				// that targets a leaf element (component/field/label), search the whole
				// descendant subtree, descending THROUGH layout containers; for a child
				// that is itself a container (or any other kind), keep the direct-child
				// pool so nesting structure can still be asserted explicitly.
				List<IPersist> childPool = isLeafElementKind(child.kind()) ? descendantsOf(match)
						: childrenOf(match);
				Node childNode = checkOne(child, childPool, diff, indent + "  ", //$NON-NLS-1$
						match instanceof Form form ? form : null);
				childNodes.add(childNode);
				ok &= childNode.pass();
			}
		}

		// Optional structural (items-tree) match: serialize the matched persist to
		// its .frm JSON, normalize both sides, and compare order-independently with
		// matcher-aware leaves (SVY-21366).
		if (assertion.structure() != null) {
			Node structureNode = checkStructure(assertion, match, diff, indent);
			childNodes.add(structureNode);
			ok &= structureNode.pass();
		}

		// Optional form .less contract (form assertions only): existence, every
		// referenced class defined, SVG icon masks, colours.
		if (assertion.less() != null && match instanceof Form form) {
			Node lessNode = checkLess(assertion, form, diff, indent);
			childNodes.add(lessNode);
			ok &= lessNode.pass();
		}

		return new Node(assertion.label(), true, ok, "found", propChecks, childNodes); //$NON-NLS-1$
	}

	/**
	 * The diagnosis of a leaf-element assertion that matched nothing: a short
	 * classifying {@code message} (shown in the results UI, which renders the
	 * {@link Node}'s message), the per-candidate probe rows as {@link PropCheck}s
	 * (also UI-rendered), and the same information as plain {@code diffLines} for
	 * the text / CI report.
	 */
	private record MissingLeafDiag(String message, List<PropCheck> props, List<String> diffLines) {
	}

	/**
	 * Diagnoses a leaf-element assertion ({@code component}/{@code field}/
	 * {@code label}) that matched nothing (SVY-21366), so a <em>failing</em> run
	 * names the cause rather than leaving "missing expected ..." unexplained. It
	 * classifies the three mechanisms that make the persist-tree check disagree
	 * with the JSUnit check (which reads the same solution via {@code solutionModel}
	 * after a 300s warmup):
	 * <ul>
	 * <li><b>stale / not-yet-rebuilt model</b> - the pool has <b>no</b> persist of
	 * the asserted kind (e.g. a form with zero web components), so the refreshed
	 * .frm has not been rebuilt into the editing solution yet;</li>
	 * <li><b>JSON not populated yet</b> - a matching-kind web component is present
	 * but its {@code getFlattenedJson()} is {@code null} (the component JSON has not
	 * loaded at verify time);</li>
	 * <li><b>matcher mismatch</b> - the value is present (e.g. {@code dataProviderID}
	 * reads back fine) but differs from what the assertion expected.</li>
	 * </ul>
	 * Purely informational: it only reads, swallows every error, and its result is
	 * carried by a failing {@link Node} that is already failing - so it can never
	 * change the pass/fail outcome.
	 */
	private MissingLeafDiag diagnoseMissingLeaf(OutcomeAssertion assertion, List<IPersist> pool) {
		List<PropCheck> props = new ArrayList<>();
		List<String> diffLines = new ArrayList<>();
		String message;
		try {
			List<IPersist> sameKind = new ArrayList<>();
			for (IPersist p : pool) {
				if (kindMatches(assertion.kind(), p)) {
					sameKind.add(p);
				}
			}
			diffLines.add("(diag) scanned " + pool.size() + " candidate(s), " + sameKind.size() + " of kind " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
					+ assertion.displayKind());
			if (sameKind.isEmpty()) {
				// No persist of the expected kind at all -> the refreshed form is not
				// rebuilt into the editing model yet (the stale-model readiness race).
				staleModelSuspected = true;
				message = "missing: no " + assertion.displayKind() //$NON-NLS-1$
						+ " persist in the pool (editing model not rebuilt from disk yet?)"; //$NON-NLS-1$
				diffLines.add("(diag) -> " + message); //$NON-NLS-1$
				return new MissingLeafDiag(message, props, diffLines);
			}
			// At least one same-kind candidate exists but none matched all props.
			// Probe the first same-kind candidate the same way propsMatch reads it, so
			// a present-but-different value (matcher mismatch) is told apart from a
			// null read (JSON-not-populated race). Show the probe as UI prop rows.
			IPersist probe = sameKind.get(0);
			String jsonState = flattenedJsonState(probe);
			boolean anyNull = false;
			for (Map.Entry<String, ArgMatcher> e : assertion.props().entrySet()) {
				Object actual = readProperty(probe, e.getKey());
				anyNull |= actual == null;
				props.add(new PropCheck(e.getKey(), describeExpected(e.getValue()),
						actual == null ? "(null)" : asString(actual), e.getValue().matches(actual))); //$NON-NLS-1$
				diffLines.add("(diag) closest " + asString(readProperty(probe, "typeName")) + " " + e.getKey() + "=" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
						+ (actual == null ? "(null)" : asString(actual)) //$NON-NLS-1$
						+ (e.getValue().matches(actual) ? " (matches)" : " (no match)")); //$NON-NLS-1$ //$NON-NLS-2$
			}
			diffLines.add("(diag) closest candidate flattenedJson=" + jsonState); //$NON-NLS-1$
			if (anyNull && "null".equals(jsonState)) { //$NON-NLS-1$
				message = "missing: " + assertion.displayKind() //$NON-NLS-1$
						+ " present but its component JSON is null (not loaded at verify time?)"; //$NON-NLS-1$
			} else if (anyNull) {
				message = "missing: " + assertion.displayKind() //$NON-NLS-1$
						+ " present, flattenedJson " + jsonState + ", but a required property read back null"; //$NON-NLS-1$ //$NON-NLS-2$
			} else {
				message = "missing: " + assertion.displayKind() //$NON-NLS-1$
						+ " present with the properties, but a value differs (matcher mismatch)"; //$NON-NLS-1$
			}
			diffLines.add("(diag) -> " + message); //$NON-NLS-1$
		} catch (RuntimeException ex) {
			message = "missing (diagnostic failed: " + ex + ")"; //$NON-NLS-1$ //$NON-NLS-2$
			diffLines.add("(diag) dump failed: " + ex); //$NON-NLS-1$
		}
		return new MissingLeafDiag(message, props, diffLines);
	}

	/**
	 * @return {@code true} for a legacy {@code "other"} assertion that really means a
	 *         global scope: it is named, has at least one child, every child is a
	 *         {@code scriptmethod}/{@code scriptvariable}, and no root persist carries
	 *         that name (so a real "other" persist match is never shadowed).
	 */
	private boolean isOtherThatIsAScope(OutcomeAssertion assertion, List<IPersist> pool) {
		if (assertion.kind() != PersistKind.OTHER || assertion.name() == null || assertion.children().isEmpty()) {
			return false;
		}
		for (OutcomeAssertion child : assertion.children()) {
			if (child.kind() != PersistKind.SCRIPTMETHOD && child.kind() != PersistKind.SCRIPTVARIABLE) {
				return false;
			}
		}
		for (IPersist p : pool) {
			String n = nameOf(p);
			if (n != null && n.equalsIgnoreCase(assertion.name())) {
				return false;
			}
		}
		return true;
	}

	/**
	 * @return the global scope names of the active solution (and, when a flattened
	 *         solution is available, its modules), compared case-sensitively by Servoy
	 */
	private java.util.Collection<String> scopeNames() {
		java.util.Set<String> names = new java.util.LinkedHashSet<>();
		try {
			if (flattened != null) {
				names.addAll(flattened.getScopeNames());
			}
		} catch (RuntimeException ignore) {
			// fall back to the solution's own scope names below
		}
		if (solution != null) {
			names.addAll(solution.getScopeNames());
		}
		return names;
	}

	/**
	 * Checks a global-scope assertion (SVY-21659): the scope exists (it is one of the
	 * solution's scope names), and each child method/variable is resolved within it -
	 * a child without its own {@code scope} inherits the parent scope's name.
	 */
	private Node checkScope(OutcomeAssertion assertion, StringBuilder diff, String indent) {
		String scopeName = assertion.name();
		String label = "scope '" + scopeName + "'"; //$NON-NLS-1$ //$NON-NLS-2$
		java.util.Collection<String> scopes = scopeNames();
		boolean found = scopeName != null && scopes.contains(scopeName);

		if (!assertion.exists()) {
			if (found) {
				diff.append(indent).append("- ").append(label).append(" exists but should NOT\n"); //$NON-NLS-1$ //$NON-NLS-2$
			}
			return new Node(label, found, !found, found ? "exists but should NOT" : "correctly absent", //$NON-NLS-1$ //$NON-NLS-2$
					List.of(), List.of());
		}
		if (!found) {
			diff.append(indent).append("- missing expected ").append(label).append('\n'); //$NON-NLS-1$
			return new Node(label, false, false, "missing (solution scopes: " + scopes + ")", //$NON-NLS-1$ //$NON-NLS-2$
					List.of(new PropCheck("scope", scopeName, scopes.toString(), false)), List.of()); //$NON-NLS-1$
		}

		boolean ok = true;
		List<Node> childNodes = new ArrayList<>();
		List<IPersist> roots = allRootPersists();
		for (OutcomeAssertion child : assertion.children()) {
			OutcomeAssertion scoped = child.scope() == null || child.scope().isBlank()
					? new OutcomeAssertion(child.kind(), child.name(), scopeName, child.exists(), child.props(),
							child.children(), child.structure(), child.less())
					: child;
			Node childNode = checkOne(scoped, roots, diff, indent + "  ", null); //$NON-NLS-1$
			childNodes.add(childNode);
			ok &= childNode.pass();
		}
		return new Node(label, true, ok, "found", List.of(), childNodes); //$NON-NLS-1$
	}

	/**
	 * Diagnoses a missing scope method/variable (SVY-21659), so a failing run says
	 * WHY rather than just "missing". It reports: same-name persists of that kind in
	 * the pool and the scope each one carries (a scope mismatch), the members the
	 * pool holds for the asserted scope, what the flattened solution resolves for
	 * {@code scope.name}, and whether {@code <scope>.js} exists on disk in the
	 * active solution project. A scope file on disk that holds the member while the
	 * editing model has nothing is a model-not-yet-reloaded race, not a real absence.
	 * Purely informational: reads only and swallows every error.
	 */
	private MissingLeafDiag diagnoseMissingScopeMember(OutcomeAssertion assertion, List<IPersist> pool) {
		List<PropCheck> props = new ArrayList<>();
		List<String> diffLines = new ArrayList<>();
		String message;
		try {
			List<String> sameName = new ArrayList<>();
			List<String> inScope = new ArrayList<>();
			for (IPersist p : pool) {
				if (!kindMatches(assertion.kind(), p)) {
					continue;
				}
				String scope = p instanceof com.servoy.j2db.persistence.ISupportScope s ? s.getScopeName() : null;
				String name = nameOf(p);
				if (assertion.name() != null && name != null && name.equalsIgnoreCase(assertion.name())) {
					sameName.add(scope + "." + name); //$NON-NLS-1$
				}
				if (assertion.scope() != null && assertion.scope().equalsIgnoreCase(scope)) {
					inScope.add(name);
				}
			}
			diffLines.add("(diag) scanned " + pool.size() + " root persist(s); same-name " + assertion.displayKind() //$NON-NLS-1$ //$NON-NLS-2$
					+ "(s): " + sameName + "; members of scope '" + assertion.scope() + "': " + inScope); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			props.add(new PropCheck("same-name in model", assertion.scope() + "." + assertion.name(), //$NON-NLS-1$ //$NON-NLS-2$
					sameName.isEmpty() ? "(none)" : sameName.toString(), false)); //$NON-NLS-1$

			String flattenedHit = "(no flattened solution)"; //$NON-NLS-1$
			if (flattened != null && assertion.name() != null) {
				Object hit = assertion.kind() == PersistKind.SCRIPTMETHOD
						? flattened.getScriptMethod(assertion.scope(), assertion.name())
						: flattened.getScriptVariable(assertion.scope(), assertion.name());
				flattenedHit = hit != null ? "found" : "not found"; //$NON-NLS-1$ //$NON-NLS-2$
			}
			diffLines.add("(diag) flattened solution lookup: " + flattenedHit); //$NON-NLS-1$
			props.add(new PropCheck("flattened lookup", "found", flattenedHit, "found".equals(flattenedHit))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

			String onDisk = scopeFileState(assertion);
			diffLines.add("(diag) scope file on disk: " + onDisk); //$NON-NLS-1$
			props.add(new PropCheck("scope file on disk", "present, contains member", onDisk, //$NON-NLS-1$ //$NON-NLS-2$
					onDisk.startsWith("present, contains"))); //$NON-NLS-1$

			if (!sameName.isEmpty()) {
				message = "missing: a same-name " + assertion.displayKind() + " exists in another scope " + sameName; //$NON-NLS-1$ //$NON-NLS-2$
			} else if (onDisk.startsWith("present, contains")) { //$NON-NLS-1$
				staleModelSuspected = true;
				message = "missing from the editing model, but " + assertion.scope() //$NON-NLS-1$
						+ ".js on disk contains it (model not reloaded from disk yet?)"; //$NON-NLS-1$
			} else {
				message = "missing: not in the model and not in " + assertion.scope() + ".js on disk"; //$NON-NLS-1$ //$NON-NLS-2$
			}
			diffLines.add("(diag) -> " + message); //$NON-NLS-1$
		} catch (RuntimeException ex) {
			message = "missing (diagnostic failed: " + ex + ")"; //$NON-NLS-1$ //$NON-NLS-2$
			diffLines.add("(diag) dump failed: " + ex); //$NON-NLS-1$
		}
		return new MissingLeafDiag(message, props, diffLines);
	}

	/**
	 * Diagnoses a missing form variable or form method (SVY-21659): one asserted as a
	 * child of a form lives in {@code forms/<form>.js}, not in a global scope, so the
	 * global-scope diagnostic would read the meaningless {@code null.js}. Reports the
	 * members of that kind the form holds in the editing model and whether
	 * {@code forms/<form>.js} on disk declares the member; a file that declares it while
	 * the model has nothing is a model-not-yet-reloaded race. Reads only, never throws.
	 */
	private MissingLeafDiag diagnoseMissingFormMember(OutcomeAssertion assertion, List<IPersist> pool, Form form) {
		List<PropCheck> props = new ArrayList<>();
		List<String> diffLines = new ArrayList<>();
		String message;
		try {
			String formName = form.getName();
			List<String> members = new ArrayList<>();
			for (IPersist p : pool) {
				if (kindMatches(assertion.kind(), p)) {
					members.add(nameOf(p));
				}
			}
			String wanted = assertion.name() != null ? assertion.name() : "(any)"; //$NON-NLS-1$
			diffLines.add("(diag) " + assertion.displayKind() + "(s) of form '" + formName + "' in the editing model: " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
					+ members);
			props.add(new PropCheck("in form '" + formName + "' (model)", wanted, //$NON-NLS-1$ //$NON-NLS-2$
					members.isEmpty() ? "(none)" : members.toString(), false)); //$NON-NLS-1$
			String onDisk = formFileState(form, assertion);
			diffLines.add("(diag) form file on disk: " + onDisk); //$NON-NLS-1$
			props.add(new PropCheck("form file on disk", FORM_FILE_DECLARES, onDisk, onDisk.startsWith(FORM_FILE_DECLARES))); //$NON-NLS-1$
			if (onDisk.startsWith(FORM_FILE_DECLARES)) {
				staleModelSuspected = true;
			}
			message = formMemberMessage(formName, onDisk);
			diffLines.add("(diag) -> " + message); //$NON-NLS-1$
		} catch (RuntimeException ex) {
			message = "missing (diagnostic failed: " + ex + ")"; //$NON-NLS-1$ //$NON-NLS-2$
			diffLines.add("(diag) dump failed: " + ex); //$NON-NLS-1$
		}
		return new MissingLeafDiag(message, props, diffLines);
	}

	/** State prefix of a form file that declares the asserted member. */
	static final String FORM_FILE_DECLARES = "present, declares member"; //$NON-NLS-1$

	/**
	 * @param formName the form
	 * @param onDisk   the {@link #formFileState} of its {@code forms/<form>.js}
	 * @return the one-line verdict for a missing form member
	 */
	static String formMemberMessage(String formName, String onDisk) {
		String file = "forms/" + formName + ".js"; //$NON-NLS-1$ //$NON-NLS-2$
		return onDisk != null && onDisk.startsWith(FORM_FILE_DECLARES)
				? "missing from the editing model, but " + file + " on disk declares it (model not reloaded from disk yet?)" //$NON-NLS-1$ //$NON-NLS-2$
				: "missing: not in the model and not in " + file + " on disk"; //$NON-NLS-1$ //$NON-NLS-2$
	}

	/**
	 * Whether a form's {@code .js} text declares the asserted member. Servoy writes form
	 * variables and methods at the start of a line ({@code var x = ...},
	 * {@code function f(...)}), so an indented local {@code var} inside a method body
	 * does not count. A {@code null} name matches any member of that kind.
	 */
	static boolean declaresMember(String text, PersistKind kind, String name) {
		if (text == null) {
			return false;
		}
		String n = name != null ? java.util.regex.Pattern.quote(name) : "[A-Za-z_$][\\w$]*"; //$NON-NLS-1$
		String variable = "^var\\s+" + n + "\\b"; //$NON-NLS-1$ //$NON-NLS-2$
		String method = "^function\\s+" + n + "\\b"; //$NON-NLS-1$ //$NON-NLS-2$
		String regex = kind == PersistKind.SCRIPTVARIABLE ? variable
				: kind == PersistKind.SCRIPTMETHOD ? method : "(?:" + variable + "|" + method + ")"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		return java.util.regex.Pattern.compile(regex, java.util.regex.Pattern.MULTILINE).matcher(text).find();
	}

	/**
	 * Reads {@code forms/<form>.js} from the project of the solution that owns the form
	 * (the active solution or a module) and reports whether it declares the asserted
	 * member. Never throws.
	 */
	private static String formFileState(Form form, OutcomeAssertion assertion) {
		try {
			String formName = form.getName();
			String solutionName = form.getRootObject() != null ? form.getRootObject().getName() : null;
			if (formName == null || solutionName == null) {
				return "(no form or solution name)"; //$NON-NLS-1$
			}
			org.eclipse.core.resources.IFile file = org.eclipse.core.resources.ResourcesPlugin.getWorkspace().getRoot()
					.getProject(solutionName).getFile("forms/" + formName + ".js"); //$NON-NLS-1$ //$NON-NLS-2$
			java.io.File onDisk = file.getLocation() != null ? file.getLocation().toFile() : null;
			if (onDisk == null || !onDisk.isFile()) {
				return "absent (" + file.getFullPath() + ")"; //$NON-NLS-1$ //$NON-NLS-2$
			}
			String text = java.nio.file.Files.readString(onDisk.toPath(), java.nio.charset.StandardCharsets.UTF_8);
			return (declaresMember(text, assertion.kind(), assertion.name()) ? FORM_FILE_DECLARES
					: "present, member NOT declared") //$NON-NLS-1$
					+ (file.isSynchronized(org.eclipse.core.resources.IResource.DEPTH_ZERO) ? "" //$NON-NLS-1$
							: " (workspace out of sync)"); //$NON-NLS-1$
		} catch (Exception e) {
			return "unreadable (" + e.getMessage() + ")"; //$NON-NLS-1$ //$NON-NLS-2$
		}
	}

	/**
	 * Reads {@code <scope>.js} from the root of the active solution project and
	 * reports whether it exists and declares the asserted member. Never throws.
	 */
	private String scopeFileState(OutcomeAssertion assertion) {
		if (assertion.scope() == null || solution == null) {
			return "(no scope)"; //$NON-NLS-1$
		}
		try {
			org.eclipse.core.resources.IFile file = org.eclipse.core.resources.ResourcesPlugin.getWorkspace().getRoot()
					.getProject(solution.getName()).getFile(assertion.scope() + ".js"); //$NON-NLS-1$
			java.io.File onDisk = file.getLocation() != null ? file.getLocation().toFile() : null;
			if (onDisk == null || !onDisk.isFile()) {
				return "absent (" + file.getFullPath() + ")"; //$NON-NLS-1$ //$NON-NLS-2$
			}
			String text = java.nio.file.Files.readString(onDisk.toPath(), java.nio.charset.StandardCharsets.UTF_8);
			boolean contains = assertion.name() != null && java.util.regex.Pattern
					.compile("(function\\s+" + java.util.regex.Pattern.quote(assertion.name()) + "\\b|\\bvar\\s+" //$NON-NLS-1$ //$NON-NLS-2$
							+ java.util.regex.Pattern.quote(assertion.name()) + "\\b)") //$NON-NLS-1$
					.matcher(text).find();
			return (contains ? "present, contains member" : "present, member NOT declared") //$NON-NLS-1$ //$NON-NLS-2$
					+ (file.isSynchronized(org.eclipse.core.resources.IResource.DEPTH_ZERO) ? "" //$NON-NLS-1$
							: " (workspace out of sync)"); //$NON-NLS-1$
		} catch (Exception e) {
			return "unreadable (" + e.getMessage() + ")"; //$NON-NLS-1$ //$NON-NLS-2$
		}
	}

	/**
	 * Reports whether a persist's {@code getFlattenedJson()} is {@code null},
	 * {@code absent} (not a web object) or the comma-separated set of keys it holds
	 * - so a null/empty component JSON (the "not populated yet" race) is visible in
	 * the diagnostic. Best-effort via reflection; never throws.
	 */
	private static String flattenedJsonState(IPersist persist) {
		try {
			java.lang.reflect.Method m = persist.getClass().getMethod("getFlattenedJson"); //$NON-NLS-1$
			Object json = m.invoke(persist);
			if (json == null) {
				return "null"; //$NON-NLS-1$
			}
			java.lang.reflect.Method names = json.getClass().getMethod("keySet"); //$NON-NLS-1$
			Object keys = names.invoke(json);
			return "keys=" + keys; //$NON-NLS-1$
		} catch (ReflectiveOperationException | RuntimeException ignore) {
			return "absent"; //$NON-NLS-1$
		}
	}

	/**
	 * Serialises {@code match} to its {@code .frm} JSON via
	 * {@link SolutionSerializer#generateJSONObject}, normalises the actual
	 * {@code items} and the expected inline {@code .frm} identically (volatile ids
	 * / names stripped from both), and compares them with {@link StructureMatcher}
	 * (subset per object, items order-independent, SQL-LIKE on string leaves).
	 * Returns a {@link Node} describing the first divergence, if any.
	 */
	private Node checkStructure(OutcomeAssertion assertion, IPersist match, StringBuilder diff, String indent) {
		String label = assertion.label() + " form"; //$NON-NLS-1$
		try {
			com.fasterxml.jackson.databind.JsonNode actualItems = serializeItems(match);
			com.fasterxml.jackson.databind.node.ArrayNode normActual = FormStructureNormalizer
					.normalizeActual(actualItems, assertion.structure());
			com.fasterxml.jackson.databind.node.ArrayNode normExpected = FormStructureNormalizer
					.normalizeExpected(assertion.structure());
			// Collect EVERY divergence (not just the first) so a baseline can be
			// fixed in one pass instead of one mismatch per CI run (SVY-21366).
			java.util.List<StructureMatcher.Mismatch> mismatches = StructureMatcher.collectMismatches(normExpected,
					normActual);
			if (mismatches.isEmpty()) {
				return new Node(label, true, true, "form matches", List.of(), List.of()); //$NON-NLS-1$
			}
			java.util.List<PropCheck> propChecks = new java.util.ArrayList<>();
			for (StructureMatcher.Mismatch m : mismatches) {
				diff.append(indent).append("- ").append(assertion.label()).append(" form: ") //$NON-NLS-1$ //$NON-NLS-2$
						.append(m.describe()).append('\n');
				propChecks.add(new PropCheck(m.path(), m.expected(), m.actual(), false));
			}
			String summary = mismatches.size() == 1 ? mismatches.get(0).describe()
					: mismatches.size() + " structural mismatch(es); first: " + mismatches.get(0).describe(); //$NON-NLS-1$
			return new Node(label, true, false, summary, propChecks, List.of());
		} catch (RuntimeException e) {
			String msg = "could not serialize/compare form: " + e.getMessage(); //$NON-NLS-1$
			diff.append(indent).append("- ").append(assertion.label()).append(" form: ").append(msg) //$NON-NLS-1$ //$NON-NLS-2$
					.append('\n');
			return new Node(label, true, false, msg, List.of(), List.of());
		}
	}

	/**
	 * Serialises a persist to its {@code .frm} JSON (recursive, non-flattened, the
	 * on-disk shape) and returns the {@code items} array as a Jackson node. Uses
	 * {@link SolutionSerializer#generateJSONObject} then re-parses the
	 * {@code ServoyJSONObject}'s text with Jackson so the normalizer/matcher work
	 * on one JSON model.
	 */
	private static com.fasterxml.jackson.databind.JsonNode serializeItems(IPersist match) {
		try {
			com.servoy.j2db.util.ServoyJSONObject obj = com.servoy.eclipse.model.repository.SolutionSerializer
					.generateJSONObject(match, true, false,
							(com.servoy.j2db.persistence.IDeveloperRepository) match.getRootObject().getRepository(),
							true, null);
			com.fasterxml.jackson.databind.JsonNode root = JACKSON.readTree(obj.toString());
			return root.get("items"); //$NON-NLS-1$
		} catch (Exception e) {
			throw new RuntimeException(e.getMessage(), e);
		}
	}

	/**
	 * Checks a form's {@code .less} contract: the file at
	 * {@code SolutionSerializer.getFormLESSFile(form)} exists / is non-empty, and
	 * (optionally) defines every CSS class the form's {@code .frm} references, has
	 * SVG icon masks, and defines colours. Needs the workbench ({@code IFile}), so
	 * it runs only under the PDE/workbench runner.
	 */
	private Node checkLess(OutcomeAssertion assertion, Form form, StringBuilder diff, String indent) {
		String label = assertion.label() + " .less"; //$NON-NLS-1$
		OutcomeAssertion.LessExpectation exp = assertion.less();
		List<PropCheck> checks = new ArrayList<>();
		boolean ok = true;

		String less = readFormLess(form);
		boolean exists = less != null && !less.isBlank();
		if (exp.exists()) {
			checks.add(new PropCheck("exists", "non-empty forms/" + form.getName() + ".less", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
					exists ? "present" : "(absent/empty)", exists)); //$NON-NLS-1$ //$NON-NLS-2$
			ok &= exists;
		}
		if (exists && exp.definesReferencedClasses()) {
			java.util.Set<String> referenced = referencedClasses(form);
			java.util.List<String> missing = new ArrayList<>();
			for (String cls : referenced) {
				if (!definesClass(less, cls)) {
					missing.add(cls);
				}
			}
			boolean pass = missing.isEmpty();
			checks.add(new PropCheck("definesReferencedClasses", referenced.size() + " class(es)", //$NON-NLS-1$ //$NON-NLS-2$
					pass ? "all defined" : "missing: " + missing, pass)); //$NON-NLS-1$ //$NON-NLS-2$
			ok &= pass;
		}
		if (exists && exp.containsSvgIcons()) {
			boolean pass = less.contains("mask-image") && less.contains("data:image/svg+xml"); //$NON-NLS-1$ //$NON-NLS-2$
			checks.add(new PropCheck("containsSvgIcons", "SVG mask-image", //$NON-NLS-1$ //$NON-NLS-2$
					pass ? "present" : "(none)", pass)); //$NON-NLS-1$ //$NON-NLS-2$
			ok &= pass;
		}
		if (exists && exp.containsColors()) {
			boolean pass = HEX_COLOR.matcher(less).find();
			checks.add(new PropCheck("containsColors", "#rrggbb colour", //$NON-NLS-1$ //$NON-NLS-2$
					pass ? "present" : "(none)", pass)); //$NON-NLS-1$ //$NON-NLS-2$
			ok &= pass;
		}
		if (!ok) {
			for (PropCheck c : checks) {
				if (!c.pass()) {
					diff.append(indent).append("- ").append(assertion.label()).append(" .less '") //$NON-NLS-1$ //$NON-NLS-2$
							.append(c.property()).append("' expected ").append(c.expected()) //$NON-NLS-1$
							.append(" but was ").append(c.actual()).append('\n'); //$NON-NLS-1$
				}
			}
		}
		return new Node(label, exists, ok, exists ? "checked" : "missing", checks, List.of()); //$NON-NLS-1$ //$NON-NLS-2$
	}

	/** Reads the form's {@code .less} workspace file as text, or {@code null}. */
	private static String readFormLess(Form form) {
		try {
			org.eclipse.core.resources.IFile file = com.servoy.eclipse.model.repository.SolutionSerializer
					.getFormLESSFile(form);
			if (file == null || !file.exists()) {
				return null;
			}
			try (java.io.InputStream in = file.getContents()) {
				return new String(in.readAllBytes(),
						file.getCharset() != null ? file.getCharset() : "UTF-8"); //$NON-NLS-1$
			}
		} catch (Exception e) {
			return null;
		}
	}

	/**
	 * Collects every CSS class the form's {@code .frm} references: component
	 * {@code json.styleClass}, container {@code customProperties.attributes.class},
	 * and the {@code class='...'} attributes inside tab/label {@code text} HTML.
	 */
	private static java.util.Set<String> referencedClasses(Form form) {
		java.util.Set<String> classes = new java.util.LinkedHashSet<>();
		try {
			com.fasterxml.jackson.databind.JsonNode root = JACKSON.readTree(
					com.servoy.eclipse.model.repository.SolutionSerializer.generateJSONObject(form, true, false,
							(com.servoy.j2db.persistence.IDeveloperRepository) form.getRootObject().getRepository(),
							true, null).toString());
			collectClasses(root, classes);
		} catch (Exception ignore) {
			// best effort - an unreadable form yields no referenced classes
		}
		return classes;
	}

	private static void collectClasses(com.fasterxml.jackson.databind.JsonNode node,
			java.util.Set<String> out) {
		if (node == null) {
			return;
		}
		if (node.isObject()) {
			com.fasterxml.jackson.databind.JsonNode sc = node.get("styleClass"); //$NON-NLS-1$
			if (sc != null && sc.isTextual()) {
				addClasses(sc.asText(), out);
			}
			com.fasterxml.jackson.databind.JsonNode attrs = node.at("/customProperties/attributes/class"); //$NON-NLS-1$
			if (attrs != null && attrs.isTextual()) {
				addClasses(attrs.asText(), out);
			}
			com.fasterxml.jackson.databind.JsonNode text = node.get("text"); //$NON-NLS-1$
			if (text != null && text.isTextual()) {
				java.util.regex.Matcher m = CLASS_ATTR.matcher(text.asText());
				while (m.find()) {
					addClasses(m.group(1), out);
				}
			}
			node.fields().forEachRemaining(e -> collectClasses(e.getValue(), out));
		} else if (node.isArray()) {
			node.forEach(c -> collectClasses(c, out));
		}
	}

	private static void addClasses(String value, java.util.Set<String> out) {
		if (value == null) {
			return;
		}
		for (String token : value.trim().split("\\s+")) { //$NON-NLS-1$
			if (!token.isEmpty()) {
				out.add(token);
			}
		}
	}

	/** @return {@code true} if the {@code .less} text has a selector for {@code cls} */
	private static boolean definesClass(String less, String cls) {
		return less.matches("(?s).*(^|[^A-Za-z0-9_-])\\." + java.util.regex.Pattern.quote(cls) //$NON-NLS-1$
				+ "([^A-Za-z0-9_-]|$).*"); //$NON-NLS-1$
	}

	private static final com.fasterxml.jackson.databind.ObjectMapper JACKSON = new com.fasterxml.jackson.databind.ObjectMapper();

	/** {@code class='a b'} or {@code class="a b"} inside tab/label text HTML. */
	private static final java.util.regex.Pattern CLASS_ATTR = java.util.regex.Pattern
			.compile("class\\s*=\\s*['\"]([^'\"]*)['\"]"); //$NON-NLS-1$

	/** A hex colour literal. */
	private static final java.util.regex.Pattern HEX_COLOR = java.util.regex.Pattern
			.compile("#[0-9a-fA-F]{3,8}\\b"); //$NON-NLS-1$

	/**
	 * @return {@code true} if the matcher still holds an inference placeholder the
	 *         user has not replaced yet (currently the component
	 *         {@code typeName} placeholder), in which case it is not asserted
	 */
	private static boolean isUneditedPlaceholder(ArgMatcher matcher) {
		Object expected = matcher.getExpected();
		return expected != null && OutcomeInference.TYPE_NAME_PLACEHOLDER.equals(String.valueOf(expected));
	}

	private static String describeExpected(ArgMatcher matcher) {
		String kind = matcher.getKind().name().toLowerCase();
		Object expected = matcher.getExpected();
		if (matcher.getKind() == ArgMatcher.Kind.PRESENT) {
			return "present"; //$NON-NLS-1$
		}
		if (matcher.getKind() == ArgMatcher.Kind.TOLERANT) {
			return asString(expected);
		}
		return kind + " " + asString(expected); //$NON-NLS-1$
	}

	private static String asString(Object value) {
		return value == null ? "(none)" : String.valueOf(value); //$NON-NLS-1$
	}

	/**
	 * Finds the first persist in {@code pool} matching the assertion's kind, name
	 * (+ scope) and property matchers. Name is compared case-insensitively; a
	 * {@code null} assertion name matches any name (used for child components
	 * identified purely by a property such as {@code dataProviderID}).
	 */
	private IPersist findMatch(OutcomeAssertion assertion, List<IPersist> pool) {
		for (IPersist persist : pool) {
			if (!kindMatches(assertion.kind(), persist)) {
				continue;
			}
			if (assertion.name() != null && !nameMatches(assertion.name(), persist)) {
				continue;
			}
			if (assertion.scope() != null && !scopeMatches(assertion.scope(), persist)) {
				continue;
			}
			if (assertion.name() == null && !propsMatch(assertion, persist)) {
				// name-less (property-identified) match must satisfy props to select it
				continue;
			}
			return persist;
		}
		return null;
	}

	/**
	 * SVY-21659: resolves a named scope method/variable through the flattened
	 * solution's own scope index ({@code getScriptMethod(scope, name)}), the same
	 * lookup the runtime and designer use, instead of only a raw walk of
	 * {@code Solution.getAllObjects()}. Returns {@code null} for other kinds, when
	 * no flattened solution was supplied, or when nothing resolves.
	 */
	private IPersist findScopeMemberViaFlattened(OutcomeAssertion assertion) {
		if (flattened == null || assertion.name() == null) {
			return null;
		}
		try {
			if (assertion.kind() == PersistKind.SCRIPTMETHOD) {
				return flattened.getScriptMethod(assertion.scope(), assertion.name());
			}
			if (assertion.kind() == PersistKind.SCRIPTVARIABLE) {
				return flattened.getScriptVariable(assertion.scope(), assertion.name());
			}
		} catch (RuntimeException ignore) {
			// best effort - fall through to "missing"
		}
		return null;
	}

	private boolean propsMatch(OutcomeAssertion assertion, IPersist persist) {
		for (Map.Entry<String, ArgMatcher> entry : assertion.props().entrySet()) {
			if (!entry.getValue().matches(readProperty(persist, entry.getKey()))) {
				return false;
			}
		}
		return true;
	}

	private static boolean kindMatches(PersistKind kind, IPersist persist) {
		if (kind == PersistKind.OTHER) {
			return true;
		}
		return persist.getTypeID() == kind.typeId();
	}

	private static boolean nameMatches(String expectedName, IPersist persist) {
		String actual = nameOf(persist);
		return actual != null && actual.equalsIgnoreCase(expectedName);
	}

	/**
	 * Matches a scope for scoped persists (global methods/variables). Best-effort:
	 * compares the assertion scope against a {@code scopeName} property when the
	 * persist carries one; persists without a scope concept always match.
	 */
	private boolean scopeMatches(String expectedScope, IPersist persist) {
		// SVY-21659: prefer the typed accessor. For a scope method the raw property
		// map / generic reader can miss the scope (it is defaulted to "globals" in
		// getScopeName() for solution children), which made a method that plainly
		// exists in scope 'orders' report as "missing".
		Object scope = persist instanceof com.servoy.j2db.persistence.ISupportScope supportScope
				? supportScope.getScopeName()
				: readProperty(persist, "scopeName"); //$NON-NLS-1$
		if (scope == null) {
			return true;
		}
		return String.valueOf(scope).equalsIgnoreCase(expectedScope);
	}

	private static String nameOf(IPersist persist) {
		if (persist instanceof ISupportName supportName) {
			return supportName.getName();
		}
		if (persist instanceof AbstractBase base) {
			Object name = base.getProperty("name"); //$NON-NLS-1$
			return name != null ? String.valueOf(name) : null;
		}
		return null;
	}

	/**
	 * Reads a property generically from a persist, trying every place a Servoy
	 * persist can hold one, in order:
	 * <ol>
	 * <li>the explicitly-set flat properties map;</li>
	 * <li>{@link AbstractBase#getProperty} (content-spec properties + defaults);</li>
	 * <li>a JavaBean getter ({@code getX}/{@code isX}) - this is where typed
	 * custom-property accessors such as {@code Form.getUseCssPosition()} and
	 * {@code Form.isResponsiveLayout()} live, which the flat map does NOT expose;</li>
	 * <li>the {@code customProperties} bag directly;</li>
	 * <li>the flattened component JSON (web components'
	 * {@code dataProviderID}/{@code text}).</li>
	 * </ol>
	 */
	private static Object readProperty(IPersist persist, String propertyName) {
		if (!(persist instanceof AbstractBase base)) {
			return null;
		}
		if ("name".equalsIgnoreCase(propertyName)) { //$NON-NLS-1$
			return nameOf(persist);
		}
		Map<String, Object> own = base.getPropertiesMap();
		if (own != null && own.containsKey(propertyName)) {
			return own.get(propertyName);
		}
		try {
			Object viaGetter = base.getProperty(propertyName);
			if (viaGetter != null) {
				return viaGetter;
			}
		} catch (RuntimeException ignore) {
			// not a content-spec property - try the other strategies below
		}
		// Typed bean getters carry custom-property-backed values the flat map hides,
		// e.g. Form.getUseCssPosition() / isResponsiveLayout() read from customProperties.
		Object viaBean = readViaBeanGetter(base, propertyName);
		if (viaBean != null) {
			return viaBean;
		}
		// The customProperties bag (form layout flags, etc.) keyed directly.
		Object viaCustom = readFromCustomProperties(base, propertyName);
		if (viaCustom != null) {
			return viaCustom;
		}
		// Web components keep model properties such as dataProviderID inside their
		// flattened JSON rather than the flat properties map.
		return readFromFlattenedJson(base, propertyName);
	}

	/**
	 * Invokes a JavaBean-style getter for {@code propertyName} ({@code getX} or
	 * {@code isX}) if the persist declares one, via reflection so this bundle does
	 * not hard-depend on every persist subtype.
	 */
	private static Object readViaBeanGetter(AbstractBase base, String propertyName) {
		if (propertyName == null || propertyName.isEmpty()) {
			return null;
		}
		String cap = Character.toUpperCase(propertyName.charAt(0)) + propertyName.substring(1);
		for (String prefix : new String[] { "get", "is" }) { //$NON-NLS-1$ //$NON-NLS-2$
			try {
				java.lang.reflect.Method m = base.getClass().getMethod(prefix + cap);
				if (m.getParameterCount() == 0 && m.getReturnType() != void.class) {
					return m.invoke(base);
				}
			} catch (NoSuchMethodException noSuch) {
				// try the next prefix
			} catch (ReflectiveOperationException | RuntimeException ignore) {
				return null;
			}
		}
		return null;
	}

	/**
	 * Reads a key from the persist's {@code customProperties} bag (e.g. a form's
	 * {@code useCssPosition}), via reflection.
	 */
	private static Object readFromCustomProperties(AbstractBase base, String propertyName) {
		try {
			Object value = base.getCustomProperty(new String[] { propertyName });
			return value;
		} catch (RuntimeException ignore) {
			return null;
		}
	}

	/**
	 * Best-effort read of a property from a persist's flattened component JSON
	 * (e.g. a web component's {@code dataProviderID}/{@code text}), using
	 * reflection so this bundle does not hard-depend on the component JSON API.
	 */
	private static Object readFromFlattenedJson(AbstractBase base, String propertyName) {
		try {
			java.lang.reflect.Method m = base.getClass().getMethod("getFlattenedJson"); //$NON-NLS-1$
			Object json = m.invoke(base);
			if (json != null) {
				java.lang.reflect.Method opt = json.getClass().getMethod("opt", String.class); //$NON-NLS-1$
				Object value = opt.invoke(json, propertyName);
				return value;
			}
		} catch (ReflectiveOperationException | RuntimeException ignore) {
			// persist has no component JSON, or the key is absent - not an error
		}
		return null;
	}

	/**
	 * The root persists of the active solution plus those of every module
	 * (SVY-21659). Scope methods in particular can live in a module's scope file,
	 * which the active solution's own children never contain.
	 */
	private List<IPersist> allRootPersists() {
		List<IPersist> out = new ArrayList<>(childrenOf(solution));
		if (flattened != null) {
			try {
				Solution[] modules = flattened.getModules();
				if (modules != null) {
					for (Solution module : modules) {
						if (module != null && module != solution) {
							out.addAll(childrenOf(module));
						}
					}
				}
			} catch (RuntimeException ignore) {
				// best effort - fall back to the active solution's own children
			}
		}
		return out;
	}

	/** Immediate children of a persist as a list (empty when it has none). */
	private static List<IPersist> childrenOf(IPersist persist) {
		List<IPersist> out = new ArrayList<>();
		if (persist instanceof ISupportChilds childs) {
			Iterator<IPersist> it = childs.getAllObjects();
			while (it != null && it.hasNext()) {
				IPersist child = it.next();
				if (child != null) {
					out.add(child);
				}
			}
		}
		return out;
	}

	/**
	 * All descendants of a persist, flattened depth-first, so a component nested
	 * inside a responsive form's layout containers (rows/columns) is reachable
	 * when matching a form's declared child elements. Layout containers themselves
	 * are included in the pool (so a {@code layoutcontainer} assertion can still
	 * match one), and the walk descends into every {@link ISupportChilds}.
	 */
	private static List<IPersist> descendantsOf(IPersist persist) {
		List<IPersist> out = new ArrayList<>();
		collectDescendants(persist, out);
		return out;
	}

	private static void collectDescendants(IPersist persist, List<IPersist> out) {
		if (!(persist instanceof ISupportChilds childs)) {
			return;
		}
		Iterator<IPersist> it = childs.getAllObjects();
		while (it != null && it.hasNext()) {
			IPersist child = it.next();
			if (child == null) {
				continue;
			}
			out.add(child);
			collectDescendants(child, out);
		}
	}

	/**
	 * @return {@code true} for assertion kinds that target a leaf form element
	 *         (web component, field, graphical component/label), which on a
	 *         responsive form may be nested inside layout containers and so must
	 *         be searched for across the whole descendant subtree, not just the
	 *         parent's direct children
	 */
	private static boolean isLeafElementKind(PersistKind kind) {
		return kind == PersistKind.COMPONENT || kind == PersistKind.FIELD
				|| kind == PersistKind.GRAPHICALCOMPONENT;
	}
}
