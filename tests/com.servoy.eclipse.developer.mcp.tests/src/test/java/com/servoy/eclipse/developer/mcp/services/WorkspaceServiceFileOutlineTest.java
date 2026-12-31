package com.servoy.eclipse.developer.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.runtime.IPath;
import org.junit.jupiter.api.Test;

import com.servoy.eclipse.developer.mcp.ResourceNotFoundException;
import com.servoy.eclipse.developer.mcp.services.WorkspaceService;
import com.servoy.eclipse.developer.mcp.services.WorkspaceService.OutlineEntry;

public class WorkspaceServiceFileOutlineTest {
	@Test
	public void testGetFileOutline_outlineEntryHasExpectedFields() {
		OutlineEntry entry = new OutlineEntry(42, "myFunction");
		assertEquals(42, entry.lineNumber());
		assertEquals("myFunction", entry.functionName());
	}

	@Test
	public void testGetFileOutline_outlineEntryEquality() {
		OutlineEntry a = new OutlineEntry(10, "init");
		OutlineEntry b = new OutlineEntry(10, "init");
		assertEquals(a, b);
	}

	@Test
	public void testGetFileOutline_outlineEntryToString() {
		OutlineEntry entry = new OutlineEntry(5, "calculate");
		String str = entry.toString();
		assertTrue(str.contains("5"));
		assertTrue(str.contains("calculate"));
	}

	/** A service whose workspace root hands out the given project for every project name. */
	private static WorkspaceService serviceWith(IProject project) {
		IWorkspaceRoot root = mock(IWorkspaceRoot.class);
		when(root.getProject(any())).thenReturn(project);
		return new WorkspaceService() {
			@Override
			protected IWorkspaceRoot getWorkspaceRoot() {
				return root;
			}
		};
	}

	private static IFile missingFile() {
		IFile file = mock(IFile.class);
		when(file.exists()).thenReturn(false);
		return file;
	}

	@Test
	public void testGetFileOutline_unknownProjectIsNotFound() {
		IProject project = mock(IProject.class);
		when(project.exists()).thenReturn(false);

		ResourceNotFoundException e = assertThrows(ResourceNotFoundException.class,
				() -> serviceWith(project).getFileOutline("anyProject", "test.js"));

		assertTrue(e.getMessage().contains("Project 'anyProject' not found"), e.getMessage());
	}

	@Test
	public void testGetFileOutline_nullProjectIsNotFound() {
		// the root answers null for a project name it does not know
		ResourceNotFoundException e = assertThrows(ResourceNotFoundException.class,
				() -> serviceWith(null).getFileOutline(null, "test.js"));

		assertTrue(e.getMessage().contains("not found"), e.getMessage());
	}

	@Test
	public void testGetFileOutline_closedProjectIsReported() {
		IProject project = mock(IProject.class);
		when(project.exists()).thenReturn(true);
		when(project.isOpen()).thenReturn(false);

		ResourceNotFoundException e = assertThrows(ResourceNotFoundException.class,
				() -> serviceWith(project).getFileOutline("anyProject", "test.js"));

		assertTrue(e.getMessage().contains("is closed"), e.getMessage());
	}

	@Test
	public void testServoyAwareFallback_jsFileIsFoundInTheFormsFolder() throws Exception {
		IProject project = mock(IProject.class);
		when(project.exists()).thenReturn(true);
		when(project.isOpen()).thenReturn(true);
		IFile missing = missingFile();
		when(project.getFile(any(IPath.class))).thenReturn(missing);
		when(project.hasNature("com.servoy.eclipse.core.ServoyProject")).thenReturn(true);
		IFile formsFile = mock(IFile.class);
		when(formsFile.exists()).thenReturn(true);
		when(formsFile.getCharset()).thenReturn("UTF-8");
		when(formsFile.getContents())
				.thenAnswer(inv -> new ByteArrayInputStream("function myFunction() {}".getBytes(StandardCharsets.UTF_8)));
		when(project.getFile("forms/myform.js")).thenReturn(formsFile);

		List<OutlineEntry> outline = serviceWith(project).getFileOutline("anyProject", "myform.js");

		assertEquals(List.of(new OutlineEntry(1, "myFunction")), outline);
	}

	@Test
	public void testServoyAwareFallback_jsFileMissingInFormsAndScopesIsNotFound() throws Exception {
		IProject project = mock(IProject.class);
		when(project.exists()).thenReturn(true);
		when(project.isOpen()).thenReturn(true);
		IFile missing = missingFile();
		when(project.getFile(any(IPath.class))).thenReturn(missing);
		when(project.hasNature("com.servoy.eclipse.core.ServoyProject")).thenReturn(true);
		when(project.getFile(anyString())).thenReturn(missing);

		ResourceNotFoundException e = assertThrows(ResourceNotFoundException.class,
				() -> serviceWith(project).getFileOutline("anyProject", "utils.js"));

		assertTrue(e.getMessage().contains("File 'utils.js' does not exist in project 'anyProject'"), e.getMessage());
	}

	@Test
	public void testServoyAwareFallback_nonJsFileIsNotLookedUpInTheServoyFolders() throws Exception {
		IProject project = mock(IProject.class);
		when(project.exists()).thenReturn(true);
		when(project.isOpen()).thenReturn(true);
		IFile missing = missingFile();
		when(project.getFile(any(IPath.class))).thenReturn(missing);

		ResourceNotFoundException e = assertThrows(ResourceNotFoundException.class,
				() -> serviceWith(project).getFileOutline("anyProject", "readme.md"));

		assertTrue(e.getMessage().contains("File 'readme.md' does not exist"), e.getMessage());
		verify(project, never()).hasNature(anyString());
	}

	@Test
	public void testGlobPatternsToRegex_nullGlobsMatchAll() {
		Pattern p = WorkspaceService.globPatternsToRegex((String[]) null);
		assertTrue(p.matcher("anything.java").matches());
	}

	@Test
	public void testGlobPatternsToRegex_emptyGlobsMatchAll() {
		Pattern p = WorkspaceService.globPatternsToRegex();
		assertTrue(p.matcher("anything.java").matches());
	}

	@Test
	public void testGlobPatternsToRegex_starJavaMatchesJavaFiles() {
		Pattern p = WorkspaceService.globPatternsToRegex("*.java");
		assertTrue(p.matcher("Foo.java").matches());
		assertFalse(p.matcher("Foo.js").matches());
	}

	@Test
	public void testGlobPatternsToRegex_multipleGlobsAreOred() {
		Pattern p = WorkspaceService.globPatternsToRegex("*.java", "*.xml");
		assertTrue(p.matcher("Foo.java").matches());
		assertTrue(p.matcher("pom.xml").matches());
		assertFalse(p.matcher("readme.md").matches());
	}

	@Test
	public void testGlobPatternsToRegex_questionMarkMatchesSingleChar() {
		Pattern p = WorkspaceService.globPatternsToRegex("test?.js");
		assertTrue(p.matcher("test1.js").matches());
		assertTrue(p.matcher("testA.js").matches());
		assertFalse(p.matcher("test12.js").matches());
	}

	@Test
	public void testGlobPatternsToRegex_specialCharsEscaped() {
		Pattern p = WorkspaceService.globPatternsToRegex("file.name.js");
		assertTrue(p.matcher("file.name.js").matches());
		assertFalse(p.matcher("fileXnameXjs").matches());
	}
}
