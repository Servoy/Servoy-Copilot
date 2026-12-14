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

package com.servoy.eclipse.opencode;

import java.io.IOException;
import java.net.URL;

import org.eclipse.core.runtime.FileLocator;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.ui.IPartListener2;
import org.eclipse.ui.IWorkbenchPartReference;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.part.ViewPart;

import com.servoy.eclipse.core.IActiveProjectListener;
import com.servoy.eclipse.core.util.UIUtils;
import com.servoy.eclipse.model.ServoyModelFinder;
import com.servoy.eclipse.model.extensions.IServoyModel;
import com.servoy.eclipse.model.nature.ServoyProject;
import com.servoy.eclipse.model.util.ServoyLog;
import com.servoy.eclipse.opencode.tomcat.OpencodeChatServlet;
import com.servoy.eclipse.ui.browser.BrowserFactory;
import com.servoy.eclipse.ui.browser.IBrowser;
import com.servoy.j2db.server.shared.ApplicationServerRegistry;

/**
 * Singleton view that hosts the embedded Servoy AI chat UI.
 * <p>
 * The view drives an {@link IBrowser} through a small state machine and, once
 * all preconditions are met, navigates it to the Servoy-owned Angular chat UI
 * served by {@link OpencodeChatServlet} on the Developer's embedded Tomcat
 * ({@code http://127.0.0.1:<tomcatPort>/servoy_ai/}). The servlet is the
 * backend-for-frontend that proxies the opencode HTTP + SSE API and injects the
 * single project directory, so this view no longer performs any DOM/CSS
 * injection or session-URL scraping.
 * </p>
 * <p>
 * Startup states:
 * <ol>
 * <li>Login not yet done - show loading, wait for login event.</li>
 * <li>Login done, Servoy AI not configured - show "enable Servoy AI" page.</li>
 * <li>Dev/external-server override - use that URL directly.</li>
 * <li>All conditions met - start opencode (first time) and navigate to the
 * servlet URL. Without an active solution the chat works against the fallback
 * working directory; a persistent listener switches the directory when a
 * solution is activated or deactivated.</li>
 * </ol>
 * </p>
 *
 * @author jcompagner
 * @since 2026.06
 */
public class OpenCodeView extends ViewPart {
	public static final String VIEW_ID = "com.servoy.eclipse.opencode.OpenCodeView";

	IBrowser browser;

	private volatile String pendingUrl;

	private IPartListener2 partListener;

	/**
	 * Registered once in {@link #createPartControl(Composite)} and removed when the
	 * view is disposed.
	 */
	private IActiveProjectListener activeProjectListener;

	private final ActiveSolutionSwitcher switcher = new ActiveSolutionSwitcher(OpenCodeUtil::resolveWorkingDirectory,
			dir -> scheduleReload(), OpenCodeView::scheduleSolutionSetup, OpenCodeUtil::getActiveProjectPath);

	// -----------------------------------------------------------------------
	// ViewPart lifecycle
	// -----------------------------------------------------------------------

	@Override
	public void createPartControl(Composite parent) {
		browser = BrowserFactory.createBrowser(parent);
		initUrl();
		registerActiveProjectListener();
	}

	@Override
	public void setFocus() {
		if (browser != null)
			browser.setFocus();
	}

	@Override
	public void dispose() {
		unregisterActiveProjectListener();
		removePartVisibleListener();
		pendingUrl = null;
		if (browser != null && !browser.isDisposed()) {
			browser.dispose();
		}
		super.dispose();
	}

	// -----------------------------------------------------------------------
	// Public API
	// -----------------------------------------------------------------------

	public void setUrl(String url) {
		if (browser != null && !browser.isDisposed()) {
			browser.setUrl(url);
		}
	}

	public IBrowser getBrowser() {
		return browser;
	}

	// -----------------------------------------------------------------------
	// URL initialisation - called on every createPartControl
	// -----------------------------------------------------------------------

	static boolean isServoyAiConfigured() {
		String apiKey = ProviderConfigWriter.getApiKey();
		return apiKey != null && !apiKey.isBlank() && SkillsZipExtractor.getSkillsZipSource() != null;
	}

