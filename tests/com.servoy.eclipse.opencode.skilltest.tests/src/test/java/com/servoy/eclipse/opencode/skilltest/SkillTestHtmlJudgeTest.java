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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.servoy.eclipse.opencode.skilltest.outcome.PersistOutcomeChecker;

class SkillTestHtmlJudgeTest {

	private static final String VERDICT = "FAIL (3/4 criteria)\n  [FAIL] The status is compared against SC_OK - still === 200";

	private static final String DIFF = "0/1 trials passed\n\n" + SkillTestHtml.JUDGE_FAILED_MARKER + "\n" + VERDICT + "\n";

	private static List<PersistOutcomeChecker.Node> foundNode() {
		return List.of(new PersistOutcomeChecker.Node("scriptmethod legacy.'fetchStatusLabel'", true, true, "found",
				List.of(), List.of()));
	}

	@Test
	@DisplayName("a failed judge verdict is shown next to passing persist checks")
	void judgeVerdictShownWithOutcomeNodes() {
		SkillTestResult r = SkillTestResult.fail("b", 1, DIFF).withOutcomeNodes(foundNode());

		String html = SkillTestHtml.render(r);

		assertTrue(html.contains("Acceptance criteria (LLM judge)"), html);
		assertTrue(html.contains("still === 200"), html);
	}

	@Test
	@DisplayName("a passing judge verdict is shown as PASS next to the persist checks")
	void passingJudgeVerdictShown() {
		String passVerdict = "PASS (3/3 criteria)\n  [PASS] no query per company - one batched isin() query";
		SkillTestResult r = SkillTestResult.pass("b", 1).withOutcomeNodes(foundNode()).withJudge(passVerdict, Boolean.TRUE);

		String html = SkillTestHtml.render(r);

		assertTrue(html.contains("Acceptance criteria (LLM judge) \u2014 PASS"), html);
		assertTrue(html.contains("one batched isin() query"), html);
		assertFalse(html.contains("\u2014 FAIL"), html);
	}

	@Test
	@DisplayName("a stored failing verdict is shown as FAIL")
	void storedFailingVerdictShown() {
		SkillTestResult r = SkillTestResult.fail("b", 1, DIFF).withOutcomeNodes(foundNode()).withJudge(VERDICT, Boolean.FALSE);

		String html = SkillTestHtml.render(r);

		assertTrue(html.contains("Acceptance criteria (LLM judge) \u2014 FAIL"), html);
		assertEquals(1, html.split("still === 200", -1).length - 1, "verdict shown once");
	}

	@Test
	@DisplayName("a passing verdict survives the last-results.json round trip")
	void judgeVerdictRoundTrip(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
		SkillTestResult r = SkillTestResult.pass("b", 1).withJudge("PASS (1/1 criteria)", Boolean.TRUE);
		java.nio.file.Path file = dir.resolve("last-results.json");
		com.fasterxml.jackson.databind.ObjectMapper m = new com.fasterxml.jackson.databind.ObjectMapper();
		com.fasterxml.jackson.databind.node.ObjectNode root = m.createObjectNode();
		com.fasterxml.jackson.databind.node.ObjectNode n = root.putArray("results").addObject();
		n.put("baselineId", "b").put("status", "PASS").put("attempts", 1)
				.put("judgeReport", r.getJudgeReport()).put("judgePass", true);
		java.nio.file.Files.writeString(file, m.writeValueAsString(root));

		java.util.Map<String, SkillTestResult> loaded = SkillTestReporter.readLastResults(file.toFile());

		assertEquals("PASS (1/1 criteria)", loaded.get("b").getJudgeReport());
		assertEquals(Boolean.TRUE, loaded.get("b").getJudgePass());
	}

	@Test
	@DisplayName("a multi-trial run shows the failed trial's judge verdict")
	void judgeVerdictShownPerTrial() {
		SkillTestResult r = SkillTestResult.fail("b", 2, DIFF).withTrials(List.of(
				new SkillTestResult.Trial(1, true, "", foundNode(), null, null, null, null),
				new SkillTestResult.Trial(2, false, DIFF, foundNode(), null, null, null, null)));

		String html = SkillTestHtml.render(r);

		assertTrue(html.contains("Acceptance criteria (LLM judge)"), html);
		assertTrue(html.contains("still === 200"), html);
	}

	@Test
	@DisplayName("the verdict's <pre> wraps inside its bubble instead of running off the edge")
	void verdictPreWraps() {
		// A <pre> keeps the browser default white-space:pre, so the bubble's own pre-wrap
		// did not reach a long judge reason (SVY-21366).
		assertTrue(SkillTestHtml.CSS.contains(".bubble pre{white-space:pre-wrap;"), SkillTestHtml.CSS);
	}

	@Test
	@DisplayName("judgeFailure extracts the verdict up to the next section")
	void extractsUpToNextSection() {
		String diff = SkillTestHtml.JUDGE_FAILED_MARKER + "\n" + VERDICT + "\n--- other section ---\nmore";

		assertEquals(VERDICT, SkillTestHtml.judgeFailure(diff));
	}

	@Test
	@DisplayName("no judge section when the diff carries no failed verdict")
	void noSectionWithoutVerdict() {
		assertNull(SkillTestHtml.judgeFailure(null));
		assertNull(SkillTestHtml.judgeFailure("--- JSUnit verification failed ---\nx"));

		String html = SkillTestHtml.render(SkillTestResult.pass("b", 1).withOutcomeNodes(foundNode()));
		assertFalse(html.contains("Acceptance criteria (LLM judge)"), html);
	}
}
