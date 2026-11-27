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
package com.servoy.eclipse.developer.mcp.annotations;

import static java.lang.annotation.ElementType.METHOD;
import static java.lang.annotation.RetentionPolicy.RUNTIME;

import java.lang.annotation.Retention;
import java.lang.annotation.Target;

/**
 * Marks a method on an {@link McpServer}-annotated class as an MCP tool.
 */
@Retention(RUNTIME)
@Target(METHOD)
public @interface Tool
{
	/** The tool name exposed to MCP clients. Defaults to the method name if blank. */
	String name() default "";

	/** Human-readable description shown to the AI client. */
	String description();

	/** JSON Schema root type for the tool's input. */
	String type() default "object";

	/**
	 * SVY-21784: when {@code true}, the result is ALSO returned as MCP {@code structuredContent}, next to the
	 * unchanged text part (the prose stays byte-identical, so a client that reads only the text sees no difference):
	 * <ul>
	 * <li>a text that is a single JSON object -> that object;</li>
	 * <li>a text that starts with {@code "Error"} -> {@code {"status":"error","diagnostic":{code,message,retryable}}};</li>
	 * <li>anything else (an array, malformed JSON, plain prose) -> text only.</li>
	 * </ul>
	 * {@code isError} is NOT set - that is a separate step. Opt-in per tool, default off.
	 */
	boolean structuredJson() default false;
}
