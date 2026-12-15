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

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;

/**
 * Provides project layout, properties, and listing for MCP tools.
 * <p>
 * Ported from AssistAI's {@code ProjectService}. Differences:
 * <ul>
 *   <li>No JDT dependency - Java-specific nature detection is replaced with generic nature listing.</li>
 *   <li>No {@code AiIgnoreService}.</li>
 * </ul>
 * </p>
 */
@org.eclipse.e4.core.di.annotations.Creatable
public class ProjectService
{
	/**
	 * Seam over the workspace root grab, so unit tests can inject a mocked
	 * {@link IWorkspaceRoot} (mirrors {@code ServoyDevServer.getServoyModel()}).
	 * The default implementation returns the real running workspace root, so
	 * runtime and the integration tests are unaffected.
	 */
	protected IWorkspaceRoot getWorkspaceRoot()
	{
		return ResourcesPlugin.getWorkspace().getRoot();
	}

	public String listProjects()
	{
		return listProjectsResult().text();
	}

	/** {@link #listProjects} with structuredContent {projects:[{name, open, types, natures}]}; the text is unchanged. */
	public com.servoy.eclipse.developer.mcp.McpToolResult listProjectsResult()
	{
		List<java.util.Map<String, Object>> projectList = new ArrayList<>();
		StringBuilder result = new StringBuilder();
		result.append("# Available Projects in Workspace\n\n");

		try
		{
			IProject[] projects = getWorkspaceRoot().getProjects();
			if (projects.length == 0)
				return com.servoy.eclipse.developer.mcp.McpToolResult.withStructured("No projects found in the workspace.", com.servoy.eclipse.developer.mcp.McpToolResult.fields("projects", projectList));

			for (IProject project : projects)
			{
				result.append("- **").append(project.getName()).append("**");
				result.append(" (").append(project.isOpen() ? "Open" : "Closed").append(")");
				List<String> projectTypes = new ArrayList<>();
				List<String> projectNatures = new ArrayList<>();
				projectList.add(com.servoy.eclipse.developer.mcp.McpToolResult.fields("name", project.getName(), "open", Boolean.valueOf(project.isOpen()), "types", projectTypes,
					"natures", projectNatures));

				if (project.isOpen())
				{
					try
					{
						String[] natures = project.getDescription().getNatureIds();
						projectNatures.addAll(Arrays.asList(natures));
						if (natures.length > 0)
						{
							// Detect common natures for display
							List<String> detected = new ArrayList<>();
							for (String nature : natures)
							{
								if (nature.contains("jdt.core")) detected.add("Java");
								else if (nature.contains("m2e")) detected.add("Maven");
								else if (nature.contains("pde")) detected.add("PDE");
								else if (nature.contains("ServoyProject")) detected.add("Servoy");
								else if (nature.contains("wst.common.project.facet")) detected.add("Web");
							}
							projectTypes.addAll(detected);
							if (!detected.isEmpty())
								result.append(" - Project Type: ").append(String.join(", ", detected));
							else
								result.append(" - Other Nature IDs: ").append(String.join(", ", natures));
						}
						else
						{
							result.append(" - Generic Project (no specific natures)");
						}
					}
					catch (CoreException e)
					{
						result.append(" - Error determining project nature");
					}
				}
				result.append("\n");
			}
		}
		catch (Exception e)
		{
			return com.servoy.eclipse.developer.mcp.McpToolResult.text("Error retrieving projects: " + e.getMessage());
		}

		return com.servoy.eclipse.developer.mcp.McpToolResult.withStructured(result.toString(), com.servoy.eclipse.developer.mcp.McpToolResult.fields("projects", projectList));
	}

	public String openProject(String directoryPath)
	{
		try
		{
			File directory = new File(directoryPath);
			if (!directory.exists())
				return "Error: Directory does not exist: " + directoryPath;
			if (!directory.isDirectory())
				return "Error: Path is not a directory: " + directoryPath;

			IProgressMonitor monitor = new NullProgressMonitor();
			File projectFile = new File(directory, ".project");

			IProjectDescription description;
			if (projectFile.exists())
			{
				org.eclipse.core.runtime.IPath projectFilePath = org.eclipse.core.runtime.Path.fromOSString(projectFile.getAbsolutePath());
				description = ResourcesPlugin.getWorkspace().loadProjectDescription(projectFilePath);
			}
			else
			{
				String projectName = directory.getName();
				description = ResourcesPlugin.getWorkspace().newProjectDescription(projectName);
				org.eclipse.core.runtime.IPath locationPath = org.eclipse.core.runtime.Path.fromOSString(directory.getAbsolutePath());
				description.setLocation(locationPath);
			}

			String projectName = description.getName();
			IProject project = getWorkspaceRoot().getProject(projectName);

			if (project.exists())
			{
				if (!project.isOpen())
				{
					project.open(monitor);
					return "Project '" + projectName + "' was already in workspace but closed. Opened successfully.";
				}
				return "Project '" + projectName + "' is already open in the workspace.";
			}

			project.create(description, monitor);
			project.open(monitor);

			return "Project '" + projectName + "' imported and opened successfully from: " + directoryPath;
		}
		catch (CoreException e)
		{
			return "Error opening project: " + e.getMessage();
		}
	}

	public String getProjectLayout(String projectName, String scopePath, int maxDepth)
	{
		return getProjectLayoutResult(projectName, scopePath, maxDepth).text();
	}

