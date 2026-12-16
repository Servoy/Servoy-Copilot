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

package com.servoy.eclipse.opencode.skilltest.headless;

import java.util.Locale;
import java.util.OptionalDouble;

import com.servoy.eclipse.opencode.skilltest.SkillTestResult;

/**
 * Decides whether a skill-test scenario can still run on the shared Kiro account,
 * and turns a scenario that ran out of credits into SKIPPED instead of FAIL.
 * <p>
 * Without it a run on an exhausted account records every scenario as FAIL with 0
 * tool calls (build 107: the account was at 2000 of 2000 credits, all 14 scenarios
 * "diverged", and the trend data got REGRESSION / FLAKY alerts for runs that never
 * reached the model). Out of credits is not a test result, so such a scenario is
 * SKIPPED with the reason, the same way a scenario that no longer fits the run's
 * time budget is.
 * </p>
 * <p>
 * Two checks, both best-effort (an unknown reading never skips anything):
 * </p>
 * <ul>
 * <li>{@link #exhaustedBefore}: before a scenario, the account is at (or within
 * {@code minCredits} of) its limit, so the scenario is not started;</li>
 * <li>{@link #ranOutDuring}: after a scenario that FAILED with no tool call, the
 * account is at its limit, so the failure is the model refusing for lack of
 * credits, not the skills.</li>
 * </ul>
 */
final class CreditGuard {

	/**
	 * How many credits must be left to start a scenario. Overridable with
	 * {@code -Dservoy.skilltest.minCreditsPerBaseline}; defaults to 5, below the
	 * cheapest scenario seen on CI (about 6), so a nearly empty account skips
	 * rather than starting a run that is cut off.
	 */
	static final double DEFAULT_MIN_CREDITS = Double
			.parseDouble(System.getProperty("servoy.skilltest.minCreditsPerBaseline", "5")); //$NON-NLS-1$ //$NON-NLS-2$

	private CreditGuard() {
	}

	/**
	 * @param used       the account's used credits, or empty when unknown
	 * @param limit      the account's limit, or empty when unknown
	 * @param minCredits how many credits must be left to start a scenario
	 * @return the skip reason when the account cannot pay for another scenario, or
	 *         {@code null} to run it (also when either reading is unknown)
	 */
	static String exhaustedBefore(OptionalDouble used, OptionalDouble limit, double minCredits) {
		if (used.isEmpty() || limit.isEmpty() || limit.getAsDouble() <= 0) {
			return null;
		}
		double left = limit.getAsDouble() - used.getAsDouble();
		if (left >= minCredits) {
			return null;
		}
		return "not run: the Kiro account has " + format(Math.max(0, left)) + " of " + format(limit.getAsDouble()) //$NON-NLS-1$ //$NON-NLS-2$
				+ " credits left (needs at least " + format(minCredits) + " to start a scenario)"; //$NON-NLS-1$ //$NON-NLS-2$
	}

	/**
	 * A scenario that FAILED without making a single tool call while the account is
	 * at its limit did not get an answer from the model: the run ran out of credits.
	 *
	 * @param result the scenario's result
	 * @param used   the account's used credits after the scenario, or empty when unknown
	 * @param limit  the account's limit, or empty when unknown
	 * @return the SKIPPED result to record instead, or {@code null} to keep {@code result}
	 */
	static SkillTestResult ranOutDuring(SkillTestResult result, OptionalDouble used, OptionalDouble limit) {
		if (result == null || result.getStatus() != SkillTestResult.Status.FAIL) {
			return null;
		}
		if (used.isEmpty() || limit.isEmpty() || limit.getAsDouble() <= 0 || used.getAsDouble() < limit.getAsDouble()) {
			return null;
		}
		boolean noToolCall = result.getActualCalls() == null || result.getActualCalls().isEmpty();
		if (!noToolCall) {
			return null;
		}
		return SkillTestResult.skipped(result.getBaselineId(), "not run: the Kiro account ran out of credits (" //$NON-NLS-1$
				+ format(used.getAsDouble()) + " of " + format(limit.getAsDouble()) //$NON-NLS-1$
				+ " used) and the scenario got no answer from the model (0 tool calls)"); //$NON-NLS-1$
	}

	private static String format(double credits) {
		return String.format(Locale.ROOT, "%.2f", Double.valueOf(credits)); //$NON-NLS-1$
	}
}
