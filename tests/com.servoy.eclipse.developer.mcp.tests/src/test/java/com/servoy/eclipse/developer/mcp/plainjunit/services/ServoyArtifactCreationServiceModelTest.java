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
package com.servoy.eclipse.developer.mcp.plainjunit.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import com.servoy.base.query.IQueryConstants;
import com.servoy.eclipse.core.IDeveloperServoyModel;
import com.servoy.eclipse.developer.mcp.services.ServoyArtifactCreationService;
import com.servoy.eclipse.model.nature.ServoyProject;
import com.servoy.j2db.FlattenedSolution;
import com.servoy.j2db.persistence.Form;
import com.servoy.j2db.persistence.IPersist;
import com.servoy.j2db.persistence.ITable;
import com.servoy.j2db.persistence.IValidateName;
import com.servoy.j2db.persistence.Relation;
import com.servoy.j2db.persistence.RepositoryException;
import com.servoy.j2db.persistence.ScriptMethod;
import com.servoy.j2db.persistence.Solution;
import com.servoy.j2db.persistence.ValueList;
import com.servoy.j2db.util.UUID;

/**
 * Plain-JUnit (Jupiter) unit tests for {@link ServoyArtifactCreationService}'s
 * <em>own</em> building / validation / dispatch / result-formatting logic,
 * driven through the overridable {@code getServoyModel()} seam with a mocked
 * {@link IDeveloperServoyModel}.
 * <p>
 * The service grabs the model as the very first statement of
 * {@code createForm}, {@code createRelation}, {@code createValueList} and
 * {@code createFormWithFields} via the seam, so overriding it with a Mockito
 * mock reaches every model-side branch without a live workbench / app server /
 * DLTK. The Servoy core the model hands back ({@link ServoyProject},
 * {@link Solution}, {@link Form}, {@link Relation}, {@link ValueList}) is only
 * stubbed to return canned objects at the boundary so the service's own
 * branches run; the core's real behaviour is NOT asserted here (that belongs in
 * servoy-eclipse and in the {@code CreateArtifactsIntegrationTest} happy-path).
 * </p>
 * <p>
 * <b>What stays integration.</b> The {@code .dbi}/table lookups that go through
 * the static {@code ServoyModelFinder.getServoyModel()} (column-mapping on
 * {@code db:/} relations, {@code createFormWithFields}'s real column walk,
 * {@code ensureDbiForDataSource}) are not seamed and need the live app server -
 * so success here uses {@code mem:}/null datasources that skip those statics,
 * and the full table-backed paths are left to the integration suite. The
 * {@code AiBridge.applyEventMethod} wiring is a static the form success path
 * does not reach unless an event is requested, so the event tests use the
 * resolve-or-create skeleton helper directly (reflection) rather than the full
 * {@code createForm} events loop.
 * </p>
 *
 * @since 2026.11
 */
class ServoyArtifactCreationServiceModelTest {
	// =======================================================================
	// seam subclass + builders
	// =======================================================================

	/** A service whose {@code getServoyModel()} seam returns the supplied mock. */
	private static ServoyArtifactCreationService serviceWith(IDeveloperServoyModel model) {
		return new ServoyArtifactCreationService() {
			@Override
			protected IDeveloperServoyModel getServoyModel() {
				return model;
			}
		};
	}

	/** A model whose active project is the given one, with a null-returning validator. */
	private static IDeveloperServoyModel modelWith(ServoyProject project) {
		IDeveloperServoyModel model = mock(IDeveloperServoyModel.class);
		doReturn(project).when(model).getActiveProject();
		doReturn(mock(IValidateName.class)).when(model).getNameValidator();
		return model;
	}

	// -----------------------------------------------------------------------
	// createForm
	// -----------------------------------------------------------------------

	@Nested
	class CreateFormBranches {
		/**
		 * A project whose editing solution has no form of the given name and
		 * whose {@code createNewForm} returns the supplied mocked {@link Form};
		 * the editing flattened solution reports the given parent form (or none).
		 */
		private ServoyProject projectCreatingForm(Form created, FlattenedSolution fs) throws Exception {
			Solution solution = mock(Solution.class);
			doReturn(null).when(solution).getForm(anyString());
			doReturn(created).when(solution).createNewForm(any(), any(), anyString(), any(), org.mockito.ArgumentMatchers.anyBoolean(),
				any());
			ServoyProject project = mock(ServoyProject.class);
			doReturn(solution).when(project).getEditingSolution();
			doReturn(fs).when(project).getEditingFlattenedSolution();
			return project;
		}

		@Test
		@DisplayName("createForm throws when there is no active project")
		void noActiveProjectThrows() {
			IDeveloperServoyModel model = modelWith(null);
			RepositoryException ex = assertThrows(RepositoryException.class,
				() -> serviceWith(model).createForm("frm", null, 0, 0, null, null, null));
			assertEquals("No active Servoy solution project found", ex.getMessage());
		}

		@Test
		@DisplayName("createForm throws when the active project has no editing solution")
		void noEditingSolutionThrows() {
			ServoyProject project = mock(ServoyProject.class);
			doReturn(null).when(project).getEditingSolution();
			RepositoryException ex = assertThrows(RepositoryException.class,
				() -> serviceWith(modelWith(project)).createForm("frm", null, 0, 0, null, null, null));
			assertEquals("No active Servoy solution project found", ex.getMessage());
		}

		@Test
		@DisplayName("createForm requires a non-blank name")
		void blankNameThrows() {
			Solution solution = mock(Solution.class);
			ServoyProject project = mock(ServoyProject.class);
			doReturn(solution).when(project).getEditingSolution();
			ServoyArtifactCreationService svc = serviceWith(modelWith(project));
			assertEquals("Form name is required",
				assertThrows(RepositoryException.class, () -> svc.createForm("  ", null, 0, 0, null, null, null)).getMessage());
			assertEquals("Form name is required",
				assertThrows(RepositoryException.class, () -> svc.createForm(null, null, 0, 0, null, null, null)).getMessage());
		}