	/**
	 * {@link #getProjectLayout} with structuredContent {project, scopePath, entries:[{name, folder, children}]} (children only on a
	 * folder, nested to the same depth as the text); the text is unchanged.
	 */
	public com.servoy.eclipse.developer.mcp.McpToolResult getProjectLayoutResult(String projectName, String scopePath, int maxDepth)
	{
		IProject project = getWorkspaceRoot().getProject(projectName);
		if (project == null || !project.exists())
			return com.servoy.eclipse.developer.mcp.McpToolResult.text("Project '" + projectName + "' not found.");

		StringBuilder result = new StringBuilder();
		List<java.util.Map<String, Object>> entries = new ArrayList<>();
		try
		{
			IResource startResource = project;
			if (scopePath != null && !scopePath.isBlank())
			{
				IResource scoped = project.findMember(scopePath);
				if (scoped == null || !scoped.exists())
					return com.servoy.eclipse.developer.mcp.McpToolResult.text("Error: Path '" + scopePath + "' not found in project '" + projectName + "'.");
				startResource = scoped;
				result.append("# Project Structure: ").append(projectName).append("/").append(scopePath).append("\n\n");
			}
			else
			{
				result.append("# Project Structure: ").append(projectName).append("\n\n");
			}

			int effectiveMaxDepth = maxDepth > 0 ? maxDepth : Integer.MAX_VALUE;
			collectResources(startResource, 0, effectiveMaxDepth, result, entries);
		}
		catch (CoreException e)
		{
			return com.servoy.eclipse.developer.mcp.McpToolResult.text("Error retrieving project layout: " + e.getMessage());
		}

		return com.servoy.eclipse.developer.mcp.McpToolResult.withStructured(result.toString(), com.servoy.eclipse.developer.mcp.McpToolResult.fields("project", projectName, "scopePath",
			scopePath == null || scopePath.isBlank() ? null : scopePath, "entries", entries));
	}

	public String getProjectProperties(String projectName)
	{
		return getProjectPropertiesResult(projectName).text();
	}

	/** {@link #getProjectProperties} with structuredContent {project, natures, builders, referencedProjects}; the text is unchanged. */
	public com.servoy.eclipse.developer.mcp.McpToolResult getProjectPropertiesResult(String projectName)
	{
		try
		{
			IProject project = getWorkspaceRoot().getProject(projectName);
			if (project == null || !project.exists())
				return com.servoy.eclipse.developer.mcp.McpToolResult.text("Error: Project '" + projectName + "' not found.");
			if (!project.isOpen())
				return com.servoy.eclipse.developer.mcp.McpToolResult.text("Error: Project '" + projectName + "' is closed.");

			StringBuilder result = new StringBuilder();
			result.append("# Project Properties: ").append(projectName).append("\n\n");

			String[] natures = project.getDescription().getNatureIds();
			result.append("## Project Natures\n");
			for (String nature : natures)
				result.append("- ").append(nature).append("\n");
			result.append("\n");

			result.append("## Build Commands\n");
			Arrays.stream(project.getDescription().getBuildSpec())
				.forEach(cmd -> result.append("- ").append(cmd.getBuilderName()).append("\n"));
			result.append("\n");

			result.append("## Referenced Projects\n");
			IProject[] refs = project.getReferencedProjects();
			if (refs.length == 0)
				result.append("(none)\n");
			else
				Arrays.stream(refs).forEach(ref -> result.append("- ").append(ref.getName()).append("\n"));

			List<String> builders = new ArrayList<>();
			Arrays.stream(project.getDescription().getBuildSpec()).forEach(cmd -> builders.add(cmd.getBuilderName()));
			List<String> referenced = new ArrayList<>();
			Arrays.stream(refs).forEach(ref -> referenced.add(ref.getName()));
			return com.servoy.eclipse.developer.mcp.McpToolResult.withStructured(result.toString(), com.servoy.eclipse.developer.mcp.McpToolResult.fields("project", projectName, "natures", Arrays.asList(natures), "builders",
				builders, "referencedProjects", referenced));
		}
		catch (CoreException e)
		{
			return com.servoy.eclipse.developer.mcp.McpToolResult.text("Error retrieving project properties: " + e.getMessage());
		}
	}

	// --- Private helpers ---

	/**
	 * Appends {@code resource} to the text and, as a node, to {@code siblings} (the list its parent's children go in). The start
	 * resource (depth 0) gets no node of its own: its members become the top-level entries.
	 */
	static void collectResources(IResource resource, int depth, int maxDepth, StringBuilder result,
		List<java.util.Map<String, Object>> siblings) throws CoreException
	{
		if (depth > maxDepth) return;

		String indent = "  ".repeat(depth);
		if (resource instanceof IContainer container)
		{
			List<java.util.Map<String, Object>> children = siblings;
			if (depth > 0)
			{
				result.append(indent).append(resource.getName()).append("/\n");
				children = new ArrayList<>();
				siblings.add(com.servoy.eclipse.developer.mcp.McpToolResult.fields("name", resource.getName(), "folder", Boolean.TRUE, "children", children));
			}

			IResource[] members = container.members();
			Arrays.sort(members, (a, b) -> {
				// Folders first, then files
				boolean aIsContainer = a instanceof IContainer;
				boolean bIsContainer = b instanceof IContainer;
				if (aIsContainer != bIsContainer) return aIsContainer ? -1 : 1;
				return a.getName().compareToIgnoreCase(b.getName());
			});

			for (IResource member : members)
			{
				// Skip hidden resources
				if (member.getName().startsWith(".")) continue;
				collectResources(member, depth + 1, maxDepth, result, children);
			}
		}
		else
		{
			result.append(indent).append(resource.getName()).append("\n");
			siblings.add(com.servoy.eclipse.developer.mcp.McpToolResult.fields("name", resource.getName(), "folder", Boolean.FALSE));
		}
	}
}
