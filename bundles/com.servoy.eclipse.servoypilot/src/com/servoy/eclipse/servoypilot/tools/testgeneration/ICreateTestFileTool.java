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
 Software Foundation,Inc., 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301
 */
package com.servoy.eclipse.servoypilot.tools.testgeneration;

import com.servoy.eclipse.developer.mcp.services.TestFileService;
import com.servoy.eclipse.model.util.ServoyLog;
import com.servoy.eclipse.servoypilot.services.TargetService;
import com.servoy.eclipse.servoypilot.tools.core.UIThreadHelper;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;

public interface ICreateTestFileTool
{
	@Tool("Creates a new test file at the path given relative to the solution root. " +
		"A root-level name creates a global scope; for a form test, pass forms/<formName>_test.js. " +
		"File name must follow convention: test_*.js or *_test.js")
	default String createTestFile(
		@P("Test file path (e.g., 'utils_test.js', 'test_utils.js' or 'forms/orders_test.js')") String testFileName,
		@P("Solution name (use TARGET to get current target, or provide specific solution name)") String solutionName)
	{
		return UIThreadHelper.syncExec("createTestFile", () -> {
			try
			{
				if (testFileName == null || !testFileName.endsWith(".js"))
				{
					return "Error: Test file name must end with '.js' (e.g., 'utils_test.js')";
				}

				String baseName = testFileName.substring(testFileName.lastIndexOf('/') + 1, testFileName.length() - ".js".length());
				if (!baseName.startsWith("test_") && !baseName.endsWith("_test"))
				{
					return "Error: Test file name must follow the convention 'test_*.js' or '*_test.js' (e.g., 'utils_test.js' or 'forms/orders_test.js')";
				}

				String actualSolutionName = solutionName;
				if ("TARGET".equalsIgnoreCase(solutionName))
				{
					com.servoy.eclipse.model.nature.ServoyProject targetProject = TargetService.getCurrentTargetProject();
					if (targetProject != null)
					{
						actualSolutionName = targetProject.getProject().getName();
					}
					else
					{
						return "Error: No active project found. Please open a Servoy solution.";
					}
				}

				return TestFileService.getInstance().createTestFile(testFileName, actualSolutionName);
			}
			catch (Exception e)
			{
				ServoyLog.logError("Error creating test file: " + testFileName, e);
				return "Error: " + e.getMessage();
			}
		});
	}
}
