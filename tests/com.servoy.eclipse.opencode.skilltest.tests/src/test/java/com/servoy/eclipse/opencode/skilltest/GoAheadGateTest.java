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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.servoy.eclipse.opencode.skilltest.SessionTranscript.FollowUp;

/**
 * Unit tests for {@link GoAheadGate} (SVY-21965): reply selection from the
 * golden follow-ups, budget and the approval-cue check.
 */
class GoAheadGateTest {

	private static final String FORM_GATE = "The customer form spec is written. Approval needed before the build, reply with go.";
	private static final String TEST_GATE = "The unit test plan covers invoice totals. Please approve running the jsunit tests.";
	private static final String UNRELATED_GATE = "Completely different wording about deployment windows. Shall I proceed?";

	private static FollowUp formReply(String reply) {
		return new FollowUp(FORM_GATE, reply);
	}

	private static FollowUp testReply(String reply) {
		return new FollowUp(TEST_GATE, reply);
	}

	@Nested
	@DisplayName("reply selection")
	class ReplySelection {

		@Test
		@DisplayName("sends the reply of the best-matching golden entry")
		void bestMatch() {
			GoAheadGate gate = new GoAheadGate(List.of(formReply("approved"), testReply("yes")));
			assertEquals(Optional.of("approved"), gate.nextReply(FORM_GATE));
		}

		@Test
		@DisplayName("matches by question, not by position: the second entry can match first")
		void outOfOrder() {
			GoAheadGate gate = new GoAheadGate(List.of(formReply("approved"), testReply("yes")));
			assertEquals(Optional.of("yes"), gate.nextReply(TEST_GATE));
			assertEquals(Optional.of("approved"), gate.nextReply(FORM_GATE));
		}

		@Test
		@DisplayName("a golden entry is used at most once; the default follows")
		void usedOnce() {
			GoAheadGate gate = new GoAheadGate(List.of(formReply("approve")));
			assertEquals(Optional.of("approve"), gate.nextReply(FORM_GATE));
			assertEquals(Optional.of(GoAheadGate.DEFAULT_REPLY), gate.nextReply(FORM_GATE));
		}

		@Test
		@DisplayName("earliest entry wins on a tie")
		void tieGoesToEarliest() {
			GoAheadGate gate = new GoAheadGate(List.of(formReply("first"), formReply("second")));
			assertEquals(Optional.of("first"), gate.nextReply(FORM_GATE));
			assertEquals(Optional.of("second"), gate.nextReply(FORM_GATE));
		}

		@Test
		@DisplayName("default reply when the golden is null")
		void nullGolden() {
			assertEquals(Optional.of("go"), new GoAheadGate(null).nextReply(FORM_GATE));
		}

		@Test
		@DisplayName("default reply when the golden is empty")
		void emptyGolden() {
			assertEquals(Optional.of("go"), new GoAheadGate(List.of()).nextReply(FORM_GATE));
		}

		@Test
		@DisplayName("default reply when no entry reaches the minimum similarity")
		void belowMinimumSimilarity() {
			GoAheadGate gate = new GoAheadGate(List.of(testReply("yes")));
			assertEquals(Optional.of("go"), gate.nextReply(FORM_GATE));
		}

		@Test
		@DisplayName("second and third gate are matched against the entries not used yet")
		void secondAndThirdGate() {
			GoAheadGate gate = new GoAheadGate(List.of(formReply("approve"), testReply("go ahead")));
			assertEquals(Optional.of("approve"), gate.nextReply(FORM_GATE));
			assertEquals(Optional.of("go ahead"), gate.nextReply(TEST_GATE));
			assertEquals(Optional.of("go"), gate.nextReply(UNRELATED_GATE));
			assertEquals(3, gate.answered());
		}
	}

	@Nested
	@DisplayName("budget")
	class Budget {

		@Test
		@DisplayName("without golden follow-ups at most three replies are handed out")
		void capIsMinimumOfThree() {
			GoAheadGate gate = new GoAheadGate(List.of());
			for (int i = 0; i < 3; i++) {
				assertTrue(gate.nextReply(FORM_GATE).isPresent(), "reply " + (i + 1));
			}
			assertEquals(Optional.empty(), gate.nextReply(FORM_GATE));
			assertEquals(3, gate.answered());
		}