		@Test
		@DisplayName("createForm returns the already-exists message when the editing solution has the form")
		void duplicateFormReported() throws Exception {
			Solution solution = mock(Solution.class);
			doReturn("main").when(solution).getName();
			Form existing = mock(Form.class);
			doReturn(solution).when(existing).getRootObject();
			doReturn(existing).when(solution).getForm("frm");
			ServoyProject project = mock(ServoyProject.class);
			doReturn(solution).when(project).getEditingSolution();

			String result = serviceWith(modelWith(project)).createForm("frm", null, 0, 0, null, null, null);

			assertEquals("Form 'frm' already exists in solution 'main'.", result);
		}

		@Test
		@DisplayName("createForm (css) builds a BODY part, css-position form and reports the css size with defaults")
		void cssFormBuildsPartAndReportsSize() throws Exception {
			Form form = mock(Form.class);
			ServoyProject project = projectCreatingForm(form, null);

			String result = serviceWith(modelWith(project)).createForm("frm", null, 0, 0, null, null, null);

			// NAVIGATOR_NONE always set; css branch creates a BODY part + sets css position
			verify(form).setNavigatorID(Form.NAVIGATOR_NONE);
			verify(form).createNewPart(eq(com.servoy.j2db.persistence.Part.BODY), eq(480));
			verify(form).setUseCssPosition(Boolean.TRUE);
			verify(form, never()).setResponsiveLayout(org.mockito.ArgumentMatchers.anyBoolean());
			verify(project).saveEditingSolutionNodes(any(IPersist[].class), eq(true));

			assertTrue(result.startsWith("Form 'frm' created successfully"), result);
			assertTrue(result.contains("(css, 640x480)"), "default size + css label; got: " + result);
			assertFalse(result.contains("DataSource:"), "no datasource line when none given; got: " + result);
			assertFalse(result.contains("Extends:"), "no extends line when none given; got: " + result);
		}

		@Test
		@DisplayName("createForm (responsive) sets responsive layout, creates no part, and reports the responsive label + size")
		void responsiveFormSetsResponsiveLayout() throws Exception {
			Form form = mock(Form.class);
			ServoyProject project = projectCreatingForm(form, null);

			String result = serviceWith(modelWith(project)).createForm("frm", "responsive", 800, 600, null, null, null);

			verify(form).setNavigatorID(Form.NAVIGATOR_NONE);
			verify(form).setResponsiveLayout(true);
			verify(form, never()).createNewPart(anyInt(), anyInt());
			verify(form, never()).setUseCssPosition(any());
			assertTrue(result.contains("(responsive, 800x600)"), "explicit size + responsive label; got: " + result);
		}

		@Test
		@DisplayName("createForm wires a parent form resolved from the editing flattened solution")
		void extendsFormResolvedFromFlattenedSolution() throws Exception {
			Form form = mock(Form.class);
			Form parent = mock(Form.class);
			UUID parentUuid = UUID.randomUUID();
			doReturn(parentUuid).when(parent).getUUID();
			FlattenedSolution fs = mock(FlattenedSolution.class);
			doReturn(parent).when(fs).getForm("baseForm");
			ServoyProject project = projectCreatingForm(form, fs);

			String result = serviceWith(modelWith(project)).createForm("frm", null, 0, 0, "mem:t", "baseForm", null);

			verify(form).setExtendsForm(parent);
			verify(form).setExtendsID(parentUuid.toString());
			assertTrue(result.contains("DataSource: mem:t"), "datasource line present; got: " + result);
			assertTrue(result.contains("Extends: baseForm"), "extends line present; got: " + result);
		}

		@Test
		@DisplayName("createForm with an unresolved parent form skips inheritance but still succeeds")
		void extendsFormNotFoundSkipsInheritance() throws Exception {
			Form form = mock(Form.class);
			FlattenedSolution fs = mock(FlattenedSolution.class);
			doReturn(null).when(fs).getForm("missing");
			ServoyProject project = projectCreatingForm(form, fs);

			String result = serviceWith(modelWith(project)).createForm("frm", null, 0, 0, null, "missing", null);

			verify(form, never()).setExtendsForm(any());
			verify(form, never()).setExtendsID(anyString());
			assertTrue(result.startsWith("Form 'frm' created successfully"), result);
			assertTrue(result.contains("Extends: missing"), "the requested extends is still reported; got: " + result);
		}
	}

	// -----------------------------------------------------------------------
	// createRelation
	// -----------------------------------------------------------------------

	@Nested
	class CreateRelationBranches {
		/** A project creating the given relation, no existing relation of that name. */
		private ServoyProject projectCreatingRelation(Relation created) throws Exception {
			Solution solution = mock(Solution.class);
			doReturn(created).when(solution).createNewRelation(any(), anyString(), anyString(), anyString(), anyInt());
			ServoyProject project = mock(ServoyProject.class);
			doReturn(solution).when(project).getEditingSolution();
			return project;
		}

		@Test
		@DisplayName("createRelation throws without an active project / editing solution")
		void noActiveProjectThrows() {
			assertEquals("No active Servoy solution project found", assertThrows(RepositoryException.class,
				() -> serviceWith(modelWith(null)).createRelation("r", "db:/s/p", "db:/s/f", null, null, null)).getMessage());
		}

		@Test
		@DisplayName("createRelation validates name, primaryDataSource and foreignDataSource")
		void requiredArgsValidated() throws Exception {
			Solution solution = mock(Solution.class);
			ServoyProject project = mock(ServoyProject.class);
			doReturn(solution).when(project).getEditingSolution();
			ServoyArtifactCreationService svc = serviceWith(modelWith(project));

			assertEquals("Relation name is required", assertThrows(RepositoryException.class,
				() -> svc.createRelation(" ", "db:/s/p", "db:/s/f", null, null, null)).getMessage());
			assertEquals("primaryDataSource is required", assertThrows(RepositoryException.class,
				() -> svc.createRelation("r", "  ", "db:/s/f", null, null, null)).getMessage());
			assertEquals("foreignDataSource is required", assertThrows(RepositoryException.class,
				() -> svc.createRelation("r", "db:/s/p", null, null, null, null)).getMessage());
		}

