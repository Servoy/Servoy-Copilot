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

/**
 * Why a tool could not do what was asked, in a form a caller can branch on instead of reading prose.
 * <p>
 * SVY-21784. The names follow the AssistAI upstream {@code DiagnosticCode} (commit a6dc32d) so a later sync
 * diffs against names it recognises; only the codes this bundle actually emits are declared. Add an upstream
 * code here when a tool starts to use it, never a new name for an existing meaning.
 * </p>
 */
public enum DiagnosticCode
{
	/** No resource of that name, or no project / solution / media of that name. */
	RESOURCE_NOT_FOUND,

	/** The destination of a create, rename or move is already occupied. */
	RESOURCE_ALREADY_EXISTS,

	/**
	 * A parameter is missing, malformed or out of range. Not an upstream code: upstream rejects bad input with
	 * INVALID_RANGE or a per-case code, while our tools report all of it as one "Error: ..." sentence.
	 */
	INVALID_PARAMETER,

	/** The tool needs an active Servoy solution and none is active. Servoy-specific, not an upstream code. */
	NO_ACTIVE_SOLUTION,

	/** Anything unclassified. The message carries what is known. */
	INTERNAL_ERROR
}
