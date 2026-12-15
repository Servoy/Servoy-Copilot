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
 * Machine-readable category of a tool failure, carried as diagnostic.code in the error structuredContent. Names follow the
 * AssistAI upstream diagnostic codes where one exists.
 */
public enum DiagnosticCode
{
	/** A named object (project, solution, form, file, ...) does not exist. */
	RESOURCE_NOT_FOUND,
	/** The target of a create/rename already exists. */
	RESOURCE_ALREADY_EXISTS,
	/** A parameter is missing, unknown or has an invalid value. */
	INVALID_ARGUMENT,
	/** The tool needs an active solution and there is none. */
	NO_ACTIVE_SOLUTION,
	/** The current state does not allow the operation (nothing staged, not mapped to git, ...). */
	PRECONDITION_FAILED,
	/** Any other failure. */
	INTERNAL_ERROR
}