		@Test
		@DisplayName("createRelation maps joinType 'inner' to INNER_JOIN, enables related-record creation, and reports INNER")
		void innerJoinMappedAndReported() throws Exception {
			Relation relation = mock(Relation.class);
			ServoyProject project = projectCreatingRelation(relation);

			String result = serviceWith(modelWith(project)).createRelation("r", "db:/s/p", "db:/s/f", null, null, "inner");

			verify(project.getEditingSolution()).createNewRelation(any(), eq("r"), eq("db:/s/p"), eq("db:/s/f"),
				eq(IQueryConstants.INNER_JOIN));
			verify(relation).setAllowCreationRelatedRecords(true);
			verify(project).saveEditingSolutionNodes(any(IPersist[].class), eq(true));
			assertTrue(result.startsWith("Relation 'r' created successfully"), result);
			assertTrue(result.contains("Primary: db:/s/p") && result.contains("Foreign: db:/s/f"), result);
			assertTrue(result.contains("Join: INNER"), "inner join label; got: " + result);
			assertFalse(result.contains("Mapping:"), "no mapping line when no columns given; got: " + result);
			assertFalse(result.contains("WARNING:"), "no warning when mapping not attempted; got: " + result);
		}

		@Test
		@DisplayName("createRelation maps any non-'inner' joinType to LEFT OUTER")
		void defaultJoinIsLeftOuter() throws Exception {
			Relation relation = mock(Relation.class);
			ServoyProject project = projectCreatingRelation(relation);

			String result = serviceWith(modelWith(project)).createRelation("r", "db:/s/p", "db:/s/f", null, null, null);

			verify(project.getEditingSolution()).createNewRelation(any(), eq("r"), eq("db:/s/p"), eq("db:/s/f"),
				eq(IQueryConstants.LEFT_OUTER_JOIN));
			assertTrue(result.contains("Join: LEFT OUTER"), "default join label; got: " + result);
		}

		@Test
		@DisplayName("createRelation auto-corrects a bare server/table datasource to db:/ before creating")
		void bareDatasourceCorrected() throws Exception {
			Relation relation = mock(Relation.class);
			ServoyProject project = projectCreatingRelation(relation);

			String result = serviceWith(modelWith(project)).createRelation("r", "s/p", "s/f", null, null, "inner");

			// the bare "s/p" / "s/f" are prefixed to "db:/s/p" / "db:/s/f" by correctDataSource
			verify(project.getEditingSolution()).createNewRelation(any(), eq("r"), eq("db:/s/p"), eq("db:/s/f"), anyInt());
			assertTrue(result.contains("Primary: db:/s/p"), "corrected primary datasource reported; got: " + result);
		}
	}

	// -----------------------------------------------------------------------
	// createValueList
	// -----------------------------------------------------------------------

	@Nested
	class CreateValueListBranches {
		/** A project creating the given valuelist. */
		private ServoyProject projectCreatingValueList(ValueList created) throws Exception {
			Solution solution = mock(Solution.class);
			doReturn(created).when(solution).createNewValueList(any(), anyString());
			ServoyProject project = mock(ServoyProject.class);
			doReturn(solution).when(project).getEditingSolution();
			return project;
		}

		@Test
		@DisplayName("createValueList throws without an active project")
		void noActiveProjectThrows() {
			assertEquals("No active Servoy solution project found", assertThrows(RepositoryException.class,
				() -> serviceWith(modelWith(null)).createValueList("vl", "custom", "A", null, null, null, null)).getMessage());
		}

		@Test
		@DisplayName("createValueList requires a non-blank name")
		void blankNameThrows() {
			Solution solution = mock(Solution.class);
			ServoyProject project = mock(ServoyProject.class);
			doReturn(solution).when(project).getEditingSolution();
			assertEquals("ValueList name is required", assertThrows(RepositoryException.class,
				() -> serviceWith(modelWith(project)).createValueList(" ", "custom", "A", null, null, null, null)).getMessage());
		}

		@Test
		@DisplayName("createValueList 'custom' sets CUSTOM_VALUES (0) + custom values and reports the custom type")
		void customTypeSetsCustomValues() throws Exception {
			ValueList vl = mock(ValueList.class);
			ServoyProject project = projectCreatingValueList(vl);

			String result = serviceWith(modelWith(project)).createValueList("vl", "custom", "A\nB", null, null, null, null);

			verify(vl).setValueListType(0);
			verify(vl).setCustomValues("A\nB");
			verify(project).saveEditingSolutionNodes(any(IPersist[].class), eq(true));
			assertEquals("ValueList 'vl' created successfully (type: custom)", result);
		}

		@Test
		@DisplayName("createValueList 'related' sets DATABASE_VALUES (1), the relation name and display/return providers")
		void relatedTypeSetsRelationAndProviders() throws Exception {
			ValueList vl = mock(ValueList.class);
			ServoyProject project = projectCreatingValueList(vl);

			String result = serviceWith(modelWith(project))
				.createValueList("vl", "related", null, null, "orders_to_lines", "descr", "line_id");

			verify(vl).setValueListType(1);
			verify(vl).setRelationName("orders_to_lines");
			verify(vl).setDataProviderID1("descr");
			verify(vl).setDataProviderID2("line_id");
			assertEquals("ValueList 'vl' created successfully (type: related)", result);
		}

		@Test
		@DisplayName("createValueList 'global_method' sets GLOBAL_METHOD_VALUES (4) and the custom values")
		void globalMethodTypeSetsType4() throws Exception {
			ValueList vl = mock(ValueList.class);
			ServoyProject project = projectCreatingValueList(vl);

			String result = serviceWith(modelWith(project))
				.createValueList("vl", "global_method", "globals.myVlProvider", null, null, null, null);

			verify(vl).setValueListType(4);
			verify(vl).setCustomValues("globals.myVlProvider");
			assertEquals("ValueList 'vl' created successfully (type: global_method)", result);
		}

		@Test
		@DisplayName("createValueList with no type / datasource / relation falls back to the custom type")
		void defaultFallsBackToCustom() throws Exception {
			ValueList vl = mock(ValueList.class);
			ServoyProject project = projectCreatingValueList(vl);

			String result = serviceWith(modelWith(project)).createValueList("vl", null, "X\nY", null, null, null, null);

			verify(vl).setValueListType(0);
			verify(vl).setCustomValues("X\nY");
			assertEquals("ValueList 'vl' created successfully (type: custom)", result);
		}