	/**
	 * Single state machine for the view URL. Re-entered whenever any precondition
	 * changes (login completes, solution activated or deactivated).
	 * <ol>
	 * <li>Login not yet done - show loading, wait for login event.</li>
	 * <li>Login done, Servoy AI not configured - show "enable Servoy AI" page.</li>
	 * <li>Dev/external-server override - use that URL directly.</li>
	 * <li>All conditions met - start opencode (first time) and navigate.</li>
	 * </ol>
	 */
	private void initUrl() {
		if (browser == null || browser.isDisposed())
			return;

		// State 1: waiting for login
		if (!com.servoy.eclipse.ui.dialogs.ServoyLoginDialog.isLoginComplete()) {
			browser.setUrl(getPageUrl("/resources/opencode-loading.html")); //$NON-NLS-1$
			com.servoy.eclipse.ui.dialogs.ServoyLoginDialog
					.addLoginListener(username -> PlatformUI.getWorkbench().getDisplay().asyncExec(this::initUrl));
			return;
		}

		// State 2: login done but Servoy AI not configured in Servoy Cloud
		if (!isServoyAiConfigured()) {
			browser.setUrl(getPageUrl("/resources/opencode-not-enabled.html")); //$NON-NLS-1$
			return;
		}

		// State 3: dev / external-server override
		String overrideUrl = System.getProperty(OpencodePerspective.URL_PROPERTY);
		if (overrideUrl != null) {
			browser.setUrl(overrideUrl);
			return;
		}

		// State 4: all conditions met - start opencode if not already started
		Activator activator = Activator.getInstance();
		if (activator == null)
			return;

		// Keep the opencode codebase-index folder (.opencode/index) out of git and
		// out of the Eclipse workspace. Done here as well as at server start-up so a
		// project that is activated later (and only then is seen to hold .opencode)
		// still gets the resource filter that stops Eclipse refreshing on the index
		// worker's heartbeat file (SVY-21507).
		String projectPath = OpenCodeUtil.getActiveProjectPath();
		if (projectPath != null) {
			OpencodeIndexIgnorer.apply(java.nio.file.Path.of(projectPath));
		}
		switcher.markApplied(OpenCodeUtil.resolveWorkingDirectory());

		activator.ensureServerStarting();

		// Navigate to the Servoy-owned chat UI served by the BFF servlet. The
		// servlet handles the opencode readiness gate itself, so we can navigate
		// as soon as the Developer Tomcat URL is known - but we still wait for the
		// opencode server on a background thread to avoid the servlet holding the
		// very first request for the whole cold-start window.
		browser.setUrl(getPageUrl("/resources/opencode-loading.html")); //$NON-NLS-1$
		startUrlSwitcherThread();
	}

	// -----------------------------------------------------------------------
	// Active-project listener (solution switching)
	// -----------------------------------------------------------------------

	private void registerActiveProjectListener() {
		if (activeProjectListener != null)
			return;
		IServoyModel model = ServoyModelFinder.getServoyModel();
		if (model == null)
			return;

		activeProjectListener = new IActiveProjectListener.ActiveProjectListener() {
			@Override
			public void activeProjectChanged(ServoyProject activeProject) {
				switcher.activeProjectChanged();
			}
		};

		try {
			model.getClass().getMethod("addActiveProjectListener", IActiveProjectListener.class).invoke(model,
					activeProjectListener);
		} catch (Exception e) {
			ServoyLog.logError("OpenCodeView: cannot add active project listener", e);
			activeProjectListener = null;
		}
	}

	private void unregisterActiveProjectListener() {
		IActiveProjectListener l = activeProjectListener;
		if (l == null)
			return;
		activeProjectListener = null;

		IServoyModel model = ServoyModelFinder.getServoyModel();
		if (model == null)
			return;
		try {
			model.getClass().getMethod("removeActiveProjectListener", IActiveProjectListener.class).invoke(model, l);
		} catch (Exception e) {
			ServoyLog.logError("OpenCodeView: cannot remove active project listener", e);
		}
	}