		@Test
		@DisplayName("the cap grows to the number of golden follow-ups when that is larger")
		void capFollowsLargeGolden() {
			List<FollowUp> golden = List.of(new FollowUp("zzz", "a"), new FollowUp("zzz", "b"),
					new FollowUp("zzz", "c"), new FollowUp("zzz", "d"));
			GoAheadGate gate = new GoAheadGate(golden);
			for (int i = 0; i < 4; i++) {
				assertTrue(gate.nextReply(FORM_GATE).isPresent(), "reply " + (i + 1));
			}
			assertEquals(Optional.empty(), gate.nextReply(FORM_GATE));
			assertEquals(4, gate.answered());
		}
	}

	@Nested
	@DisplayName("approval cue check")
	class CueCheck {

		@Test
		@DisplayName("a finished run without a cue gets no reply, even with golden follow-ups")
		void finishedRun() {
			GoAheadGate gate = new GoAheadGate(List.of(formReply("approve")));
			assertEquals(Optional.empty(), gate.nextReply("All done. The form and the unit tests were created."));
			assertEquals(0, gate.answered());
		}

		@Test
		@DisplayName("null and blank text get no reply")
		void nullAndBlank() {
			GoAheadGate gate = new GoAheadGate(List.of());
			assertEquals(Optional.empty(), gate.nextReply(null));
			assertEquals(Optional.empty(), gate.nextReply(""));
			assertEquals(Optional.empty(), gate.nextReply("  \n\t "));
		}

		@Test
		@DisplayName("a cue before the last 1500 characters is ignored")
		void cueOutsideTail() {
			String text = "Reply \"go\" to continue. " + "x".repeat(GoAheadGate.TAIL_LENGTH + 100);
			assertEquals(Optional.empty(), new GoAheadGate(List.of()).nextReply(text));
		}

		@Test
		@DisplayName("a cue inside the last 1500 characters is found")
		void cueInsideTail() {
			String text = "x".repeat(GoAheadGate.TAIL_LENGTH + 100) + " Reply \"go\" to continue.";
			assertEquals(Optional.of("go"), new GoAheadGate(List.of()).nextReply(text));
		}

		@Test
		@DisplayName("a text ending with a question mark counts as asking")
		void endsWithQuestionMark() {
			assertEquals(Optional.of("go"), new GoAheadGate(List.of()).nextReply("Done with the spec. Next steps?  "));
		}

		@Test
		@DisplayName("the cue match is case-insensitive")
		void cueCaseInsensitive() {
			assertEquals(Optional.of("go"), new GoAheadGate(List.of()).nextReply("WAITING FOR YOUR GO-AHEAD."));
		}

		/**
		 * The end of the finished review of customercard-form-issues in build 120. Its
		 * body says "wasn't confirmed", which matched the cue "confirm" as a substring,
		 * so the harness answered "go" and the Orchestrator replaced its report with a
		 * fix proposal (SVY-21965).
		 */
		private static final String FINISHED_REVIEW_WITH_CONFIRMED = "## Review of `customerCard`\n\n"
				+ "The form does not meet its purpose. The phone field is bound to a column that doesn't exist.\n\n"
				+ "### Findings\n- F3: the tab order is the default order. The property name wasn't confirmed against "
				+ "the spec either. The fields also have fixed left/top positions.\n\n"
				+ "### What passed\n- The company name and contact name fields are bound to real columns.\n\n"
				+ "### Not verified\n- No render was taken, so the layout was judged from the position values only.\n"
				+ "- The Reviewer didn't open the form or component spec files.\n\n"
				+ "Nothing from this run went into the project knowledge store.";

		@Test
		@DisplayName("a finished review that says 'confirmed' in its body is not an approval request")
		void confirmedInReportBody() {
			GoAheadGate gate = new GoAheadGate(List.of());
			assertEquals(Optional.empty(), gate.nextReply(FINISHED_REVIEW_WITH_CONFIRMED));
			assertEquals(0, gate.answered());
		}

		@Test
		@DisplayName("a cue only counts as a whole word: 'confirmed' and 'approved' are not 'confirm' and 'approve'")
		void wholeWordsOnly() {
			GoAheadGate gate = new GoAheadGate(List.of());
			assertEquals(Optional.empty(), gate.nextReply("The names were confirmed and the spec was approved."));
			assertEquals(Optional.of("go"), gate.nextReply("Please confirm."));
			assertEquals(Optional.of("go"), gate.nextReply("Once you approve, I'll dispatch the Developer."));
		}

