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
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Summarises what an agent session was doing when the skill-test watchdog stopped
 * it (SVY-21659). A stopped replay never reaches the normal export/verify path, so
 * without this the CI report only says "timed out" and gives no clue whether the
 * agent was stuck in one slow tool call (e.g. a Cypress run), looping on a failing
 * step, or waiting on a subagent. Pure: works on a session export JSON, so it is
 * unit-tested without a server.
 */
final class StoppedSessionSnapshot {

	/** How many of the most recent tool calls are listed. */
	static final int MAX_CALLS = 8;

	/** Input keys that best describe a tool call, in order of preference. */
	private static final String[] DETAIL_KEYS = { "command", "filePath", "path", "pattern", "url", "code", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
			"description" }; //$NON-NLS-1$

	private static final int DETAIL_MAX = 120;
	private static final int TEXT_MAX = 300;

	/** A subagent session started from the summarised session. */
	record SubagentRef(String sessionId, String agent) {
	}

	private record ToolStep(String tool, String status, String detail, String agent, long startedMs, long endedMs) {
	}

	private StoppedSessionSnapshot() {
	}

	/**
	 * @param export   the session export ({@code { info, messages:[{ info, parts }] }})
	 * @param nowMs    the stop time, epoch milliseconds
	 * @param maxCalls how many of the most recent tool calls to list
	 * @return human-readable lines (never {@code null}, never empty)
	 */
	static List<String> summarize(JsonNode export, long nowMs, int maxCalls) {
		List<String> lines = new ArrayList<>();
		JsonNode messages = export != null ? export.get("messages") : null; //$NON-NLS-1$
		if (messages == null || !messages.isArray()) {
			lines.add("no messages in the session export"); //$NON-NLS-1$
			return lines;
		}
		List<ToolStep> steps = new ArrayList<>();
		long lastActivity = 0L;
		String lastText = null;
		String lastAgent = null;
		for (JsonNode message : messages) {
			JsonNode info = message.get("info"); //$NON-NLS-1$
			String agent = text(info, "agent"); //$NON-NLS-1$
			if (agent == null) {
				agent = text(message, "agent"); //$NON-NLS-1$
			}
			if (agent != null) {
				lastAgent = agent;
			}
			JsonNode messageTime = info != null ? info.get("time") : null; //$NON-NLS-1$
			lastActivity = Math.max(lastActivity, Math.max(millis(messageTime, "created"), millis(messageTime, "completed"))); //$NON-NLS-1$ //$NON-NLS-2$
			for (JsonNode part : parts(message)) {
				String type = text(part, "type"); //$NON-NLS-1$
				if ("text".equals(type)) { //$NON-NLS-1$
					String t = text(part, "text"); //$NON-NLS-1$
					if (t != null && !t.isBlank()) {
						lastText = t;
					}
					continue;
				}
				if (!"tool".equals(type) && !(type == null && part.has("tool"))) { //$NON-NLS-1$ //$NON-NLS-2$
					continue;
				}
				JsonNode state = part.get("state"); //$NON-NLS-1$
				JsonNode time = part.get("time"); //$NON-NLS-1$
				long start = millis(time, "ran"); //$NON-NLS-1$
				if (start == 0L) {
					start = millis(time, "created"); //$NON-NLS-1$
				}
				long end = millis(time, "completed"); //$NON-NLS-1$
				lastActivity = Math.max(lastActivity, Math.max(start, end));
				String tool = text(part, "tool"); //$NON-NLS-1$
				if (tool == null) {
					tool = text(part, "name"); //$NON-NLS-1$
				}
				steps.add(new ToolStep(tool, text(state, "status"), detail(state != null ? state.get("input") : null), //$NON-NLS-1$ //$NON-NLS-2$
						agent, start, end));
			}
		}
		StringBuilder head = new StringBuilder().append(messages.size()).append(" message(s), ").append(steps.size()) //$NON-NLS-1$
				.append(" tool call(s)"); //$NON-NLS-1$
		if (lastAgent != null) {
			head.append(", last agent ").append(lastAgent); //$NON-NLS-1$
		}
		if (lastActivity > 0L) {
			head.append(", last activity ").append(seconds(nowMs - lastActivity)).append("s before the stop"); //$NON-NLS-1$ //$NON-NLS-2$
		}
		lines.add(head.toString());
		for (int i = Math.max(0, steps.size() - maxCalls); i < steps.size(); i++) {
			ToolStep s = steps.get(i);
			StringBuilder line = new StringBuilder("  #").append(i + 1).append(" [") //$NON-NLS-1$ //$NON-NLS-2$
					.append(s.status() != null ? s.status() : "?").append("] ").append(s.tool()); //$NON-NLS-1$ //$NON-NLS-2$
			if (s.detail() != null) {
				line.append(' ').append(s.detail());
			}
			if (s.agent() != null) {
				line.append(" (").append(s.agent()).append(')'); //$NON-NLS-1$
			}
			if (s.startedMs() > 0L && s.endedMs() > 0L) {
				line.append(", took ").append(seconds(s.endedMs() - s.startedMs())).append('s'); //$NON-NLS-1$
			} else if (s.startedMs() > 0L) {
				line.append(", running for ").append(seconds(nowMs - s.startedMs())).append('s'); //$NON-NLS-1$
			}
			lines.add(line.toString());
		}
		if (lastText != null) {
			lines.add("last text: " + oneLine(lastText, TEXT_MAX)); //$NON-NLS-1$
		}
		return lines;
	}

