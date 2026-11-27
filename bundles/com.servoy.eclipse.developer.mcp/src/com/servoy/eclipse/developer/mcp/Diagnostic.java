/*
 This file belongs to the Servoy development and deployment environment, Copyright (C) 2026 Servoy BV

 This program is free software; you can redistribute it and/or modify it under
 the terms of the GNU Affero General Public License as published by the Free
 Software Foundation; either version 3 of the License, or (at your option) any
 later version.

 This program is distributed in the hope that it will be useful, but WITHOUT
 ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 FOR A PARTICULAR PURPOSE. See the GNU Affero General Public License for more details.

 You should have received a copy of the GNU Affero General Public License along
 with this program; if not, see http://www.gnu.org/licenses or write to the Free
 Software Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301 USA.
*/
package com.servoy.eclipse.developer.mcp;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One thing that went wrong, as a field a client can branch on (SVY-21784). Same shape as the AssistAI
 * upstream {@code Diagnostic} (commit a6dc32d): a code, a readable message, and whether repeating the same call
 * could plausibly succeed.
 *
 * @param retryable a hint for the caller's control flow, not a promise
 */
public record Diagnostic(DiagnosticCode code, String message, boolean retryable)
{
	/** A diagnostic that will not change on a retry of the same call. */
	public static Diagnostic fatal(DiagnosticCode code, String message)
	{
		return new Diagnostic(code, message, false);
	}

	/** The JSON-object form carried in {@code structuredContent}. */
	public Map<String, Object> toMap()
	{
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("code", code.name());
		map.put("message", message);
		map.put("retryable", Boolean.valueOf(retryable));
		return map;
	}
}
