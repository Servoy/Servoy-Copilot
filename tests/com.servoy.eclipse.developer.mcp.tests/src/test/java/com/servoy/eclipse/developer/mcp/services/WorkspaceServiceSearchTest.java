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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.servoy.eclipse.developer.mcp.services.WorkspaceService;
import com.servoy.eclipse.developer.mcp.services.WorkspaceService.SearchResult;
import com.servoy.eclipse.developer.mcp.services.WorkspaceService.SearchResults;

/**
 * Plain unit tests (no Eclipse workbench) for the SVY-21523 search-result-cap
 * feature. Covers everything observable without a live workspace: the
 * {@link SearchResults} record contract, the {@code SEARCH_MAX_RESULTS_DEFAULT}
 * constant and the unchanged argument validation of the public search methods.
 * The maxResults parsing and the truncation-vs-plain header of the ServoyIdeServer
 * tools are tested in {@code ServoyIdeServerTest}, next to that class.
 * <p>
 * The search itself requires a workspace and is exercised by the integration
 * tests; it is deliberately not run here.
 */
public class WorkspaceServiceSearchTest {
	private WorkspaceService service;

	@BeforeEach
	void setUp() {
		service = new WorkspaceService();
	}

	// --- SearchResults record shape / accessors ------------------------------

	@Test
	@DisplayName("SearchResults exposes matches() and truncated() accessors")
	void searchResultsAccessors() {
		SearchResult match = new SearchResult("/proj/file.js", 7, "var x = foundset;");
		List<SearchResult> matches = List.of(match);

		SearchResults truncatedResults = new SearchResults(matches, true);
		assertSame(matches, truncatedResults.matches());
		assertTrue(truncatedResults.truncated());

		SearchResults completeResults = new SearchResults(matches, false);
		assertEquals(matches, completeResults.matches());
		assertFalse(completeResults.truncated());
	}

	@Test
	@DisplayName("SearchResults carries an empty match list without truncation")
	void searchResultsEmptyMatches() {
		SearchResults results = new SearchResults(List.of(), false);
		assertNotNull(results.matches());
		assertTrue(results.matches().isEmpty());
		assertFalse(results.truncated());
	}

	@Test
	@DisplayName("SearchResults equality is value based")
	void searchResultsEquality() {
		SearchResult match = new SearchResult("/proj/file.js", 1, "foundset");
		SearchResults a = new SearchResults(List.of(match), true);
		SearchResults b = new SearchResults(List.of(match), true);
		assertEquals(a, b);
		assertEquals(a.hashCode(), b.hashCode());

		SearchResults differentFlag = new SearchResults(List.of(match), false);
		assertNotEquals(differentFlag, a);
	}

	@Test
	@DisplayName("SearchResult record exposes filePath, lineNumber and lineContent")
	void searchResultAccessors() {
		SearchResult r = new SearchResult("/proj/a.js", 42, "  application.output('hi');  ");
		assertEquals("/proj/a.js", r.filePath());
		assertEquals(42, r.lineNumber());
		assertEquals("  application.output('hi');  ", r.lineContent());
	}

	// --- SEARCH_MAX_RESULTS_DEFAULT constant ---------------------------------

	@Test
	@DisplayName("SEARCH_MAX_RESULTS_DEFAULT is 500")
	void defaultCapIs500() {
		assertEquals(500, WorkspaceService.SEARCH_MAX_RESULTS_DEFAULT);
	}

	// --- argument validation unchanged --------------------------------------

	@Test
	@DisplayName("fileSearch(null) still throws IllegalArgumentException")
	void fileSearchNullTextThrows() {
		assertThrows(IllegalArgumentException.class, () -> service.fileSearch(null, new String[0]));
		assertThrows(IllegalArgumentException.class,
				() -> service.fileSearch(null, WorkspaceService.SEARCH_MAX_RESULTS_DEFAULT, new String[0]));
	}

	@Test
	@DisplayName("fileSearch(blank) still throws IllegalArgumentException")
	void fileSearchBlankTextThrows() {
		assertThrows(IllegalArgumentException.class, () -> service.fileSearch("   ", new String[0]));
		assertThrows(IllegalArgumentException.class, () -> service.fileSearch("", 10, new String[0]));
	}

	@Test
	@DisplayName("fileSearchRegExp(null) still throws IllegalArgumentException")
	void fileSearchRegExpNullPatternThrows() {
		assertThrows(IllegalArgumentException.class, () -> service.fileSearchRegExp(null, new String[0]));
		assertThrows(IllegalArgumentException.class,
				() -> service.fileSearchRegExp(null, WorkspaceService.SEARCH_MAX_RESULTS_DEFAULT, new String[0]));
	}

	@Test
	@DisplayName("fileSearchRegExp(blank) still throws IllegalArgumentException")
	void fileSearchRegExpBlankPatternThrows() {
		assertThrows(IllegalArgumentException.class, () -> service.fileSearchRegExp("   ", new String[0]));
		assertThrows(IllegalArgumentException.class, () -> service.fileSearchRegExp("", 10, new String[0]));
	}

}
