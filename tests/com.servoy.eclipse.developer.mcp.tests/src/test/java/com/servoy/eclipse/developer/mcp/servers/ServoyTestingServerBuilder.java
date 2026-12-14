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

import com.servoy.eclipse.cypress.services.CypressLoginSupport;
import com.servoy.eclipse.cypress.services.CypressTestDiscoveryService;
import com.servoy.eclipse.cypress.services.FormSpecGenerator;
import com.servoy.eclipse.cypress.services.FormSpecRunner;
import com.servoy.eclipse.developer.mcp.services.FormInteractiveElementsService;
import com.servoy.eclipse.developer.mcp.services.FormLocatorService;
import com.servoy.eclipse.developer.mcp.services.FormNavigationGraphService;
import com.servoy.eclipse.developer.mcp.services.FormPreviewService;
import com.servoy.eclipse.developer.mcp.services.FormSpecModelBuilder;
import com.servoy.eclipse.developer.mcp.services.JSUnitCoverageService;
import com.servoy.eclipse.developer.mcp.services.JSUnitRunnerService;
import com.servoy.eclipse.developer.mcp.services.ServoySolutionService;

/**
 * Builds a {@link ServoyTestingServer} for a unit test: every collaborator is a real object unless the test replaces it
 * with a mock (constructor injection, no reflection).
 */
final class ServoyTestingServerBuilder
{
	private JSUnitRunnerService jsunitRunner = new JSUnitRunnerService();
	private JSUnitCoverageService coverageService = new JSUnitCoverageService();
	private FormPreviewService formPreview = new FormPreviewService();
	private FormSpecGenerator specGenerator = new FormSpecGenerator();
	private FormSpecModelBuilder specModelBuilder = new FormSpecModelBuilder();
	private FormSpecRunner specRunner = new FormSpecRunner();
	private FormNavigationGraphService navigationService = new FormNavigationGraphService();
	private ServoySolutionService solutionService = new ServoySolutionService();
	private FormInteractiveElementsService elementsService = new FormInteractiveElementsService();
	private FormLocatorService locatorService = new FormLocatorService();
	private CypressLoginSupport loginSupport = new CypressLoginSupport();
	private CypressTestDiscoveryService testDiscovery = new CypressTestDiscoveryService();

	ServoyTestingServerBuilder jsunitRunner(JSUnitRunnerService jsunitRunner)
	{
		this.jsunitRunner = jsunitRunner;
		return this;
	}

	ServoyTestingServerBuilder coverageService(JSUnitCoverageService coverageService)
	{
		this.coverageService = coverageService;
		return this;
	}

	ServoyTestingServerBuilder formPreview(FormPreviewService formPreview)
	{
		this.formPreview = formPreview;
		return this;
	}

	ServoyTestingServerBuilder specGenerator(FormSpecGenerator specGenerator)
	{
		this.specGenerator = specGenerator;
		return this;
	}

	ServoyTestingServerBuilder specModelBuilder(FormSpecModelBuilder specModelBuilder)
	{
		this.specModelBuilder = specModelBuilder;
		return this;
	}

	ServoyTestingServerBuilder specRunner(FormSpecRunner specRunner)
	{
		this.specRunner = specRunner;
		return this;
	}

	ServoyTestingServerBuilder navigationService(FormNavigationGraphService navigationService)
	{
		this.navigationService = navigationService;
		return this;
	}

	ServoyTestingServerBuilder solutionService(ServoySolutionService solutionService)
	{
		this.solutionService = solutionService;
		return this;
	}

	ServoyTestingServerBuilder elementsService(FormInteractiveElementsService elementsService)
	{
		this.elementsService = elementsService;
		return this;
	}

	ServoyTestingServerBuilder locatorService(FormLocatorService locatorService)
	{
		this.locatorService = locatorService;
		return this;
	}

	ServoyTestingServerBuilder loginSupport(CypressLoginSupport loginSupport)
	{
		this.loginSupport = loginSupport;
		return this;
	}

	ServoyTestingServerBuilder testDiscovery(CypressTestDiscoveryService testDiscovery)
	{
		this.testDiscovery = testDiscovery;
		return this;
	}

	private com.servoy.eclipse.core.IDeveloperServoyModel model;

	/** The model the server gets from its getServoyModel() seam (default: the real, active model). */
	ServoyTestingServerBuilder model(com.servoy.eclipse.core.IDeveloperServoyModel model)
	{
		this.model = model;
		return this;
	}

	ServoyTestingServer build()
	{
		com.servoy.eclipse.core.IDeveloperServoyModel seamModel = model;
		return new ServoyTestingServer(jsunitRunner, coverageService, formPreview, specGenerator, specModelBuilder, specRunner, navigationService, solutionService, elementsService, locatorService, loginSupport, testDiscovery)
		{
			@Override
			protected com.servoy.eclipse.core.IDeveloperServoyModel getServoyModel()
			{
				return seamModel != null ? seamModel : super.getServoyModel();
			}
		};
	}
}
