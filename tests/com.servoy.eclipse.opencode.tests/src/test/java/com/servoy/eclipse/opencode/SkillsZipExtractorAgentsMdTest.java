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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SkillsZipExtractorAgentsMdTest {

	@TempDir
	Path tmp;

	private String oldZip;
	private String oldOverwrite;

	@BeforeEach
	void saveProperties() {
		oldZip = System.getProperty(SkillsZipExtractor.SKILLS_ZIP_PROPERTY);
		oldOverwrite = System.getProperty(SkillsZipExtractor.SKILL_OVERWRITE_PROPERTY);
	}

	@AfterEach
	void restoreProperties() {
		restore(SkillsZipExtractor.SKILLS_ZIP_PROPERTY, oldZip);
		restore(SkillsZipExtractor.SKILL_OVERWRITE_PROPERTY, oldOverwrite);
	}

	private static void restore(String key, String value) {
		if (value == null)
			System.clearProperty(key);
		else
			System.setProperty(key, value);
	}

	private static byte[] zipWithAgentsMd(String content) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (ZipOutputStream zos = new ZipOutputStream(bytes)) {
			zos.putNextEntry(new ZipEntry("AGENTS.MD"));
			zos.write(content.getBytes(StandardCharsets.UTF_8));
			zos.closeEntry();
		}
		return bytes.toByteArray();
	}

	@Test
	@DisplayName("a missing zip source leaves the project root untouched")
	void missingZipSource() throws IOException {
		System.setProperty(SkillsZipExtractor.SKILLS_ZIP_PROPERTY, tmp.resolve("does-not-exist.zip").toString());
		Path root = Files.createDirectories(tmp.resolve("project"));

		SkillsZipExtractor.updateAgentsMdForProject(root);

		assertFalse(Files.exists(root.resolve("AGENTS.MD")));
	}

	@Test
	@DisplayName("SERVOY_SKILL_OVERWRITE=false skips the AGENTS.MD update")
	void overwriteDisabled() throws IOException {
		Path zip = tmp.resolve("skills.zip");
		Files.write(zip, zipWithAgentsMd("hello\n"));
		System.setProperty(SkillsZipExtractor.SKILLS_ZIP_PROPERTY, zip.toString());
		System.setProperty(SkillsZipExtractor.SKILL_OVERWRITE_PROPERTY, "false");
		Path root = Files.createDirectories(tmp.resolve("project"));

		SkillsZipExtractor.updateAgentsMdForProject(root);

		assertFalse(Files.exists(root.resolve("AGENTS.MD")));
	}

	@Test
	@DisplayName("a real zip file creates AGENTS.MD in the project root")
	void realZipCreatesAgentsMd() throws IOException {
		Path zip = tmp.resolve("skills.zip");
		Files.write(zip, zipWithAgentsMd("# Agents\nsome content\n"));
		System.setProperty(SkillsZipExtractor.SKILLS_ZIP_PROPERTY, zip.toString());
		System.clearProperty(SkillsZipExtractor.SKILL_OVERWRITE_PROPERTY);
		Path root = Files.createDirectories(tmp.resolve("project"));

		SkillsZipExtractor.updateAgentsMdForProject(root);

		Path agentsMd = root.resolve("AGENTS.MD");
		assertTrue(Files.exists(agentsMd));
		assertTrue(Files.readString(agentsMd, StandardCharsets.UTF_8).contains("some content"));
	}

	@Test
	@DisplayName("the byte[] overload writes AGENTS.MD from the zip bytes")
	void bytesOverload() throws IOException {
		Path root = Files.createDirectories(tmp.resolve("project"));

		SkillsZipExtractor.updateAgentsMdForProject(zipWithAgentsMd("# From bytes\n"), root);

		assertTrue(Files.readString(root.resolve("AGENTS.MD"), StandardCharsets.UTF_8).contains("From bytes"));
	}
}
