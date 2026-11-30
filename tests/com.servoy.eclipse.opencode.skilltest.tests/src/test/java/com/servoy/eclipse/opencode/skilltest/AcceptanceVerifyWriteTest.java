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

package com.servoy.eclipse.opencode.skilltest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

class AcceptanceVerifyWriteTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	@TempDir
	Path tmp;

	private File baseline(String json) throws Exception {
		File folder = tmp.resolve("b").toFile();
		folder.mkdirs();
		Files.writeString(new File(folder, "baseline.json").toPath(), json, StandardCharsets.UTF_8);
		return folder;
	}

	private JsonNode read(File folder) throws Exception {
		return MAPPER.readTree(new File(folder, "baseline.json"));
	}

	private static final String WITH_BOTH = "{\"id\":\"b\",\"budget\":[{\"metric\":\"tokens\",\"baselineValue\":1}],"
			+ "\"verify\":{\"jsunit\":{\"scripts\":[\"scopes/v.js\"],\"scope\":\"v\",\"required\":true},"
			+ "\"acceptanceCriteria\":{\"criteria\":[\"old\"],\"judgeModel\":null,\"required\":true}}}";

	@Test
	@DisplayName("writing criteria replaces them and keeps the JSUnit block and other fields")
	void replacesCriteriaKeepsJsUnit() throws Exception {
		File folder = baseline(WITH_BOTH);

		BaselineLoader.writeAcceptanceVerify(folder,
				new Baseline.AcceptanceVerify(List.of("first", "second"), "kiro/some-model", false));

		JsonNode root = read(folder);
		JsonNode ac = root.path("verify").path("acceptanceCriteria");
		assertEquals(2, ac.path("criteria").size());
		assertEquals("second", ac.path("criteria").get(1).asText());
		assertEquals("kiro/some-model", ac.path("judgeModel").asText());
		assertFalse(ac.path("required").asBoolean(true));
		assertEquals("v", root.path("verify").path("jsunit").path("scope").asText());
		assertEquals(1, root.path("budget").size());
	}

	@Test
	@DisplayName("null criteria remove only the judge block; verify goes once it is empty")
	void removeCriteria() throws Exception {
		File folder = baseline(WITH_BOTH);
		BaselineLoader.writeAcceptanceVerify(folder, null);
		JsonNode root = read(folder);
		assertFalse(root.path("verify").has("acceptanceCriteria"));
		assertTrue(root.path("verify").has("jsunit"));

		File onlyJudge = tmp.resolve("c").toFile();
		onlyJudge.mkdirs();
		Files.writeString(new File(onlyJudge, "baseline.json").toPath(),
				"{\"id\":\"c\",\"verify\":{\"acceptanceCriteria\":{\"criteria\":[\"x\"]}}}", StandardCharsets.UTF_8);
		BaselineLoader.writeAcceptanceVerify(onlyJudge, new Baseline.AcceptanceVerify(List.of(), null, true));
		assertFalse(read(onlyJudge).has("verify"));
	}

	@Test
	@DisplayName("editing or removing JSUnit no longer drops the acceptance criteria")
	void jsUnitEditKeepsCriteria() throws Exception {
		File folder = baseline(WITH_BOTH);

		BaselineLoader.writeJsUnitVerify(folder, null, null, null);

		JsonNode root = read(folder);
		assertFalse(root.path("verify").has("jsunit"));
		assertEquals("old", root.path("verify").path("acceptanceCriteria").path("criteria").get(0).asText());
	}

	@Test
	@DisplayName("criteria written by the editor load back through the baseline loader")
	void roundTripThroughLoader() throws Exception {
		File folder = baseline("{\"id\":\"b\",\"title\":\"B\",\"active\":true,\"promptOverride\":\"p\"}");

		BaselineLoader.writeAcceptanceVerify(folder, new Baseline.AcceptanceVerify(List.of("only one"), null, true));

		Baseline b = BaselineLoader.load(folder);
		assertTrue(b.hasAcceptanceVerify());
		assertEquals(List.of("only one"), b.acceptanceVerify().criteria());
	}

	@Test
	@DisplayName("the editor splits criteria per non-blank line and trims them")
	void parseCriteria() {
		assertEquals(List.of("a", "b c"), AcceptanceCriteriaEditorDialog.parseCriteria("  a \r\n\n  b c\n   \n"));
		assertTrue(AcceptanceCriteriaEditorDialog.parseCriteria(null).isEmpty());
	}
}