		@Test
		@DisplayName("createValueList does NOT set the return provider when it equals the display provider")
		void returnEqualDisplayNotSet() throws Exception {
			ValueList vl = mock(ValueList.class);
			ServoyProject project = projectCreatingValueList(vl);

			serviceWith(modelWith(project)).createValueList("vl", "related", null, null, "rel", "same", "same");

			verify(vl).setDataProviderID1("same");
			verify(vl, never()).setDataProviderID2(anyString());
		}
	}

	// -----------------------------------------------------------------------
	// missing mem:/view: table -> WARNING, still saved (SVY-21564)
	// -----------------------------------------------------------------------

	@Nested
	class MissingTableWarning {
		/** A service whose model is the mock and whose table lookup answers from {@code tables} (absent key = not found). */
		private ServoyArtifactCreationService serviceWithTables(IDeveloperServoyModel model, Map<String, ITable> tables,
			boolean lookupThrows) {
			return new ServoyArtifactCreationService() {
				@Override
				protected IDeveloperServoyModel getServoyModel() {
					return model;
				}

				@Override
				protected ITable lookupTable(String ds) {
					if (lookupThrows) throw new IllegalStateException("boom");
					return tables.get(ds);
				}
			};
		}

		private ServoyProject projectCreatingValueList(ValueList created) throws Exception {
			Solution solution = mock(Solution.class);
			doReturn(created).when(solution).createNewValueList(any(), anyString());
			ServoyProject project = mock(ServoyProject.class);
			doReturn(solution).when(project).getEditingSolution();
			return project;
		}

		private ServoyProject projectCreatingRelation(Relation created) throws Exception {
			Solution solution = mock(Solution.class);
			doReturn(created).when(solution).createNewRelation(any(), anyString(), anyString(), anyString(), anyInt());
			ServoyProject project = mock(ServoyProject.class);
			doReturn(solution).when(project).getEditingSolution();
			return project;
		}

		@Test
		@DisplayName("createValueList saves and appends a WARNING when the mem: table is missing")
		void valueListMissingMemTableWarns() throws Exception {
			ValueList vl = mock(ValueList.class);
			ServoyProject project = projectCreatingValueList(vl);

			String result = serviceWithTables(modelWith(project), Collections.emptyMap(), false)
				.createValueList("vl", "database", null, "mem:custmers", null, "name", null);

			verify(project).saveEditingSolutionNodes(any(IPersist[].class), eq(true));
			verify(vl).setDataSource("mem:custmers");
			assertTrue(result.startsWith("ValueList 'vl' created successfully (type: database)"), result);
			assertTrue(result.contains("\n  WARNING: Table not found for 'mem:custmers'"), result);
		}

		@Test
		@DisplayName("createValueList warns for a missing view: table too")
		void valueListMissingViewTableWarns() throws Exception {
			ServoyProject project = projectCreatingValueList(mock(ValueList.class));

			String result = serviceWithTables(modelWith(project), Collections.emptyMap(), false)
				.createValueList("vl", "database", null, "view:nope", null, null, null);

			assertTrue(result.contains("WARNING: Table not found for 'view:nope'"), result);
		}

		@Test
		@DisplayName("createValueList adds no warning when the mem: table resolves")
		void valueListExistingTableNoWarning() throws Exception {
			ServoyProject project = projectCreatingValueList(mock(ValueList.class));
			Map<String, ITable> tables = Map.of("mem:customers", mock(ITable.class));

			String result = serviceWithTables(modelWith(project), tables, false)
				.createValueList("vl", "database", null, "mem:customers", null, null, null);

			assertEquals("ValueList 'vl' created successfully (type: database)", result);
		}

		@Test
		@DisplayName("createValueList adds no warning and does not look up a custom valuelist")
		void valueListCustomNoLookup() throws Exception {
			ServoyProject project = projectCreatingValueList(mock(ValueList.class));

			String result = serviceWithTables(modelWith(project), Collections.emptyMap(), true)
				.createValueList("vl", "custom", "A\nB", null, null, null, null);

			assertEquals("ValueList 'vl' created successfully (type: custom)", result);
		}

		@Test
		@DisplayName("createValueList does not warn for a db:/ datasource (only mem:/view: are checked)")
		void valueListDbDatasourceNotChecked() throws Exception {
			ServoyProject project = projectCreatingValueList(mock(ValueList.class));

			String result = serviceWithTables(modelWith(project), Collections.emptyMap(), true)
				.createValueList("vl", "database", null, "db:/nodb_server/nope", null, null, null);

			assertFalse(result.contains("WARNING:"), result);
		}

		@Test
		@DisplayName("createValueList still succeeds, without a warning, when the table lookup throws")
		void valueListLookupThrowsIsSwallowed() throws Exception {
			ServoyProject project = projectCreatingValueList(mock(ValueList.class));

			String result = serviceWithTables(modelWith(project), Collections.emptyMap(), true)
				.createValueList("vl", "database", null, "mem:customers", null, null, null);

			assertTrue(result.startsWith("ValueList 'vl' created successfully"), result);
			assertFalse(result.contains("WARNING:"), result);
		}

		@Test
		@DisplayName("createRelation saves and warns once per missing table (primary and foreign)")
		void relationBothMissingWarnsTwice() throws Exception {
			Relation relation = mock(Relation.class);
			ServoyProject project = projectCreatingRelation(relation);

			String result = serviceWithTables(modelWith(project), Collections.emptyMap(), false)
				.createRelation("r", "mem:a", "mem:b", null, null, null);

			verify(project).saveEditingSolutionNodes(any(IPersist[].class), eq(true));
			assertTrue(result.startsWith("Relation 'r' created successfully"), result);
			assertTrue(result.contains("WARNING: Table not found for 'mem:a'"), result);
			assertTrue(result.contains("WARNING: Table not found for 'mem:b'"), result);
		}

		@Test
		@DisplayName("createRelation warns only for the missing side")
		void relationOneMissingWarnsOnce() throws Exception {
			ServoyProject project = projectCreatingRelation(mock(Relation.class));
			Map<String, ITable> tables = Map.of("mem:a", mock(ITable.class));

			String result = serviceWithTables(modelWith(project), tables, false)
				.createRelation("r", "mem:a", "mem:b", null, null, null);

			assertFalse(result.contains("'mem:a'. Saved"), result);
			assertTrue(result.contains("WARNING: Table not found for 'mem:b'"), result);
		}

