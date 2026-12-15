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
package com.servoy.eclipse.developer.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import com.servoy.eclipse.core.IDeveloperServoyModel;
import com.servoy.eclipse.core.ServoyModelManager;
import com.servoy.eclipse.model.ServoyModelFinder;
import com.servoy.eclipse.model.nature.ServoyProject;
import com.servoy.eclipse.model.test.TestTarget;
import com.servoy.j2db.FlattenedSolution;
import com.servoy.j2db.persistence.Form;
import com.servoy.j2db.persistence.ScriptMethod;
import com.servoy.j2db.persistence.Solution;

/**
 * SVY-21857: runTestMethod must launch a method-level target for a form /
 * global scope, so only the one named test runs, and must match the result by
 * exact name. Servoy core is mocked at the boundary.
 */
class JSUnitRunnerServiceSingleMethodTest {
	private final Solution solution = mock(Solution.class);
	private final ServoyProject project = mock(ServoyProject.class);
	private final FlattenedSolution flattened = mock(FlattenedSolution.class);
	private final Form form = mock(Form.class);
	private final ScriptMethod method = mock(ScriptMethod.class);

	/** Records the target instead of launching a client. */
	private static final class CapturingRunner extends JSUnitRunnerService {
		TestTarget target;
		final List<String> targets = new ArrayList<>();

		@Override
		RunResult runForTarget(TestTarget t, int timeoutSeconds) {
			target = t;
			targets.add(t.convertToString());
			return new RunResult(null, false);
		}

		@Override
		protected ServoyProject[] getProjectsToCheckForErrors() {
			return new ServoyProject[0];
		}
	}

	@BeforeEach
	void stubSolution() {
		when(solution.getName()).thenReturn("sol");
		when(solution.getForms(null, true)).thenReturn(Collections.emptyIterator());
		when(project.getSolution()).thenReturn(solution);
		when(project.getEditingFlattenedSolution()).thenReturn(flattened);
		when(form.getName()).thenReturn("f");
		when(method.getName()).thenReturn("testFoo");
	}

	/**
	 * Runs runTestMethod and returns the target the service would have launched, as
	 * TestTarget.convertToString().
	 */
	private String launched(String testMethodName, String scopeOrAll) {
		IDeveloperServoyModel model = mock(IDeveloperServoyModel.class);
		when(model.getActiveProject()).thenReturn(project);
		ServoyModelManager manager = mock(ServoyModelManager.class);
		when(manager.getServoyModel()).thenReturn(model);
		CapturingRunner runner = new CapturingRunner();
		try (MockedStatic<ServoyModelManager> managers = mockStatic(ServoyModelManager.class);
				MockedStatic<ServoyModelFinder> finder = mockStatic(ServoyModelFinder.class)) {
			managers.when(ServoyModelManager::getServoyModelManager).thenReturn(manager);
			finder.when(ServoyModelFinder::getServoyModel).thenReturn(model);
			runner.runTestMethod(testMethodName, scopeOrAll, 30);
		}
		return runner.target.convertToString();
	}

	/**
	 * Runs the calls on ONE service instance and returns every target it would have
	 * launched, in order.
	 */
	private List<String> sequence(Consumer<JSUnitRunnerService> calls) {
		IDeveloperServoyModel model = mock(IDeveloperServoyModel.class);
		when(model.getActiveProject()).thenReturn(project);
		ServoyModelManager manager = mock(ServoyModelManager.class);
		when(manager.getServoyModel()).thenReturn(model);
		CapturingRunner runner = new CapturingRunner();
		try (MockedStatic<ServoyModelManager> managers = mockStatic(ServoyModelManager.class);
				MockedStatic<ServoyModelFinder> finder = mockStatic(ServoyModelFinder.class)) {
			managers.when(ServoyModelManager::getServoyModelManager).thenReturn(manager);
			finder.when(ServoyModelFinder::getServoyModel).thenReturn(model);
			calls.accept(runner);
		}
		return runner.targets;
	}

	@Test
	@DisplayName("a single-test run and a whole form/scope run on the same service do not leak into each other")
	void singleAndWholeRunDoNotLeak() {
		when(flattened.getForm("f")).thenReturn(form);
		when(form.getScriptMethod("testFoo")).thenReturn(method);
		when(flattened.getScriptMethod("_scope", "testFoo")).thenReturn(method);

		List<String> targets = sequence(s -> {
			s.runTests("f", 30);
			s.runTestMethod("testFoo", "f", 30);
			s.runTests("f", 30);
			s.runTests("_scope", 30);
			s.runTestMethod("testFoo", "_scope", 30);
			s.runTests("_scope", 30);
		});

		assertEquals(List.of("2|sol|f", "4|sol|f|testFoo", "2|sol|f", "3|sol|sol|_scope", "5|sol|_scope|testFoo",
				"3|sol|sol|_scope"), targets);
	}

	@Test
	@DisplayName("a form scope and an existing method become a form+method target")
	void formWithMethod() {
		when(flattened.getForm("f")).thenReturn(form);
		when(form.getScriptMethod("testFoo")).thenReturn(method);

		assertEquals("4|sol|f|testFoo", launched(" testFoo ", "f"));
	}

	@Test
	@DisplayName("a global scope (file name) and an existing method become a scope+method target")
	void scopeWithMethod() {
		when(flattened.getScriptMethod("_scope", "testFoo")).thenReturn(method);

		assertEquals("5|sol|_scope|testFoo", launched("testFoo", "_scope.js"));
	}

	@Test
	@DisplayName("a name that is not a method of the form or scope keeps the wide target")
	void unknownMethodKeepsWideTarget() {
		when(flattened.getForm("f")).thenReturn(form);

		assertEquals("2|sol|f", launched("testNope", "f"));
		assertEquals("3|sol|sol|_scope", launched("testNope", "_scope"));
	}

	@Test
	@DisplayName("ALL, null and a module name keep the wide target")
	void allNullAndModuleKeepWideTarget() {
		Solution module = mock(Solution.class);
		when(module.getName()).thenReturn("mod");
		when(flattened.getModules()).thenReturn(new Solution[] { module });

		assertEquals("1|sol|sol", launched("testFoo", "ALL"));
		assertEquals("1|sol|sol", launched("testFoo", null));
		assertEquals("1|sol|mod", launched("testFoo", "mod"));
	}

	@Test
	@DisplayName("matchByName is exact: testFoo never returns testFooBar")
	void exactNameMatch() {
		org.eclipse.dltk.testing.model.ITestCaseElement foo = testCase("testFoo");
		org.eclipse.dltk.testing.model.ITestCaseElement fooBar = testCase("testFooBar");

		List<org.eclipse.dltk.testing.model.ITestCaseElement> matches = JSUnitRunnerService
				.matchByName(List.of(fooBar, foo), " testFoo ");

		assertEquals(1, matches.size());
		assertSame(foo, matches.get(0));
	}

	private static org.eclipse.dltk.testing.model.ITestCaseElement testCase(String name) {
		org.eclipse.dltk.testing.model.ITestCaseElement c = mock(org.eclipse.dltk.testing.model.ITestCaseElement.class);
		when(c.getTestName()).thenReturn(name);
		return c;
	}
}