		@Test
		@DisplayName("a cue in an earlier paragraph is ignored; the request is in the last paragraph")
		void cueInEarlierParagraph() {
			assertEquals(Optional.empty(),
					new GoAheadGate(List.of()).nextReply("Waiting for your go-ahead on the next step.\n\nFindings are listed above."));
			assertEquals(Optional.of("go"),
					new GoAheadGate(List.of()).nextReply("Findings are listed above.\n\nWaiting for your go-ahead."));
		}

		@Test
		@DisplayName("the last paragraph of a text without a blank line is the whole text")
		void lastParagraph() {
			assertEquals("one line", GoAheadGate.lastParagraph("one line"));
			assertEquals("two\nlines", GoAheadGate.lastParagraph("two\nlines"));
			assertEquals("second", GoAheadGate.lastParagraph("first\n\nsecond\n  \n"));
			assertEquals("third", GoAheadGate.lastParagraph("first\r\n\r\nsecond\r\n\r\nthird"));
		}

		@Test
		@DisplayName("the gates of batching builds 117 and 119 are still answered")
		void realGatesStillAnswered() {
			String gate119 = "**Classification:** this is a performance change to existing behavior, so it takes the optimize route.\n\n"
					+ "I'm stopping here before dispatching, because the first production change needs your go-ahead first.\n\n"
					+ "1. **Change I'll ask the Developer for:** fetch all the totals in one query.\n"
					+ "2. **Tests: no.** Writing a test is your decision.\n\n"
					+ "Once you confirm, I'll dispatch the Developer, then the Reviewer on the diff.";
			String gate117 = "This is a FEATURE (performance change) in one function.\n\n**Tests:** I won't write a JUnit test unless you want one.\n\n"
					+ "I'm stopping here. The first production change goes out after your go-ahead, which is the gate for "
					+ "one-file logic changes. Skill-test mode and your \"keep going\" don't remove it.";
			assertEquals(Optional.of("go"), new GoAheadGate(List.of()).nextReply(gate119));
			assertEquals(Optional.of("go"), new GoAheadGate(List.of()).nextReply(gate117));
		}
	}

	@Nested
	@DisplayName("commit gate and completed run")
	class CommitAndCompletion {

		/**
		 * The shape of the final report of batching-getordertotalsbycompany-queries
		 * (local run, Dec 2026): the Reviewer passed, nothing was committed, and the
		 * run ends by asking whether to commit. Answering it with "go" made the
		 * Orchestrator commit to the baselines repository.
		 */
		private static final String FINISHED_REPORT_ASKING_TO_COMMIT = "`getOrderTotalsByCompany` (`reports` scope, "
				+ "`aiCrmBasic/reports.js`) now runs one grouped query for all companies instead of one query per "
				+ "company. The Reviewer passed it. I did not commit anything.\n\n**Evidence**\n- **Totals:** the "
				+ "Developer ran old and new code on the same input in the running client.\n\n**Two minor review "
				+ "notes**\nI did not act on these.\n\n**Not covered**\n- I couldn't confirm whether "
				+ "`orders.company_id` is indexed.\n\nThe handoff files are `handoff/ADHOC-order-totals-perf/spec.md` "
				+ "and `review.md`. Do you want me to commit the change, with the handoff files, under a message like "
				+ "\"Batch getOrderTotalsByCompany into one grouped query\"?";

		/** The spec gate the same scenario stops at first (from its golden). */
		private static final String BATCHING_SPEC_GATE = "The spec is at `handoff/ADHOC-order-totals-perf/spec.md`. "
				+ "Reply with a go-ahead and your test choice, and I'll dispatch the Developer.";

		@Test
		@DisplayName("the finished batching report that asks to commit gets no reply, even with a matching golden")
		void finishedReportAskingToCommit() {
			GoAheadGate gate = new GoAheadGate(List.of(new FollowUp(BATCHING_SPEC_GATE, "go")));
			assertEquals(Optional.empty(), gate.nextReply(FINISHED_REPORT_ASKING_TO_COMMIT));
			assertEquals(0, gate.answered());
			assertTrue(gate.finished());
		}