		@Test
		@DisplayName("createRelation adds no warning when both tables resolve")
		void relationBothExistNoWarning() throws Exception {
			ServoyProject project = projectCreatingRelation(mock(Relation.class));
			Map<String, ITable> tables = Map.of("mem:a", mock(ITable.class), "mem:b", mock(ITable.class));

			String result = serviceWithTables(modelWith(project), tables, false)
				.createRelation("r", "mem:a", "mem:b", null, null, null);

			assertFalse(result.contains("WARNING:"), result);
		}

		@Test
		@DisplayName("createRelation does not warn for db:/ datasources")
		void relationDbNotChecked() throws Exception {
			ServoyProject project = projectCreatingRelation(mock(Relation.class));

			String result = serviceWithTables(modelWith(project), Collections.emptyMap(), true)
				.createRelation("r", "db:/s/p", "db:/s/f", null, null, null);

			assertFalse(result.contains("WARNING:"), result);
		}
	}

	// -----------------------------------------------------------------------
	// private helpers via reflection (no visibility widening)
	// -----------------------------------------------------------------------

	@Nested
	class SkeletonForEvent {
		private String skeleton(String eventName, String methodName) throws Exception {
			Method m = ServoyArtifactCreationService.class.getDeclaredMethod("skeletonForEvent", String.class, String.class);
			m.setAccessible(true);
			return (String) m.invoke(new ServoyArtifactCreationService(), eventName, methodName);
		}

		@Test
		@DisplayName("onRecordEditStop -> (record, event) with @return {Boolean}")
		void recordEditStop() throws Exception {
			String s = skeleton("onRecordEditStop", "doStop");
			assertTrue(s.contains("function doStop(record, event)"), s);
			assertTrue(s.contains("@param {JSRecord} record") && s.contains("@return {Boolean}"), s);
		}

		@Test
		@DisplayName("onElementDataChange -> (oldValue, newValue, event)")
		void elementDataChange() throws Exception {
			String s = skeleton("onElementDataChange", "chg");
			assertTrue(s.contains("function chg(oldValue, newValue, event)"), s);
			assertTrue(s.contains("@param {Object} oldValue") && s.contains("@param {Object} newValue"), s);
		}

		@Test
		@DisplayName("onSort -> (dataProviderID, asc, event), no @return")
		void sort() throws Exception {
			String s = skeleton("onSort", "srt");
			assertTrue(s.contains("function srt(dataProviderID, asc, event)"), s);
			assertFalse(s.contains("@return"), "onSort has no @return; got: " + s);
		}

		@Test
		@DisplayName("onBeforeHide -> (event) with @return {Boolean}")
		void beforeHide() throws Exception {
			String s = skeleton("onBeforeHide", "bh");
			assertTrue(s.contains("function bh(event)") && s.contains("@return {Boolean}"), s);
		}

		@Test
		@DisplayName("onShow -> (firstShow, event), per the Form method template")
		void show() throws Exception {
			String s = skeleton("onShow", "show");
			assertTrue(s.contains("function show(firstShow, event)"), s);
			assertTrue(s.contains("@param {Boolean} firstShow") && s.contains("@param {JSEvent} event"), s);
			assertFalse(s.contains("@return"), "onShow has no @return; got: " + s);
		}

		@Test
		@DisplayName("onBeforeRecordSelection -> (oldSelection, newSelection, event) with @return {Boolean}")
		void beforeRecordSelection() throws Exception {
			String s = skeleton("onBeforeRecordSelection", "sel");
			assertTrue(s.contains("function sel(oldSelection, newSelection, event)"), s);
			assertTrue(s.contains("@return {Boolean}"), s);
		}

		@Test
		@DisplayName("an unlisted event falls back to a plain (event) skeleton")
		void defaultEvent() throws Exception {
			String s = skeleton("onLoad", "load");
			assertTrue(s.contains("function load(event)"), s);
			assertTrue(s.contains("@param {JSEvent} event"), s);
			assertTrue(s.contains("// TODO: implement"), s);
		}
	}

	@Nested
	class ResolveOrCreateMethod {
		private String resolve(ServoyArtifactCreationService svc, Form form, String methodName, String eventName,
			IValidateName validator) throws Throwable {
			Method m = ServoyArtifactCreationService.class.getDeclaredMethod("resolveOrCreateMethod", Form.class, String.class,
				String.class, IValidateName.class);
			m.setAccessible(true);
			try {
				return (String) m.invoke(svc, form, methodName, eventName, validator);
			} catch (InvocationTargetException ite) {
				throw ite.getCause();
			}
		}

		@Test
		@DisplayName("an existing method of the same name is reused (no new method created)")
		void reusesExistingMethod() throws Throwable {
			UUID uuid = UUID.randomUUID();
			ScriptMethod existing = mock(ScriptMethod.class);
			doReturn("doIt").when(existing).getName();
			doReturn(uuid).when(existing).getUUID();
			Form form = mock(Form.class);
			doReturn(Collections.singletonList(existing).iterator()).when(form).getScriptMethods(false);

			String result = resolve(new ServoyArtifactCreationService(), form, "doIt", "onShow", mock(IValidateName.class));

			assertEquals(uuid.toString(), result);
			verify(form, never()).createNewScriptMethod(any(), anyString());
		}

		@Test
		@DisplayName("a missing method is created with the per-event skeleton as its declaration")
		void createsNewMethodWithSkeleton() throws Throwable {
			UUID uuid = UUID.randomUUID();
			ScriptMethod created = mock(ScriptMethod.class);
			doReturn(uuid).when(created).getUUID();
			Form form = mock(Form.class);
			doReturn(Collections.<ScriptMethod> emptyList().iterator()).when(form).getScriptMethods(false);
			doReturn(created).when(form).createNewScriptMethod(any(), eq("newM"));

			String result = resolve(new ServoyArtifactCreationService(), form, "newM", "onSort", mock(IValidateName.class));

			assertEquals(uuid.toString(), result);
			ArgumentCaptor<String> decl = ArgumentCaptor.forClass(String.class);
			verify(created).setDeclaration(decl.capture());
			assertTrue(decl.getValue().contains("function newM(dataProviderID, asc, event)"),
				"the onSort skeleton is used; got: " + decl.getValue());
		}
	}

