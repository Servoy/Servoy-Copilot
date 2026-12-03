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

package com.servoy.eclipse.opencode.skilltest.outcome;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The form-member diagnostic of {@link PersistOutcomeChecker} (SVY-21659): a form
 * variable or method is looked up in {@code forms/<form>.js}, not a global
 * {@code <scope>.js}, so a missing one no longer reads "not in null.js".
 */
class PersistOutcomeCheckerFormMemberTest {

	/** The greeting.js the agent wrote in the local greeting-form-and-cypress-test run. */
	private static final String GREETING_JS = "/**\n * @type {String}\n *\n * @private\n" //$NON-NLS-1$
			+ " * @properties={typeid:35,uuid:\"063A2C1C-5356-4C94-9693-60D9C3C8659B\"}\n */\n" //$NON-NLS-1$
			+ "var nameInput = '';\n\n" //$NON-NLS-1$
			+ "/**\n * @param {JSEvent} event\n */\n" //$NON-NLS-1$
			+ "function onGreet(event) {\n\tvar local = 1;\n\telements.lbl_greeting.text = 'Hello, ' + nameInput;\n}\n"; //$NON-NLS-1$

	@Test
	@DisplayName("a name-less scriptvariable matches any top-level var of the form file")
	void anyVariable() {
		assertTrue(PersistOutcomeChecker.declaresMember(GREETING_JS, PersistKind.SCRIPTVARIABLE, null));
	}

	@Test
	@DisplayName("a named variable or method matches only its own top-level declaration")
	void namedMembers() {
		assertTrue(PersistOutcomeChecker.declaresMember(GREETING_JS, PersistKind.SCRIPTVARIABLE, "nameInput")); //$NON-NLS-1$
		assertTrue(PersistOutcomeChecker.declaresMember(GREETING_JS, PersistKind.SCRIPTMETHOD, "onGreet")); //$NON-NLS-1$
		assertFalse(PersistOutcomeChecker.declaresMember(GREETING_JS, PersistKind.SCRIPTVARIABLE, "onGreet"), //$NON-NLS-1$
				"a function is not a variable");
		assertFalse(PersistOutcomeChecker.declaresMember(GREETING_JS, PersistKind.SCRIPTVARIABLE, "nameInp"), //$NON-NLS-1$
				"a prefix is not the name");
	}

	@Test
	@DisplayName("an indented local var inside a method body is not a form variable")
	void localVarIsNotAFormVariable() {
		assertFalse(PersistOutcomeChecker.declaresMember(GREETING_JS, PersistKind.SCRIPTVARIABLE, "local")); //$NON-NLS-1$
		String onlyLocals = "function f() {\n\tvar a = 1;\n}\n"; //$NON-NLS-1$
		assertFalse(PersistOutcomeChecker.declaresMember(onlyLocals, PersistKind.SCRIPTVARIABLE, null));
	}

	@Test
	@DisplayName("no text or no declaration: not declared")
	void notDeclared() {
		assertFalse(PersistOutcomeChecker.declaresMember(null, PersistKind.SCRIPTVARIABLE, null));
		assertFalse(PersistOutcomeChecker.declaresMember("", PersistKind.SCRIPTMETHOD, null)); //$NON-NLS-1$
	}

	@Test
	@DisplayName("a Result built without the stale-model flag does not ask for a reload")
	void resultDefaultsToNoReload() {
		assertFalse(new PersistOutcomeChecker.Result(false, "- missing", java.util.List.of()).staleModelSuspected()); //$NON-NLS-1$
		assertTrue(new PersistOutcomeChecker.Result(false, "- missing", java.util.List.of(), true).staleModelSuspected()); //$NON-NLS-1$
	}

	@Test
	@DisplayName("the verdict names forms/<form>.js and says when the file declares what the model lacks")
	void messages() {
		assertEquals("missing from the editing model, but forms/greeting.js on disk declares it (model not reloaded from disk yet?)", //$NON-NLS-1$
				PersistOutcomeChecker.formMemberMessage("greeting", PersistOutcomeChecker.FORM_FILE_DECLARES)); //$NON-NLS-1$
		assertEquals("missing: not in the model and not in forms/greeting.js on disk", //$NON-NLS-1$
				PersistOutcomeChecker.formMemberMessage("greeting", "present, member NOT declared")); //$NON-NLS-1$ //$NON-NLS-2$
		assertFalse(PersistOutcomeChecker.formMemberMessage("greeting", "absent (/aiTestSolution/forms/greeting.js)") //$NON-NLS-1$ //$NON-NLS-2$
				.contains("null.js"));
	}
}
