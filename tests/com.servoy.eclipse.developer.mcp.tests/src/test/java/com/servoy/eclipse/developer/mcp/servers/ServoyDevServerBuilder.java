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

package com.servoy.eclipse.developer.mcp.servers;

import com.servoy.eclipse.developer.mcp.services.ScriptContextService;
import com.servoy.eclipse.developer.mcp.services.ServoyScriptResolver;
import com.servoy.eclipse.developer.mcp.services.FilePathResolver;
import com.servoy.eclipse.developer.mcp.services.ServoyDocumentationService;
import com.servoy.eclipse.developer.mcp.services.CodeContextService;
import com.servoy.eclipse.developer.mcp.services.DocumentationValidatorService;
import com.servoy.eclipse.developer.mcp.services.JsCodeValidatorService;
import com.servoy.eclipse.developer.mcp.services.ServoySolutionService;
import com.servoy.eclipse.developer.mcp.services.ServoyArtifactCreationService;
import com.servoy.eclipse.developer.mcp.services.FormatValidatorService;
import com.servoy.eclipse.developer.mcp.services.MenuService;
import com.servoy.eclipse.developer.mcp.services.GitService;
import com.servoy.eclipse.developer.mcp.services.PersistRenameService;
import com.servoy.eclipse.developer.mcp.services.PersistDuplicateService;
import com.servoy.eclipse.developer.mcp.services.PersistMoveService;

/**
 * Builds a {@link ServoyDevServer} for a unit test: every collaborator is a real object unless the test replaces it
 * with a mock (constructor injection, no reflection).
 */
final class ServoyDevServerBuilder
{
	private ScriptContextService scriptContextService = new ScriptContextService();
	private ServoyScriptResolver scriptResolver = new ServoyScriptResolver();
	private FilePathResolver filePathResolver = new FilePathResolver();
	private ServoyDocumentationService docService = new ServoyDocumentationService();
	private CodeContextService codeContextService = new CodeContextService();
	private DocumentationValidatorService docValidator = new DocumentationValidatorService();
	private JsCodeValidatorService jsCodeValidator = new JsCodeValidatorService();
	private ServoySolutionService solutionService = new ServoySolutionService();
	private ServoyArtifactCreationService artifactService = new ServoyArtifactCreationService();
	private FormatValidatorService formatValidatorService = new FormatValidatorService();
	private MenuService menuService = new MenuService();
	private GitService gitService = new GitService();
	private PersistRenameService persistRenameService = new PersistRenameService();
	private PersistDuplicateService persistDuplicateService = new PersistDuplicateService();
	private PersistMoveService persistMoveService = new PersistMoveService();

	ServoyDevServerBuilder scriptContextService(ScriptContextService scriptContextService)
	{
		this.scriptContextService = scriptContextService;
		return this;
	}

	ServoyDevServerBuilder scriptResolver(ServoyScriptResolver scriptResolver)
	{
		this.scriptResolver = scriptResolver;
		return this;
	}

	ServoyDevServerBuilder filePathResolver(FilePathResolver filePathResolver)
	{
		this.filePathResolver = filePathResolver;
		return this;
	}

	ServoyDevServerBuilder docService(ServoyDocumentationService docService)
	{
		this.docService = docService;
		return this;
	}

	ServoyDevServerBuilder codeContextService(CodeContextService codeContextService)
	{
		this.codeContextService = codeContextService;
		return this;
	}

	ServoyDevServerBuilder docValidator(DocumentationValidatorService docValidator)
	{
		this.docValidator = docValidator;
		return this;
	}

	ServoyDevServerBuilder jsCodeValidator(JsCodeValidatorService jsCodeValidator)
	{
		this.jsCodeValidator = jsCodeValidator;
		return this;
	}

	ServoyDevServerBuilder solutionService(ServoySolutionService solutionService)
	{
		this.solutionService = solutionService;
		return this;
	}

	ServoyDevServerBuilder artifactService(ServoyArtifactCreationService artifactService)
	{
		this.artifactService = artifactService;
		return this;
	}

	ServoyDevServerBuilder formatValidatorService(FormatValidatorService formatValidatorService)
	{
		this.formatValidatorService = formatValidatorService;
		return this;
	}

	ServoyDevServerBuilder menuService(MenuService menuService)
	{
		this.menuService = menuService;
		return this;
	}

	ServoyDevServerBuilder gitService(GitService gitService)
	{
		this.gitService = gitService;
		return this;
	}

	ServoyDevServerBuilder persistRenameService(PersistRenameService persistRenameService)
	{
		this.persistRenameService = persistRenameService;
		return this;
	}

	ServoyDevServerBuilder persistDuplicateService(PersistDuplicateService persistDuplicateService)
	{
		this.persistDuplicateService = persistDuplicateService;
		return this;
	}

	ServoyDevServerBuilder persistMoveService(PersistMoveService persistMoveService)
	{
		this.persistMoveService = persistMoveService;
		return this;
	}

	ServoyDevServer build()
	{
		return new ServoyDevServer(scriptContextService, scriptResolver, filePathResolver, docService, codeContextService, docValidator, jsCodeValidator, solutionService, artifactService, formatValidatorService, menuService, gitService, persistRenameService, persistDuplicateService, persistMoveService);
	}
}