	@Nested
	class FormatColumnLabel {
		private String format(String columnName) throws Exception {
			Method m = ServoyArtifactCreationService.class.getDeclaredMethod("formatColumnLabel", String.class);
			m.setAccessible(true);
			return (String) m.invoke(new ServoyArtifactCreationService(), columnName);
		}

		@Test
		@DisplayName("underscores/hyphens become spaces and each word is capitalized")
		void humanizesColumnNames() throws Exception {
			assertEquals("Customer Id", format("customer_id"));
			assertEquals("First Name", format("first-name"));
			assertEquals("Name", format("name"));
		}
	}

	@Nested
	class CreateCssPosition {
		private String position(int left, int right, int top, int bottom, int width, int height) throws Exception {
			Method m = ServoyArtifactCreationService.class.getDeclaredMethod("createCssPosition", int.class, int.class, int.class,
				int.class, int.class, int.class);
			m.setAccessible(true);
			return (String) m.invoke(new ServoyArtifactCreationService(), left, right, top, bottom, width, height);
		}

		@Test
		@DisplayName("non-negative coordinates become '<n>px' and negatives become '-1', in top,right,bottom,left,width,height order")
		void formatsCssPositionString() throws Exception {
			// serialized order is top,right,bottom,left,width,height
			// args are (left=10, right=-1, top=20, bottom=-1, width=150, height=30)
			assertEquals("20px,-1,-1,10px,150px,30px", position(10, -1, 20, -1, 150, 30));
			assertEquals("0px,0px,0px,0px,0px,0px", position(0, 0, 0, 0, 0, 0));
		}
	}

	// -----------------------------------------------------------------------
	// SVY-21842: create in a module / import hook via solutionName
	// -----------------------------------------------------------------------

	@Nested
	class TargetSolution {
		private ServoyProject activeProject;
		private Solution activeSolution;
		private FlattenedSolution fs;
		private ServoyProject moduleProject;
		private Solution moduleSolution;
		private ServoyProject hookProject;
		private Solution hookSolution;
		private IDeveloperServoyModel model;

		private ServoyProject project(String name, Solution solution) {
			IProject p = mock(IProject.class);
			doReturn(name).when(p).getName();
			ServoyProject sp = mock(ServoyProject.class);
			doReturn(p).when(sp).getProject();
			doReturn(solution).when(sp).getEditingSolution();
			return sp;
		}

		private Solution solution(String name) {
			Solution s = mock(Solution.class);
			doReturn(name).when(s).getName();
			return s;
		}

		/** A persist of the given type whose root object is a solution of the given name. */
		private <T extends IPersist> T ownedBy(Class<T> type, String owner) {
			T persist = mock(type);
			Solution root = solution(owner);
			doReturn(root).when(persist).getRootObject();
			return persist;
		}

		/**
		 * Active solution 'main' with module 'mod' and import hook 'hook' (all three
		 * in getModulesOfActiveProject), plus a workspace solution 'other' that is
		 * not part of the active solution.
		 */
		@org.junit.jupiter.api.BeforeEach
		void setUp() {
			activeSolution = solution("main");
			activeProject = project("main", activeSolution);
			fs = mock(FlattenedSolution.class);
			doReturn(fs).when(activeProject).getEditingFlattenedSolution();
			moduleSolution = solution("mod");
			moduleProject = project("mod", moduleSolution);
			hookSolution = solution("hook");
			hookProject = project("hook", hookSolution);
			model = modelWith(activeProject);
			doReturn(new ServoyProject[] { activeProject, moduleProject, hookProject }).when(model).getModulesOfActiveProject();
			ServoyProject other = project("other", solution("other"));
			doReturn(other).when(model).getServoyProject("other");
		}

		// ---- resolveTargetProject -------------------------------------------------

		@ParameterizedTest
		@NullAndEmptySource
		@ValueSource(strings = { "   " })
		@DisplayName("resolveTargetProject returns the active project for a null/blank solutionName")
		void nullOrBlankResolvesToActive(String solutionName) throws Exception {
			assertSame(activeProject, serviceWith(model).resolveTargetProject(solutionName));
		}

		@Test
		@DisplayName("resolveTargetProject returns a module of the active solution by its (trimmed) name")
		void moduleNameResolvesToModule() throws Exception {
			assertSame(moduleProject, serviceWith(model).resolveTargetProject(" mod "));
		}

		@Test
		@DisplayName("resolveTargetProject accepts an import hook of the active solution")
		void importHookResolves() throws Exception {
			assertSame(hookProject, serviceWith(model).resolveTargetProject("hook"));
		}

		@Test
		@DisplayName("resolveTargetProject rejects a workspace solution that is not the active solution or one of its modules")
		void nonModuleWorkspaceSolutionRejected() {
			RepositoryException ex = assertThrows(RepositoryException.class, () -> serviceWith(model).resolveTargetProject("other"));
			assertEquals("Solution 'other' is not the active solution or one of its modules (active solution: 'main'). " +
				"Add it as a module of 'main' first; do not activate it.", ex.getMessage());
			verify(model, never()).setActiveProject(any(), org.mockito.ArgumentMatchers.anyBoolean());
		}

		@Test
		@DisplayName("resolveTargetProject reports an unknown name as not found in the workspace")
		void unknownNameNotFound() {
			RepositoryException ex = assertThrows(RepositoryException.class, () -> serviceWith(model).resolveTargetProject("nope"));
			assertEquals("Solution 'nope' not found in the workspace.", ex.getMessage());
		}

		@Test
		@DisplayName("resolveTargetProject throws the existing error when there is no active project")
		void noActiveProject() {
			IDeveloperServoyModel noActive = modelWith(null);
			RepositoryException ex = assertThrows(RepositoryException.class, () -> serviceWith(noActive).resolveTargetProject("mod"));
			assertEquals("No active Servoy solution project found", ex.getMessage());
		}