	/**
	 * @param export the session export
	 * @param max    how many to return
	 * @return the most recently started subagent sessions (newest last), read from
	 *         the {@code subagent}/{@code task} tool parts' {@code state.metadata.sessionID}
	 */
	static List<SubagentRef> recentSubagents(JsonNode export, int max) {
		List<SubagentRef> all = new ArrayList<>();
		JsonNode messages = export != null ? export.get("messages") : null; //$NON-NLS-1$
		if (messages == null || !messages.isArray()) {
			return all;
		}
		for (JsonNode message : messages) {
			for (JsonNode part : parts(message)) {
				// The tool name is in "tool" in older exports and in "name" in the opencode 2.x
				// export (build 113: no subagent was found, so the hung Reviewer was never logged).
				String tool = text(part, "tool"); //$NON-NLS-1$
				if (tool == null) {
					tool = text(part, "name"); //$NON-NLS-1$
				}
				if (!"subagent".equals(tool) && !"task".equals(tool)) { //$NON-NLS-1$ //$NON-NLS-2$
					continue;
				}
				JsonNode state = part.get("state"); //$NON-NLS-1$
				JsonNode metadata = state != null ? state.get("metadata") : null; //$NON-NLS-1$
				String sessionId = text(metadata, "sessionID"); //$NON-NLS-1$
				if (sessionId != null && all.stream().noneMatch(r -> r.sessionId().equals(sessionId))) {
					all.add(new SubagentRef(sessionId, text(state.get("input"), "agent"))); //$NON-NLS-1$ //$NON-NLS-2$
				}
			}
		}
		return all.size() <= max ? all : new ArrayList<>(all.subList(all.size() - max, all.size()));
	}

	private static Iterable<JsonNode> parts(JsonNode message) {
		JsonNode parts = message.get("parts"); //$NON-NLS-1$
		if (parts == null || !parts.isArray()) {
			parts = message.get("content"); //$NON-NLS-1$
		}
		return parts != null && parts.isArray() ? parts : List.of();
	}

	private static String detail(JsonNode input) {
		if (input == null || !input.isObject()) {
			return null;
		}
		String agent = text(input, "agent"); //$NON-NLS-1$
		if (agent != null) {
			String description = text(input, "description"); //$NON-NLS-1$
			return oneLine(description != null ? agent + ": " + description : agent, DETAIL_MAX); //$NON-NLS-1$
		}
		for (String key : DETAIL_KEYS) {
			String value = text(input, key);
			if (value != null && !value.isBlank()) {
				return oneLine(value, DETAIL_MAX);
			}
		}
		return null;
	}

	static String oneLine(String s, int max) {
		String flat = s.replaceAll("\\s+", " ").trim(); //$NON-NLS-1$ //$NON-NLS-2$
		return flat.length() <= max ? flat : flat.substring(0, max - 3) + "..."; //$NON-NLS-1$
	}

	private static long seconds(long millis) {
		return Math.max(0L, millis) / 1000L;
	}

	private static long millis(JsonNode node, String field) {
		JsonNode v = node != null ? node.get(field) : null;
		return v != null && v.isNumber() ? v.asLong() : 0L;
	}

	private static String text(JsonNode node, String field) {
		JsonNode v = node != null ? node.get(field) : null;
		return v != null && v.isTextual() ? v.asText() : null;
	}
}
