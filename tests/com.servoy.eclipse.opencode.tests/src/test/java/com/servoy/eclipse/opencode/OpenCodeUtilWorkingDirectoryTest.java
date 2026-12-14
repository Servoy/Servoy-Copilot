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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;

import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.runtime.IPath;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class OpenCodeUtilWorkingDirectoryTest {

	@TempDir
	Path tmp;

	@Test
	@DisplayName("an active project path wins over the fallback")
	void activeWins() {
		assertEquals("/solution", OpenCodeUtil.resolveWorkingDirectory(() -> "/solution", () -> "/workspace"));
	}

	@Test
	@DisplayName("without an active path the fallback is returned as is")
	void fallbackUsed() {
		assertEquals("/workspace", OpenCodeUtil.resolveWorkingDirectory(() -> null, () -> "/workspace"));
	}

	@Test
	@DisplayName("the fallback is not walked up to a parent git root")
	void fallbackNotGitWalked() throws Exception {
		Files.createDirectories(tmp.resolve(".git"));
		Path workspace = Files.createDirectories(tmp.resolve("inner").resolve("workspace"));

		String result = OpenCodeUtil.resolveWorkingDirectory(() -> null, workspace::toString);

		assertEquals(workspace.toString(), result);
	}

	@Test
	@DisplayName("null when both the active path and the fallback are unavailable")
	void bothNull() {
		assertNull(OpenCodeUtil.resolveWorkingDirectory(() -> null, () -> null));
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { " ", "   ", "\t\n" })
	@DisplayName("a blank active path counts as absent")
	void blankActiveUsesFallback(String blank) {
		assertEquals("/workspace", OpenCodeUtil.resolveWorkingDirectory(() -> blank, () -> "/workspace"));
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { " ", "\t" })
	@DisplayName("a blank fallback counts as absent")
	void blankFallbackIsNull(String blank) {
		assertNull(OpenCodeUtil.resolveWorkingDirectory(() -> null, () -> blank));
	}

	@Test
	@DisplayName("workspaceRootPath is null for a null root")
	void nullRoot() {
		assertNull(OpenCodeUtil.workspaceRootPath(null));
	}

	private static IWorkspaceRoot rootWithLocation(IPath location) {
		return (IWorkspaceRoot) Proxy.newProxyInstance(IWorkspaceRoot.class.getClassLoader(),
				new Class<?>[] { IWorkspaceRoot.class }, (proxy, method, args) -> {
					if ("getLocation".equals(method.getName()))
						return location;
					throw new UnsupportedOperationException(method.getName());
				});
	}

	private static IPath pathWithOsString(String osString) {
		return (IPath) Proxy.newProxyInstance(IPath.class.getClassLoader(), new Class<?>[] { IPath.class },
				(proxy, method, args) -> {
					if ("toOSString".equals(method.getName()))
						return osString;
					throw new UnsupportedOperationException(method.getName());
				});
	}

	@Test
	@DisplayName("workspaceRootPath is null when the root has no location")
	void nullLocation() {
		assertNull(OpenCodeUtil.workspaceRootPath(rootWithLocation(null)));
	}

	@Test
	@DisplayName("workspaceRootPath returns the OS string of the root location")
	void normalLocation() {
		assertEquals("/ws/root", OpenCodeUtil.workspaceRootPath(rootWithLocation(pathWithOsString("/ws/root"))));
	}
}