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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.servoy.eclipse.ui.browser.IBrowser;

/**
 * Unit tests for the parts of {@link OpenCodeView} reachable without an SWT
 * {@code Display}, {@code PlatformUI} workbench, or a live
 * {@code ServoyModelManager}.
 * <p>
 * Covered:
 * </p>
 * <ul>
 * <li>the pure package-private static {@code isServoyAiConfigured()} gate, driven
 * by the {@code GENAI_API_KEY} / {@code SERVOY_SKILLS_ZIP} system properties (via
 * the {@link ProviderConfigWriter}/{@link SkillsZipExtractor} accessors it calls) -
 * called directly, this test is in the same package;</li>
 * <li>{@link OpenCodeView#setUrl(String)} / {@link OpenCodeView#getBrowser()}
 * delegation, with a mocked {@link IBrowser} set on the package-private
 * {@code browser} field.</li>
 * </ul>
 * <p>
 * The SWT/workbench/model-bound members ({@code createPartControl},
 * {@code dispose}, {@code initUrl}, the listeners, {@code resolveChatUiUrl},
 * {@code getActiveProjectPath}) are intentionally out of scope: they require a
 * running workbench (and {@code ApplicationServerRegistry.get()} blocks on a
 * latch), none of which exists in a plain-JUnit run.
 * </p>
 *
 * @author generated
 * @since 2026.06
 */
class OpenCodeViewTest {
	private String savedApiKey;
	private String savedSkillsZip;

	@BeforeEach
	void snapshotEnvironment() throws Exception {
		savedApiKey = System.getProperty(ProviderConfigWriter.ENV_API_KEY);
		savedSkillsZip = System.getProperty(SkillsZipExtractor.SKILLS_ZIP_PROPERTY);
	}

	@AfterEach
	void restoreEnvironment() throws Exception {
		restore(ProviderConfigWriter.ENV_API_KEY, savedApiKey);
		restore(SkillsZipExtractor.SKILLS_ZIP_PROPERTY, savedSkillsZip);
	}

	/**
	 * The gate with an empty secure store, so the key depends only on the -D
	 * fallback property under test.
	 */
	private static boolean isServoyAiConfigured() {
		return OpenCodeView.isServoyAiConfigured(ProviderConfigWriter.getApiKey(() -> null));
	}

	private static void restore(String key, String value) {
		if (value == null) {
			System.clearProperty(key);
		} else {
			System.setProperty(key, value);
		}
	}

	private static void injectBrowser(OpenCodeView view, IBrowser browser) {
		view.browser = browser;
	}

	@Nested
	class ServoyAiConfiguredGate {
		@Test
		@DisplayName("not configured when neither the API key nor the skills-zip property is set")
		void unconfiguredWhenNothingSet() throws Exception {
			System.clearProperty(ProviderConfigWriter.ENV_API_KEY);
			System.clearProperty(SkillsZipExtractor.SKILLS_ZIP_PROPERTY);
			assertFalse(isServoyAiConfigured());
		}

		@Test
		@DisplayName("not configured when the API key is set but the skills-zip is missing")
		void unconfiguredWithKeyButNoSkills() throws Exception {
			System.setProperty(ProviderConfigWriter.ENV_API_KEY, "test-key");
			System.clearProperty(SkillsZipExtractor.SKILLS_ZIP_PROPERTY);
			assertFalse(isServoyAiConfigured(), "both a key and a resolvable skills-zip source are required");
		}

		@Test
		@DisplayName("not configured when the API key is blank even though the skills-zip is present")
		void unconfiguredWithBlankKey() throws Exception {
			System.setProperty(ProviderConfigWriter.ENV_API_KEY, "   ");
			// an http(s) skills-zip source resolves without touching the file system,
			// but it needs Activator.getInstance() for the bundle version; keep the
			// key blank so the key check short-circuits first and we never reach it.
			System.clearProperty(SkillsZipExtractor.SKILLS_ZIP_PROPERTY);
			assertFalse(isServoyAiConfigured());
		}

		@Test
		@DisplayName("not configured when the skills-zip path does not exist on disk")
		void unconfiguredWithMissingSkillsFile() throws Exception {
			System.setProperty(ProviderConfigWriter.ENV_API_KEY, "test-key");
			System.setProperty(SkillsZipExtractor.SKILLS_ZIP_PROPERTY,
					"D:\\does\\not\\exist\\skills-" + System.nanoTime() + ".zip");
			// getSkillsZipSource() returns null for a non-existent file path, so the
			// gate stays false even with a valid key.
			assertFalse(isServoyAiConfigured());
		}

		@Test
		@DisplayName("configured when a valid key and an existing skills-zip file are both present")
		void configuredWhenBothPresent() throws Exception {
			java.nio.file.Path zip = java.nio.file.Files.createTempFile("skills-", ".zip");
			try {
				System.setProperty(ProviderConfigWriter.ENV_API_KEY, "test-key");
				System.setProperty(SkillsZipExtractor.SKILLS_ZIP_PROPERTY, zip.toString());
				assertTrue(isServoyAiConfigured(),
						"a non-blank key plus an existing skills-zip file should satisfy the gate");
			} finally {
				java.nio.file.Files.deleteIfExists(zip);
			}
		}
	}

	@Nested
	class BrowserDelegation {
		@Test
		@DisplayName("getBrowser() returns the injected browser instance")
		void getBrowserReturnsInjected() throws Exception {
			OpenCodeView view = new OpenCodeView();
			IBrowser browser = mock(IBrowser.class);
			injectBrowser(view, browser);
			assertSame(browser, view.getBrowser());
		}

		@Test
		@DisplayName("getBrowser() is null when no browser has been created")
		void getBrowserNullByDefault() {
			OpenCodeView view = new OpenCodeView();
			assertNull(view.getBrowser(), "no browser exists before createPartControl()");
		}

		@Test
		@DisplayName("setUrl() delegates to the browser when it is not disposed")
		void setUrlDelegatesWhenLive() throws Exception {
			OpenCodeView view = new OpenCodeView();
			IBrowser browser = mock(IBrowser.class);
			injectBrowser(view, browser);
			view.setUrl("http://127.0.0.1:8183/servoy_ai/");
			verify(browser).isDisposed();
			verify(browser).setUrl("http://127.0.0.1:8183/servoy_ai/");
			verifyNoMoreInteractions(browser);
		}

		@Test
		@DisplayName("setUrl() is a no-op when the browser is disposed")
		void setUrlNoOpWhenDisposed() throws Exception {
			OpenCodeView view = new OpenCodeView();
			IBrowser browser = mock(IBrowser.class);
			when(browser.isDisposed()).thenReturn(true);
			injectBrowser(view, browser);
			view.setUrl("http://ignored/");
			verify(browser, never()).setUrl(any());
		}

		@Test
		@DisplayName("setUrl() is a no-op (no NPE) when there is no browser at all")
		void setUrlNoOpWhenNoBrowser() {
			OpenCodeView view = new OpenCodeView();
			assertDoesNotThrow(() -> view.setUrl("http://ignored/"),
					"setUrl must tolerate a null browser without throwing");
		}
	}
}
