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

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Decides, per trial attempt, whether the run stopped at an approval
 * ("go-ahead") gate and which reply to send (SVY-21965). The reply comes from
 * the golden's recorded follow-ups, matched by the similarity of the question
 * they answered to the run's last assistant text; {@link #DEFAULT_REPLY} is
 * used when no golden entry matches. Pure logic: no I/O, no HTTP, no logging.
 * One instance per attempt.
 */
final class GoAheadGate {

	/** Reply sent when no golden follow-up matches the question. */
	static final String DEFAULT_REPLY = "go"; //$NON-NLS-1$

	/**
	 * Minimum number of replies allowed per attempt (raised to the golden's
	 * follow-up count).
	 */
	static final int MAX_REPLIES = 3;

	/** Minimum Jaccard similarity for a golden follow-up to be chosen. */
	static final double MIN_SIMILARITY = 0.3;

	/** Only the last this-many characters of a text are looked at. */
	static final int TAIL_LENGTH = 1500;

	/** Words shorter than this are ignored when comparing texts. */
	static final int MIN_WORD_LENGTH = 3;

	private static final List<String> APPROVAL_PHRASES = List.of("go-ahead", "go ahead", "reply \"go\"", "reply with", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
			"say \"go\"", "approve", "approval", "confirm", "ok to proceed", "shall i proceed", "want me to proceed", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
			"before the build"); //$NON-NLS-1$

	/**
	 * The approval phrases as whole-word patterns: "confirm" must not match
	 * "confirmed" (build 120: a finished review said "the property name wasn't
	 * confirmed", was taken for a request and answered with "go").
	 */
	private static final List<Pattern> APPROVAL_CUES = APPROVAL_PHRASES.stream().map(GoAheadGate::wholePhrase).toList();

	/** A blank line between two paragraphs. */
	private static final Pattern PARAGRAPH_BREAK = Pattern.compile("\\R\\s*\\R"); //$NON-NLS-1$

	/**
	 * Words that mark a commit gate or a finished run's report. A text that
	 * contains one is never answered, so the harness never approves a commit.
	 */
	private static final Pattern COMMIT_CUE = Pattern
			.compile("\\b(commit|commits|committed|committing|push|pushed|pushing)\\b"); //$NON-NLS-1$

	/** Phrases a finished run uses to report that the work passed review. */
	private static final List<String> COMPLETION_CUES = List.of("reviewer passed", "review passed", "passed the review", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			"passed review"); //$NON-NLS-1$

	private final List<SessionTranscript.FollowUp> golden;
	private final Set<Integer> used = new HashSet<>();
	private final int cap;
	private int answered;
	private boolean finished;

	/**
	 * @param golden the golden's follow-ups; {@code null} or empty means default
	 *               reply only
	 */
	GoAheadGate(List<SessionTranscript.FollowUp> golden) {
		this.golden = golden == null ? List.of() : new ArrayList<>(golden);
		this.cap = Math.max(MAX_REPLIES, this.golden.size());
	}

	/**
	 * @param lastAssistantText the run's last assistant text (may be {@code null})
	 * @return the reply to send now, or empty when the run did not stop at a gate
	 *         or the budget is used up
	 */
	Optional<String> nextReply(String lastAssistantText) {
		if (finished || answered >= cap || lastAssistantText == null || lastAssistantText.isBlank()) {
			return Optional.empty();
		}
		if (reportsCompletionOrCommit(lastAssistantText)) {
			finished = true;
			return Optional.empty();
		}
		if (!asksForApproval(lastAssistantText)) {
			return Optional.empty();
		}
		String reply = DEFAULT_REPLY;
		int best = -1;
		double bestScore = 0;
		for (int i = 0; i < golden.size(); i++) {
			if (used.contains(i)) {
				continue;
			}
			double score = similarity(golden.get(i).question(), lastAssistantText);
			if (score > bestScore) {
				bestScore = score;
				best = i;
			}
		}
		if (best >= 0 && bestScore >= MIN_SIMILARITY) {
			used.add(best);
			reply = golden.get(best).reply();
		}
		answered++;
		return Optional.of(reply);
	}

	/** @return the number of replies handed out so far */
	int answered() {
		return answered;
	}

	/**
	 * @return whether the run has reported completion (a commit question or a
	 *         passed review); once true, no further reply is given
	 */
	boolean finished() {
		return finished;
	}

	private static boolean reportsCompletionOrCommit(String text) {
		String tail = tail(text).toLowerCase(Locale.ROOT);
		if (COMMIT_CUE.matcher(tail).find()) {
			return true;
		}
		for (String cue : COMPLETION_CUES) {
			if (tail.contains(cue)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * A run asks for approval when its last paragraph contains an approval phrase
	 * as whole words or ends with a question mark. Only the last paragraph counts:
	 * a finished report mentions words such as "confirmed" in its body, while a gate
	 * ends with its request.
	 */
	private static boolean asksForApproval(String text) {
		String last = lastParagraph(tail(text)).toLowerCase(Locale.ROOT);
		for (Pattern cue : APPROVAL_CUES) {
			if (cue.matcher(last).find()) {
				return true;
			}
		}
		return last.stripTrailing().endsWith("?"); //$NON-NLS-1$
	}

	private static Pattern wholePhrase(String phrase) {
		return Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(phrase) + "(?![\\p{L}\\p{N}])"); //$NON-NLS-1$ //$NON-NLS-2$
	}

	/** @return the text after the last blank line (the whole text without one) */
	static String lastParagraph(String text) {
		String trimmed = text.stripTrailing();
		int start = 0;
		Matcher breaks = PARAGRAPH_BREAK.matcher(trimmed);
		while (breaks.find()) {
			start = breaks.end();
		}
		return trimmed.substring(start);
	}

	private static String tail(String text) {
		return text.length() > TAIL_LENGTH ? text.substring(text.length() - TAIL_LENGTH) : text;
	}

	/**
	 * Jaccard index of the word sets of the last {@link #TAIL_LENGTH} characters of
	 * both texts (lower-cased, split on non-letter/digit, short words dropped).
	 */
	static double similarity(String a, String b) {
		Set<String> wa = words(a);
		Set<String> wb = words(b);
		if (wa.isEmpty() || wb.isEmpty()) {
			return 0;
		}
		Set<String> intersection = new HashSet<>(wa);
		intersection.retainAll(wb);
		int union = wa.size() + wb.size() - intersection.size();
		return (double) intersection.size() / union;
	}

	private static Set<String> words(String text) {
		Set<String> result = new HashSet<>();
		if (text == null) {
			return result;
		}
		for (String w : tail(text).toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) { //$NON-NLS-1$
			if (w.length() >= MIN_WORD_LENGTH) {
				result.add(w);
			}
		}
		return result;
	}
}
