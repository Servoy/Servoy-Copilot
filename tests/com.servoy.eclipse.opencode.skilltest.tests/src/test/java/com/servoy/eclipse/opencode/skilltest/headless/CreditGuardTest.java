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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.servoy.eclipse.opencode.skilltest.McpToolCall;
import com.servoy.eclipse.opencode.skilltest.SkillTestResult;

class CreditGuardTest {

	private static OptionalDouble of(double v) {
		return OptionalDouble.of(v);
	}

	@Nested
	class ExhaustedBefore {

		@Test
		@DisplayName("enough credits left: the scenario runs")
		void enoughLeft() {
			assertNull(CreditGuard.exhaustedBefore(of(4718.93), of(5000), 5));
		}

		@Test
		@DisplayName("the account at its limit (build 107: 2000 of 2000): the scenario is skipped with the reason")
		void atLimit() {
			String reason = CreditGuard.exhaustedBefore(of(2000), of(2000), 5);
			assertNotNull(reason);
			assertTrue(reason.contains("0.00 of 2000.00 credits left"), reason);
		}

		@Test
		@DisplayName("fewer credits left than the minimum: skipped; exactly the minimum: runs")
		void belowMinimum() {
			assertNotNull(CreditGuard.exhaustedBefore(of(4996), of(5000), 5));
			assertNull(CreditGuard.exhaustedBefore(of(4995), of(5000), 5));
		}

		@Test
		@DisplayName("an unknown reading never skips: no used figure, no limit, or a zero limit")
		void unknownRuns() {
			assertNull(CreditGuard.exhaustedBefore(OptionalDouble.empty(), of(5000), 5));
			assertNull(CreditGuard.exhaustedBefore(of(5000), OptionalDouble.empty(), 5));
			assertNull(CreditGuard.exhaustedBefore(of(0), of(0), 5));
		}
	}

	@Nested
	class RanOutDuring {

		private SkillTestResult failWithCalls(List<McpToolCall> calls) {
			return SkillTestResult.fail("archiveoldorders", 1, "diverged").withTranscript("p", List.of(), calls);
		}

		@Test
		@DisplayName("a FAIL with 0 tool calls on an account at its limit becomes SKIPPED with the reason")
		void failWithoutCallsAtLimit() {
			SkillTestResult skipped = CreditGuard.ranOutDuring(failWithCalls(List.of()), of(2000), of(2000));
			assertNotNull(skipped);
			assertEquals(SkillTestResult.Status.SKIPPED, skipped.getStatus());
			assertEquals("archiveoldorders", skipped.getBaselineId());
			assertTrue(skipped.getErrorMessage().contains("ran out of credits"), skipped.getErrorMessage());
		}

		@Test
		@DisplayName("a FAIL that made tool calls stays a FAIL, even on an account at its limit")
		void failWithCallsStays() {
			McpToolCall call = new McpToolCall("servoy-workspace", "listProjects", Map.of(), null);
			assertNull(CreditGuard.ranOutDuring(failWithCalls(List.of(call)), of(2000), of(2000)));
		}

		@Test
		@DisplayName("a FAIL with 0 tool calls while credits are left stays a FAIL (a real failure)")
		void failWithoutCallsCreditsLeft() {
			assertNull(CreditGuard.ranOutDuring(failWithCalls(List.of()), of(1500), of(2000)));
		}

		@Test
		@DisplayName("a PASS or an ERROR is never changed")
		void otherStatusesUnchanged() {
			assertNull(CreditGuard.ranOutDuring(SkillTestResult.pass("x", 1), of(2000), of(2000)));
			assertNull(CreditGuard.ranOutDuring(SkillTestResult.error("x", 0, "setup failed"), of(2000), of(2000)));
		}

		@Test
		@DisplayName("an unknown reading never changes a FAIL")
		void unknownKeepsFail() {
			assertNull(CreditGuard.ranOutDuring(failWithCalls(List.of()), OptionalDouble.empty(), of(2000)));
			assertNull(CreditGuard.ranOutDuring(failWithCalls(List.of()), of(2000), OptionalDouble.empty()));
		}
	}
}
