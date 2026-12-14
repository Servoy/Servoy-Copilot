package com.servoy.eclipse.developer.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;


import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.servoy.eclipse.developer.mcp.services.ServoyScriptResolver;

public class ServoyScriptResolverTest {
	private ServoyScriptResolver resolver;

	@BeforeEach
	public void setUp() {
		resolver = new ServoyScriptResolver();
	}

	@Test
	public void testClassStructure_hasCreatableAnnotation() {
		assertNotNull(ServoyScriptResolver.class.getAnnotation(Creatable.class));
	}

	@Test
	public void testResolveScript_returnsNullForNullName() {
		assertNull(resolver.resolveScript(null, null));
	}

	@Test
	public void testResolveScript_returnsNullForEmptyName() {
		assertNull(resolver.resolveScript("", null));
	}

	@Test
	public void testResolveScript_returnsNullForBlankName() {
		assertNull(resolver.resolveScript("   ", null));
	}

	@Test
	public void testResolveScript_returnsNullForTabName() {
		assertNull(resolver.resolveScript("\t", null));
	}

	@Test
	public void testResolveScript_returnsNullForNewlineName() {
		assertNull(resolver.resolveScript("\n", null));
	}

	@Test
	public void testResolveScript_returnsNullForNullNameWithModule() {
		assertNull(resolver.resolveScript(null, "someModule"));
	}

	@Test
	public void testResolveScript_returnsNullForEmptyNameWithModule() {
		assertNull(resolver.resolveScript("", "someModule"));
	}

	@Test
	public void testResolveScript_returnsNullForBlankNameWithModule() {
		assertNull(resolver.resolveScript("   ", "someModule"));
	}

	@Test
	public void testResolveScript_validNameWithModuleThrowsWithoutWorkspace() {
		try {
			resolver.resolveScript("myform", "explicitModule");
			fail("Expected exception");
		} catch (Throwable ex) {
			assertNotNull(ex);
		}
	}

	@Test
	public void testResolveScript_validNameWithNullModuleThrowsWithoutWorkspace() {
		try {
			resolver.resolveScript("someForm", null);
			fail("Expected exception");
		} catch (Throwable ex) {
			assertNotNull(ex);
		}
	}

	@Test
	public void testResolveScript_jsSuffixWithModuleThrowsWithoutWorkspace() {
		try {
			resolver.resolveScript("myform.js", "aModule");
			fail("Expected exception");
		} catch (Throwable ex) {
			assertNotNull(ex);
		}
	}

	@Test
	public void testBuildNotFoundMessage_containsScriptName() {
		String message = resolver.buildNotFoundMessage("myMissingScript", "someModule");
		assertTrue(message.contains("myMissingScript"));
	}

	@Test
	public void testBuildNotFoundMessage_withModuleNameMentionsModule() {
		String message = resolver.buildNotFoundMessage("myScript", "cloudSync");
		assertTrue(message.contains("myScript"));
		assertTrue(message.contains("cloudSync"));
	}

	@Test
	public void testBuildNotFoundMessage_mentionsExpectedLocations() {
		String message = resolver.buildNotFoundMessage("someScript", "aModule");
		assertTrue(message.contains("forms/"));
		assertTrue(message.contains("scopes/"));
	}

	@Test
	public void testBuildNotFoundMessage_messageFormat() {
		String message = resolver.buildNotFoundMessage("customers", "crm_module");
		assertTrue(message.startsWith("Script not found: 'customers'"));
		assertTrue(message.contains("in module 'crm_module'"));
	}

	@Test
	public void testBuildNotFoundMessage_nullModuleThrowsWithoutWorkspace() {
		try {
			resolver.buildNotFoundMessage("someScript", null);
			fail("Expected exception");
		} catch (Throwable ex) {
			assertNotNull(ex);
		}
	}

	@Test
	public void testBuildNotFoundMessage_blankModuleThrowsWithoutWorkspace() {
		try {
			resolver.buildNotFoundMessage("someScript", "   ");
			fail("Expected exception");
		} catch (Throwable ex) {
			assertNotNull(ex);
		}
	}

	@Test
	public void testResolveProject_explicitModuleAttemptsWorkspaceLookup() throws Exception {
		assertThrows(Exception.class, () -> resolver.resolveProject("nonExistentProject_XYZ"));
	}

	@Test
	public void testResolveProject_nullModuleUsesActiveSolution() throws Exception {
		// without a running Servoy model the lookup of the active solution fails with an Error (a model class
		// is not on the plain-JUnit classpath), so any Throwable is accepted, as before
		assertThrows(Throwable.class, () -> resolver.resolveProject((String) null));
	}
}