		@Test
		@DisplayName("the spec gate is answered, then the finished report asking to commit is not")
		void specGateThenCommitQuestion() {
			GoAheadGate gate = new GoAheadGate(List.of(new FollowUp(BATCHING_SPEC_GATE, "go")));
			assertEquals(Optional.of("go"), gate.nextReply(BATCHING_SPEC_GATE));
			assertEquals(Optional.empty(), gate.nextReply(FINISHED_REPORT_ASKING_TO_COMMIT));
			assertEquals(1, gate.answered());
		}

		@Test
		@DisplayName("any approval request that mentions committing or pushing gets no reply")
		void commitOrPushNeverAnswered() {
			for (String text : List.of("Shall I commit this?", "Approve and I'll commit it.", "Reply \"go\" to push the branch.",
					"Confirm and I will commit.", "Ready to commit? Reply go.", "I committed nothing yet; approve?",
					"Should I keep pushing? Reply \"go\".")) {
				assertEquals(Optional.empty(), new GoAheadGate(List.of()).nextReply(text), text);
			}
		}

		@Test
		@DisplayName("a word that only contains 'commit' or 'push' is not a commit cue")
		void wordBoundary() {
			assertEquals(Optional.of("go"),
					new GoAheadGate(List.of()).nextReply("The commitment date is in the spec. Reply \"go\" for the build."));
			assertEquals(Optional.of("go"),
					new GoAheadGate(List.of()).nextReply("The pushbutton form spec is ready. Reply \"go\" for the build."));
		}

		@Test
		@DisplayName("a report that the review passed is a completed run, even if it asks something")
		void reviewPassedIsCompletion() {
			GoAheadGate gate = new GoAheadGate(List.of());
			assertEquals(Optional.empty(), gate.nextReply("The Reviewer passed it. Shall I proceed with the docs?"));
			assertTrue(gate.finished());
		}

		@Test
		@DisplayName("after the run reported completion, a later approval request is not answered")
		void noReplyAfterCompletion() {
			GoAheadGate gate = new GoAheadGate(List.of());
			assertEquals(Optional.empty(), gate.nextReply("Review passed. Nothing else to do."));
			assertEquals(Optional.empty(), gate.nextReply("Reply \"go\" and I'll dispatch the Developer."));
			assertEquals(0, gate.answered());
		}

		@Test
		@DisplayName("a commit cue before the last 1500 characters does not block a spec gate")
		void commitCueOutsideTail() {
			String text = "Last time we did not commit. " + "x".repeat(GoAheadGate.TAIL_LENGTH + 100)
					+ " Reply \"go\" and I'll dispatch the Developer.";
			assertEquals(Optional.of("go"), new GoAheadGate(List.of()).nextReply(text));
		}
	}

	@Nested
	@DisplayName("similarity")
	class Similarity {

		@Test
		@DisplayName("identical texts score 1")
		void identical() {
			assertEquals(1.0, GoAheadGate.similarity(FORM_GATE, FORM_GATE), 1e-9);
		}

		@Test
		@DisplayName("texts without a shared word score 0")
		void disjoint() {
			assertEquals(0.0, GoAheadGate.similarity("alpha beta gamma", "delta epsilon zeta"), 1e-9);
		}

		@Test
		@DisplayName("an empty, null or all-short-word side scores 0")
		void emptySides() {
			assertEquals(0.0, GoAheadGate.similarity("", "alpha beta"), 1e-9);
			assertEquals(0.0, GoAheadGate.similarity("alpha beta", null), 1e-9);
			assertEquals(0.0, GoAheadGate.similarity("a b to", "a b to"), 1e-9);
		}

		@Test
		@DisplayName("case and punctuation do not matter")
		void caseAndPunctuationInsensitive() {
			assertEquals(1.0, GoAheadGate.similarity("Reply: GO-AHEAD, please!", "reply go ahead PLEASE"), 1e-9);
		}

		@Test
		@DisplayName("partial overlap is the Jaccard index of the word sets")
		void partialOverlap() {
			// {alpha, beta, gamma} vs {beta, gamma, delta}: 2 shared / 4 total
			assertEquals(0.5, GoAheadGate.similarity("alpha beta gamma", "beta gamma delta"), 1e-9);
		}
	}
}