	/**
	 * Called when the working directory changed - re-enter the state machine on the
	 * UI thread (the callback may run on any thread).
	 */
	private void scheduleReload() {
		if (browser == null || browser.isDisposed())
			return;
		PlatformUI.getWorkbench().getDisplay().asyncExec(this::initUrl);
	}

	/** Runs the per-solution setup (AGENTS.MD, index ignorer) off the UI thread. */
	private static void scheduleSolutionSetup(String solutionPath) {
		Job job = new Job("Servoy AI: prepare solution") { //$NON-NLS-1$
			@Override
			protected IStatus run(IProgressMonitor monitor) {
				OpenCodeUtil.applyPerSolutionSetup(solutionPath);
				return Status.OK_STATUS;
			}
		};
		job.setSystem(true);
		job.schedule();
	}

	// -----------------------------------------------------------------------
	// Part-visible listener (deferred navigation)
	// -----------------------------------------------------------------------

	private void registerPartVisibleListener() {
		if (partListener != null)
			return;
		if (getSite() == null || getSite().getPage() == null)
			return;
		partListener = new IPartListener2() {
			@Override
			public void partVisible(IWorkbenchPartReference partRef) {
				if (partRef.getPart(false) == OpenCodeView.this && pendingUrl != null) {
					Activator.getInstance().logToConsole("loading url (deferred): " + pendingUrl);
					setUrl(pendingUrl);
					pendingUrl = null;
					removePartVisibleListener();
				}
			}
		};
		getSite().getPage().addPartListener(partListener);
	}

	private void removePartVisibleListener() {
		IPartListener2 l = partListener;
		if (l == null)
			return;
		partListener = null;
		if (getSite() != null && getSite().getPage() != null) {
			getSite().getPage().removePartListener(l);
		}
	}

	// -----------------------------------------------------------------------
	// URL-switcher thread (server-starting path)
	// -----------------------------------------------------------------------

	/**
	 * Spawns a daemon thread that blocks until the opencode server is ready (up to
	 * 120 s), then navigates the browser to the Servoy AI chat UI served by the BFF
	 * servlet on the Developer Tomcat.
	 */
	private void startUrlSwitcherThread() {
		Thread switcher = new Thread(() -> {
			try {
				Activator activator = Activator.getInstance();
				if (activator == null)
					return;

				activator.waitForServer(120_000);
				final String targetUrl = resolveChatUiUrl();

				PlatformUI.getWorkbench().getDisplay().asyncExec(() -> {
					if (getSite() != null && getSite().getPage() != null
							&& getSite().getPage().isPartVisible(OpenCodeView.this)) {
						Activator.getInstance().logToConsole("loading url: " + targetUrl);
						setUrl(targetUrl);
					} else if (getSite() != null && getSite().getPage() != null) {
						pendingUrl = targetUrl;
						registerPartVisibleListener();
					}
				});
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}, "opencode-url-switcher");
		switcher.setDaemon(true);
		switcher.start();
	}

	// -----------------------------------------------------------------------
	// Path helpers
	// -----------------------------------------------------------------------

	/**
	 * Builds the URL of the Servoy AI chat UI served by {@link OpencodeChatServlet}
	 * on the Developer's embedded Tomcat.
	 */
	private static String resolveChatUiUrl() {
		int tomcatPort = ApplicationServerRegistry.get().getWebServerPort();
		// Mirror the Eclipse IDE theme into the chat UI: the Angular app reads the
		// darkmode query param and applies its dark palette when it is true.
		// false = every dark theme (Eclipse Dark and Servoy Dark); true would only
		// match the stock Eclipse Dark theme and report Servoy Dark as light.
		boolean dark = UIUtils.isDarkThemeSelected(false);
		return "http://127.0.0.1:" + tomcatPort + OpencodeChatServlet.BASE_PATH + "/?darkmode=" + dark; //$NON-NLS-1$ //$NON-NLS-2$
	}

	private String getPageUrl(String bundlePath) {
		try {
			URL entry = Activator.getInstance().getBundle().getEntry(bundlePath);
			if (entry != null) {
				return FileLocator.toFileURL(entry).toString();
			}
		} catch (IOException e) {
			ServoyLog.logError(e);
		}
		return resolveChatUiUrl();
	}

}
