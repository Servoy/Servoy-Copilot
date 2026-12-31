package com.servoy.eclipse.developer.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;


import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.servoy.eclipse.developer.mcp.services.ServoyScriptResolver;
import com.servoy.eclipse.model.extensions.IServoyModel;
import com.servoy.eclipse.model.nature.ServoyProject;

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

	// ---- the workspace and the Servoy model are mocked through the seams of the resolver ----

	private IWorkspaceRoot root;
	private IServoyModel model;
	private ServoyScriptResolver mocked;

	@BeforeEach
	public void setUpMocks() {
		root = mock(IWorkspaceRoot.class);
		model = mock(IServoyModel.class);
		mocked = new ServoyScriptResolver() {
			@Override
			IWorkspaceRoot getWorkspaceRoot() {
				return root;
			}

			@Override
			IServoyModel getServoyModel() {
				return model;
			}
		};
	}

	/** An open project named {@code name} that has no forms, no scopes and no files. */
	private static IProject emptyProject(String name) {
		IProject project = mock(IProject.class);
		when(project.getName()).thenReturn(name);
		when(project.isOpen()).thenReturn(true);
		when(project.exists()).thenReturn(true);
		IFile missing = mock(IFile.class);
		when(missing.exists()).thenReturn(false);
		when(project.getFile(anyString())).thenReturn(missing);
		IFolder noFolder = mock(IFolder.class);
		when(noFolder.exists()).thenReturn(false);
		when(project.getFolder(anyString())).thenReturn(noFolder);
		return project;
	}

	private static IFile existingFile() {
		IFile file = mock(IFile.class);
		when(file.exists()).thenReturn(true);
		return file;
	}

	private ServoyProject activeProject(IProject project) {
		ServoyProject servoyProject = mock(ServoyProject.class);
		when(servoyProject.getProject()).thenReturn(project);
		when(model.getActiveProject()).thenReturn(servoyProject);
		return servoyProject;
	}

	@Test
	public void testResolveScript_withModuleOfAnUnknownProjectIsNull() {
		IProject missing = mock(IProject.class);
		when(missing.exists()).thenReturn(false);
		when(root.getProject("explicitModule")).thenReturn(missing);

		assertNull(mocked.resolveScript("myform", "explicitModule"));
	}

	@Test
	public void testResolveScript_withModuleFindsTheFormOfThatModule() {
		IProject module = emptyProject("explicitModule");
		IFile form = existingFile();
		when(module.getFile("forms/myform.js")).thenReturn(form);
		when(root.getProject("explicitModule")).thenReturn(module);

		assertSame(form, mocked.resolveScript("myform", "explicitModule"));
	}

	@Test
	public void testResolveScript_jsSuffixWithModuleIsStripped() {
		IProject module = emptyProject("aModule");
		IFile form = existingFile();
		when(module.getFile("forms/myform.js")).thenReturn(form);
		when(root.getProject("aModule")).thenReturn(module);

		assertSame(form, mocked.resolveScript("myform.js", "aModule"));
	}

	@Test
	public void testResolveScript_withModuleDoesNotLookInTheOtherModules() {
		IProject module = emptyProject("explicitModule");
		when(root.getProject("explicitModule")).thenReturn(module);

		assertNull(mocked.resolveScript("myform", "explicitModule"));
		verify(model, never()).getModulesOfActiveProject();
	}

	@Test
	public void testResolveScript_withoutModuleFindsTheScopeOfTheActiveSolution() {
		IProject active = emptyProject("crm");
		IFile scope = existingFile();
		when(active.getFile("scopes/someForm.js")).thenReturn(scope);
		activeProject(active);

		assertSame(scope, mocked.resolveScript("someForm", null));
	}

	@Test
	public void testResolveScript_withoutModuleFallsBackToTheModulesOfTheActiveSolution() {
		IProject active = emptyProject("crm");
		activeProject(active);
		IProject module = emptyProject("crm_module");
		IFile form = existingFile();
		when(module.getFile("forms/someForm.js")).thenReturn(form);
		ServoyProject moduleProject = mock(ServoyProject.class);
		when(moduleProject.getProject()).thenReturn(module);
		when(model.getModulesOfActiveProject()).thenReturn(new ServoyProject[] { moduleProject });

		assertSame(form, mocked.resolveScript("someForm", null));
	}

	@Test
	public void testBuildNotFoundMessage_withoutModuleNamesTheActiveSolutionAndItsModules() {
		activeProject(emptyProject("crm"));
		ServoyProject moduleProject = mock(ServoyProject.class);
		IProject crm = emptyProject("crm_module");
		when(moduleProject.getProject()).thenReturn(crm);
		when(model.getModulesOfActiveProject()).thenReturn(new ServoyProject[] { moduleProject });

		String message = mocked.buildNotFoundMessage("someScript", null);

		assertTrue(message.startsWith("Script not found: 'someScript' in active solution 'crm' and its modules [crm_module]."),
				message);
	}

	@Test
	public void testBuildNotFoundMessage_blankModuleIsTreatedAsNoModule() {
		activeProject(emptyProject("crm"));

		String message = mocked.buildNotFoundMessage("someScript", "   ");

		assertTrue(message.contains("in active solution 'crm'"), message);
	}

	@Test
	public void testBuildNotFoundMessage_withoutAnActiveSolutionSaysSo() {
		when(model.getActiveProject()).thenReturn(null);

		String message = mocked.buildNotFoundMessage("someScript", null);

		assertTrue(message.contains("no active Servoy solution found"), message);
	}

	@Test
	public void testResolveProject_explicitModuleIsLookedUpInTheWorkspace() {
		IProject project = emptyProject("crm");
		when(root.getProject("crm")).thenReturn(project);

		assertSame(project, mocked.resolveProject("crm"));
	}

	@Test
	public void testResolveProject_unknownExplicitModuleIsNull() {
		IProject missing = mock(IProject.class);
		when(missing.exists()).thenReturn(false);
		when(root.getProject("nonExistentProject_XYZ")).thenReturn(missing);

		assertNull(mocked.resolveProject("nonExistentProject_XYZ"));
	}

	@Test
	public void testResolveProject_nullModuleIsTheActiveSolution() {
		IProject active = emptyProject("crm");
		activeProject(active);

		assertSame(active, mocked.resolveProject((String) null));
	}

	@Test
	public void testResolveProject_noActiveSolutionIsNull() {
		when(model.getActiveProject()).thenReturn(null);

		assertNull(mocked.resolveProject((String) null));
	}
}