		@Test
		@DisplayName("resolveTargetProject rejects a module whose editing solution is null")
		void moduleWithoutEditingSolution() {
			doReturn(null).when(moduleProject).getEditingSolution();
			RepositoryException ex = assertThrows(RepositoryException.class, () -> serviceWith(model).resolveTargetProject("mod"));
			assertEquals("Cannot get editing solution for 'mod'", ex.getMessage());
		}

		// ---- creation in the module ----------------------------------------------

		@Test
		@DisplayName("createForm with solutionName=module creates and saves in the module, names it, and activates nothing")
		void createFormInModule() throws Exception {
			Form form = mock(Form.class);
			doReturn(form).when(moduleSolution).createNewForm(any(), any(), anyString(), any(), org.mockito.ArgumentMatchers.anyBoolean(),
				any());

			String result = serviceWith(model).createForm("f", null, 0, 0, null, null, null, "mod");

			verify(moduleSolution).createNewForm(any(), any(), eq("f"), any(), org.mockito.ArgumentMatchers.anyBoolean(), any());
			verify(activeSolution, never()).createNewForm(any(), any(), anyString(), any(), org.mockito.ArgumentMatchers.anyBoolean(), any());
			verify(moduleProject).saveEditingSolutionNodes(any(IPersist[].class), eq(true));
			verify(activeProject, never()).saveEditingSolutionNodes(any(IPersist[].class), org.mockito.ArgumentMatchers.anyBoolean());
			verify(model, never()).setActiveProject(any(), org.mockito.ArgumentMatchers.anyBoolean());
			assertEquals("Form 'f' created successfully in solution 'mod' (css, 640x480)", result);
		}

		@Test
		@DisplayName("createForm with solutionName=the active solution keeps the unchanged success text")
		void createFormInActiveKeepsText() throws Exception {
			doReturn(mock(Form.class)).when(activeSolution).createNewForm(any(), any(), anyString(), any(),
				org.mockito.ArgumentMatchers.anyBoolean(), any());

			String result = serviceWith(model).createForm("f", null, 0, 0, null, null, null, "main");

			assertEquals("Form 'f' created successfully (css, 640x480)", result);
		}

		@Test
		@DisplayName("createFormWithFields with solutionName=module creates and saves in the module")
		void createFormWithFieldsInModule() throws Exception {
			Form form = mock(Form.class);
			doReturn(mock(com.servoy.j2db.persistence.WebComponent.class)).when(form).createNewWebComponent(anyString(), anyString());
			doReturn(form).when(moduleSolution).createNewForm(any(), any(), anyString(), any(), org.mockito.ArgumentMatchers.anyBoolean(),
				any());
			com.servoy.j2db.persistence.Column column = mock(com.servoy.j2db.persistence.Column.class);
			doReturn("name").when(column).getName();
			com.servoy.j2db.query.ColumnType columnType = mock(com.servoy.j2db.query.ColumnType.class);
			doReturn(Integer.valueOf(java.sql.Types.VARCHAR)).when(columnType).getSqlType();
			doReturn(columnType).when(column).getColumnType();
			ITable table = mock(ITable.class);
			doReturn(java.util.List.of(column)).when(table).getColumns();
			com.servoy.eclipse.model.extensions.IDataSourceManager dsm = mock(com.servoy.eclipse.model.extensions.IDataSourceManager.class);
			doReturn(table).when(dsm).getDataSource("db:/srv/t");
			com.servoy.eclipse.model.extensions.IServoyModel finderModel = mock(com.servoy.eclipse.model.extensions.IServoyModel.class);
			doReturn(dsm).when(finderModel).getDataSourceManager();

			String result;
			try (org.mockito.MockedStatic<com.servoy.eclipse.model.ServoyModelFinder> finder = org.mockito.Mockito
				.mockStatic(com.servoy.eclipse.model.ServoyModelFinder.class)) {
				finder.when(com.servoy.eclipse.model.ServoyModelFinder::getServoyModel).thenReturn(finderModel);
				result = serviceWith(model).createFormWithFields("f", "db:/srv/t", "css", null, "mod");
			}

			verify(moduleSolution).createNewForm(any(), any(), eq("f"), eq("db:/srv/t"), eq(true), any());
			verify(activeSolution, never()).createNewForm(any(), any(), anyString(), any(), org.mockito.ArgumentMatchers.anyBoolean(), any());
			verify(moduleProject).saveEditingSolutionNodes(any(IPersist[].class), eq(true));
			verify(model, never()).setActiveProject(any(), org.mockito.ArgumentMatchers.anyBoolean());
			assertTrue(result.startsWith("Form 'f' created successfully in solution 'mod' (css-position)"), result);
		}

		@Test
		@DisplayName("createRelation with solutionName=module creates and saves in the module")
		void createRelationInModule() throws Exception {
			doReturn(mock(Relation.class)).when(moduleSolution).createNewRelation(any(), anyString(), anyString(), anyString(), anyInt());

			String result = serviceWith(model).createRelation("r", "db:/s/p", "db:/s/f", null, null, null, "mod");

			verify(moduleSolution).createNewRelation(any(), eq("r"), eq("db:/s/p"), eq("db:/s/f"), anyInt());
			verify(activeSolution, never()).createNewRelation(any(), anyString(), anyString(), anyString(), anyInt());
			verify(moduleProject).saveEditingSolutionNodes(any(IPersist[].class), eq(true));
			verify(model, never()).setActiveProject(any(), org.mockito.ArgumentMatchers.anyBoolean());
			assertTrue(result.startsWith("Relation 'r' created successfully in solution 'mod'\n"), result);
		}

		@Test
		@DisplayName("createValueList with solutionName=module creates and saves in the module")
		void createValueListInModule() throws Exception {
			doReturn(mock(ValueList.class)).when(moduleSolution).createNewValueList(any(), anyString());

			String result = serviceWith(model).createValueList("v", "custom", "A", null, null, null, null, "mod");

			verify(moduleSolution).createNewValueList(any(), eq("v"));
			verify(activeSolution, never()).createNewValueList(any(), anyString());
			verify(moduleProject).saveEditingSolutionNodes(any(IPersist[].class), eq(true));
			verify(model, never()).setActiveProject(any(), org.mockito.ArgumentMatchers.anyBoolean());
			assertEquals("ValueList 'v' created successfully in solution 'mod' (type: custom)", result);
		}

		@Test
		@DisplayName("createValueList with an invalid solutionName throws before anything is created")
		void createValueListInvalidTarget() throws Exception {
			RepositoryException ex = assertThrows(RepositoryException.class,
				() -> serviceWith(model).createValueList("v", "custom", "A", null, null, null, null, "other"));
			assertTrue(ex.getMessage().startsWith("Solution 'other' is not the active solution or one of its modules"), ex.getMessage());
			verify(activeSolution, never()).createNewValueList(any(), anyString());
		}

		// ---- duplicates across the flattened solution ------------------------------

		@Test
		@DisplayName("createForm reports a form of a sibling module (via the flattened solution) as already existing and creates nothing")
		void duplicateInSiblingModule() throws Exception {
			Form existing = ownedBy(Form.class, "other_mod");
			doReturn(existing).when(fs).getForm("n");

			String result = serviceWith(model).createForm("n", null, 0, 0, null, null, null, "mod");

			assertEquals("Form 'n' already exists in solution 'other_mod'.", result);
			verify(moduleSolution, never()).createNewForm(any(), any(), anyString(), any(), org.mockito.ArgumentMatchers.anyBoolean(), any());
			verify(moduleProject, never()).saveEditingSolutionNodes(any(IPersist[].class), org.mockito.ArgumentMatchers.anyBoolean());
		}

		@Test
		@DisplayName("createForm without solutionName also reports a clash with a form in a module of the active solution")
		void duplicateInModuleWithoutSolutionName() throws Exception {
			Form existing = ownedBy(Form.class, "mod");
			doReturn(existing).when(fs).getForm("n");

			String result = serviceWith(model).createForm("n", null, 0, 0, null, null, null);

			assertEquals("Form 'n' already exists in solution 'mod'.", result);
			verify(activeSolution, never()).createNewForm(any(), any(), anyString(), any(), org.mockito.ArgumentMatchers.anyBoolean(), any());
		}

		@Test
		@DisplayName("createForm in an import hook reports a form of the hook's own solution (not in the flattened solution) as existing")
		void duplicateInImportHookOwnSolution() throws Exception {
			Form existing = ownedBy(Form.class, "hook");
			doReturn(existing).when(hookSolution).getForm("n");

			String result = serviceWith(model).createForm("n", null, 0, 0, null, null, null, "hook");

			assertEquals("Form 'n' already exists in solution 'hook'.", result);
			verify(hookSolution, never()).createNewForm(any(), any(), anyString(), any(), org.mockito.ArgumentMatchers.anyBoolean(), any());
		}

		// ---- applyEventsToForm ---------------------------------------------------

		private Form formWithNewMethod() throws Exception {
			Form form = mock(Form.class);
			doReturn(Collections.<ScriptMethod> emptyList().iterator()).when(form).getScriptMethods(false);
			ScriptMethod method = mock(ScriptMethod.class);
			doReturn(UUID.randomUUID()).when(method).getUUID();
			doReturn(method).when(form).createNewScriptMethod(any(), anyString());
			return form;
		}

		@Test
		@DisplayName("applyEventsToForm without solutionName saves a module form via the module project")
		void applyEventsSavesViaOwningModule() throws Exception {
			Form form = formWithNewMethod();
			doReturn(moduleSolution).when(form).getRootObject();
			doReturn(form).when(fs).getForm("mf");

			String result = serviceWith(model).applyEventsToForm("mf", Map.of("onShow", "doShow"));

			verify(form).setOnShowMethodID(anyString());
			verify(moduleProject).saveEditingSolutionNodes(any(IPersist[].class), eq(true));
			verify(activeProject, never()).saveEditingSolutionNodes(any(IPersist[].class), org.mockito.ArgumentMatchers.anyBoolean());
			assertEquals("Wired events: onShow -> doShow", result);
		}

		@Test
		@DisplayName("applyEventsToForm with solutionName=module saves via the module project")
		void applyEventsWithModuleTarget() throws Exception {
			Form form = formWithNewMethod();
			doReturn(form).when(moduleSolution).getForm("mf");

			serviceWith(model).applyEventsToForm("mf", Map.of("onShow", "doShow"), "mod");

			verify(moduleProject).saveEditingSolutionNodes(any(IPersist[].class), eq(true));
			verify(activeProject, never()).saveEditingSolutionNodes(any(IPersist[].class), org.mockito.ArgumentMatchers.anyBoolean());
		}

		@Test
		@DisplayName("applyEventsToForm with an import-hook target finds the form in the hook's own editing solution, not the flattened one")
		void applyEventsWithImportHookTarget() throws Exception {
			Form form = formWithNewMethod();
			doReturn(form).when(hookSolution).getForm("hf");
			// the hook is not part of the flattened solution
			doReturn(null).when(fs).getForm("hf");

			String result = serviceWith(model).applyEventsToForm("hf", Map.of("onShow", "doShow"), "hook");

			verify(form).setOnShowMethodID(anyString());
			verify(hookProject).saveEditingSolutionNodes(any(IPersist[].class), eq(true));
			verify(activeProject, never()).saveEditingSolutionNodes(any(IPersist[].class), org.mockito.ArgumentMatchers.anyBoolean());
			assertEquals("Wired events: onShow -> doShow", result);
		}

		@Test
		@DisplayName("applyEventsToForm with a target that lacks the form reports it as not found in that solution")
		void applyEventsFormNotInTarget() {
			RepositoryException ex = assertThrows(RepositoryException.class,
				() -> serviceWith(model).applyEventsToForm("missing", Map.of("onShow", "doShow"), "mod"));
			assertEquals("Form 'missing' not found in solution 'mod'", ex.getMessage());
		}
	}

	// A small assertion that the seam itself is in place (behaviour-preserving
	// contract: the default service exposes a protected getServoyModel()).
	@Test
	@DisplayName("the service exposes a getServoyModel() seam that subclasses can override")
	void seamIsOverridable() throws Exception {
		IDeveloperServoyModel model = mock(IDeveloperServoyModel.class);
		ServoyArtifactCreationService svc = serviceWith(model);
		Method m = ServoyArtifactCreationService.class.getDeclaredMethod("getServoyModel");
		m.setAccessible(true);
		assertSame(model, m.invoke(svc), "the override is used by the seam");
	}
}
