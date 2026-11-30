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

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.IToolBarManager;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.viewers.TableViewerColumn;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Table;
import org.eclipse.ui.part.ViewPart;

import com.servoy.eclipse.model.util.ServoyLog;
import com.servoy.eclipse.opencode.Activator;
import com.servoy.eclipse.ui.browser.BrowserFactory;
import com.servoy.eclipse.ui.browser.IBrowser;

/**
 * Dedicated Eclipse view for the Servoy AI skill-test baselines (SVY-21366).
 * <p>
 * The top table lists every baseline found under the baselines root
 * ({@code ~/.servoy/opencode/skilltests}) with its id, title, active flag, and
 * the status of the most recent run. The bottom panel shows the selected
 * baseline's last result in detail: status, attempts, and the tool-call diff.
 * </p>
 * <p>
 * The toolbar exposes three actions:
 * </p>
 * <ul>
 * <li><b>Import export…</b> — the blessed way a baseline enters the library:
 * pick an opencode {@code export.json} from disk, after which an AI
 * baseline-authoring agent analyzes the session and proposes the verification
 * checks (expected persists, acceptance criteria, and/or JSUnit) for the human
 * to review, edit and approve (via {@link ImportBaselineWizard} +
 * {@link BaselineLoader#importExport}).</li>
 * <li><b>Record baseline…</b> — <b>deprecated</b>. Recording a session is the
 * opencode view's responsibility (it owns the session); import the export it
 * produces instead. Kept only for backwards compatibility.</li>
 * <li><b>Run</b> — run all active baselines and populate the results.</li>
 * </ul>
 */
public class SkillTestView extends ViewPart {

	public static final String ID = "com.servoy.eclipse.opencode.skilltest.SkillTestView"; //$NON-NLS-1$

	private TableViewer viewer;
	private IBrowser detail;

	/** Last run result per baseline id, so selecting a row shows its detail. */
	private final Map<String, SkillTestResult> lastResults = new HashMap<>();

	/** Preference key of the configurable trend window (SVY-21661). */
	static final String PREF_TREND_RUNS = "skilltest.trendRuns"; //$NON-NLS-1$

	/** Local run history (SVY-21661), read on open and after each run. */
	private volatile List<RunHistory.Entry> history = List.of();

	/** Per-baseline trend over the last {@link #trendRuns} runs. */
	private volatile Map<String, RunHistory.Trend> trends = Map.of();

	/** The current trend window ("last N runs"). */
	private volatile int trendRuns = RunHistory.DEFAULT_TREND_RUNS;

	/** The "Trend" table column, whose header shows the window. */
	private TableViewerColumn trendColumn;

	/** The currently running test Job, or {@code null} when idle. Used by Stop. */
	private volatile Job runJob;

	private Action runAction;
	private Action stopAction;
	private Action editJsUnitAction;

	@Override
	public void createPartControl(Composite parent) {
		SashForm sash = new SashForm(parent, SWT.VERTICAL);
		sash.setLayout(new FillLayout());

		Composite tableHolder = new Composite(sash, SWT.NONE);
		tableHolder.setLayout(new FillLayout());
		viewer = new TableViewer(tableHolder, SWT.BORDER | SWT.FULL_SELECTION | SWT.SINGLE);
		Table table = viewer.getTable();
		table.setHeaderVisible(true);
		table.setLinesVisible(true);
		viewer.setContentProvider(ArrayContentProvider.getInstance());

		createColumn("Baseline", 360, e -> baselineLabel(e.baseline())); //$NON-NLS-1$
		createColumn("Active", 60, e -> e.baseline().active() ? "yes" : "no"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		createColumn("Attempts", 70, e -> Integer.toString(e.baseline().maxAttempts())); //$NON-NLS-1$
		createColumn("Last result", 120, e -> { //$NON-NLS-1$
			SkillTestResult r = lastResults.get(e.baseline().id());
			return r != null ? r.getStatus().toString() : "—"; //$NON-NLS-1$
		});
		trendRuns = loadTrendRunsPreference();
		trendColumn = createColumn(trendColumnTitle(), 150, e -> {
			RunHistory.Trend t = trends.get(e.baseline().id());
			return t != null ? t.label() : "\u2014"; //$NON-NLS-1$
		});
		installTwoLineTrendPainting(table);
		// Cost/efficiency columns (SVY-21660): the primary tool-call count and the
		// best-effort token figure ("unknown" when absent). No separate Kiro column
		// (decision 3) - the Kiro figure lives in the HTML detail + JUnit system-out.
		// A "\u26a0" marks an over-budget result (WARN-only; never a FAIL).
		createColumn("Tool calls", 90, e -> { //$NON-NLS-1$
			SkillTestResult r = lastResults.get(e.baseline().id());
			RunMetrics m = r != null ? r.getMetrics() : null;
			if (m == null) {
				return "unknown"; //$NON-NLS-1$
			}
			String warn = budgetWarning(e.baseline(), m);
			return Integer.toString(m.toolCalls()) + (warn != null ? " \u26a0" : ""); //$NON-NLS-1$ //$NON-NLS-2$
		});
		createColumn("Tokens", 160, e -> { //$NON-NLS-1$
			SkillTestResult r = lastResults.get(e.baseline().id());
			RunMetrics m = r != null ? r.getMetrics() : null;
			return m != null ? m.tokensLabel() : "unknown"; //$NON-NLS-1$
		});

		viewer.addSelectionChangedListener(event -> showDetail());
		// Double-click the Active cell (or a row) toggles the active flag.
		viewer.addDoubleClickListener(event -> toggleActive());

		Composite detailHolder = new Composite(sash, SWT.NONE);
		detailHolder.setLayout(new FillLayout());
		detail = BrowserFactory.createBrowser(detailHolder);
		detail.setText(SkillTestHtml.placeholder());

		sash.setWeights(new int[] { 60, 40 });

		createActions();
		createContextMenu();
		lastResults.putAll(SkillTestReporter.loadLastResults());
		reloadHistory();
		refresh();
	}

	/**
	 * Native table cells do not render line breaks, so the Trend column is
	 * owner-drawn: the "N% (p/r)" summary on the first line and the glyphs
	 * (a "-" for a run where the baseline was not run) on the second.
	 */
	private void installTwoLineTrendPainting(Table table) {
		table.addListener(SWT.MeasureItem, event -> {
			if (isTrendColumn(table, event.index)) {
				event.height = Math.max(event.height, 2 * event.gc.getFontMetrics().getHeight() + 2);
			}
		});
		table.addListener(SWT.EraseItem, event -> {
			if (isTrendColumn(table, event.index)) {
				event.detail &= ~SWT.FOREGROUND; // we draw the text ourselves
			}
		});
		table.addListener(SWT.PaintItem, event -> {
			if (!isTrendColumn(table, event.index)) {
				return;
			}
			String text = ((org.eclipse.swt.widgets.TableItem) event.item).getText(event.index);
			int lineHeight = event.gc.getFontMetrics().getHeight();
			int y = event.y + 1;
			for (String line : text.split("\n")) { //$NON-NLS-1$
				event.gc.drawString(line, event.x + 2, y, true);
				y += lineHeight;
			}
		});
	}

	private boolean isTrendColumn(Table table, int index) {
		return trendColumn != null && index >= 0 && index == table.indexOf(trendColumn.getColumn());
	}

	/** @return the Trend column header, e.g. {@code "Trend (last 10)"} */
	private String trendColumnTitle() {
		return "Trend (last " + trendRuns + ")"; //$NON-NLS-1$ //$NON-NLS-2$
	}

	/**
	 * Re-reads the local run history and recomputes the trends (SVY-21661). Never
	 * throws.
	 */
	private void reloadHistory() {
		try {
			history = RunHistory.read(SkillTestPaths.historyFile());
		} catch (RuntimeException e) {
			history = List.of();
			log("Could not read skill-test run history: " + e.getMessage()); //$NON-NLS-1$
		}
		recomputeTrends();
	}

	private void recomputeTrends() {
		try {
			trends = RunHistory.trends(history, trendRuns);
		} catch (RuntimeException e) {
			trends = Map.of();
		}
	}

	/**
	 * Reads the trend window preference. Overridable seam; a failure falls back to
	 * the default.
	 *
	 * @return the stored window, clamped to 1..1000
	 */
	protected int loadTrendRunsPreference() {
		try {
			org.eclipse.core.runtime.preferences.IEclipsePreferences node = org.eclipse.core.runtime.preferences.InstanceScope.INSTANCE
					.getNode(preferenceNodeName());
			return RunHistory.clampTrendRuns(node.getInt(PREF_TREND_RUNS, RunHistory.DEFAULT_TREND_RUNS));
		} catch (RuntimeException e) {
			log("Could not read the trend window preference: " + e.getMessage()); //$NON-NLS-1$
			return RunHistory.DEFAULT_TREND_RUNS;
		}
	}

	/**
	 * Stores the trend window preference and flushes it. Overridable seam; a
	 * failure is logged, never thrown.
	 *
	 * @param value the window (already validated)
	 */
	protected void storeTrendRunsPreference(int value) {
		try {
			org.eclipse.core.runtime.preferences.IEclipsePreferences node = org.eclipse.core.runtime.preferences.InstanceScope.INSTANCE
					.getNode(preferenceNodeName());
			node.putInt(PREF_TREND_RUNS, value);
			node.flush();
		} catch (org.osgi.service.prefs.BackingStoreException | RuntimeException e) {
			log("Could not store the trend window preference: " + e.getMessage()); //$NON-NLS-1$
		}
	}

	private static String preferenceNodeName() {
		org.osgi.framework.Bundle bundle = org.osgi.framework.FrameworkUtil.getBundle(SkillTestView.class);
		return bundle != null ? bundle.getSymbolicName() : "com.servoy.eclipse.opencode.skilltest"; //$NON-NLS-1$
	}

	/** Opens the "Trend window (last N runs)" dialog and applies the new value. */
	private void configureTrendWindow() {
		org.eclipse.jface.dialogs.InputDialog dialog = new org.eclipse.jface.dialogs.InputDialog(getSite().getShell(),
				"Trend window", //$NON-NLS-1$
				"Number of most recent runs the trend covers (" + RunHistory.MIN_TREND_RUNS + ".." //$NON-NLS-1$ //$NON-NLS-2$
						+ RunHistory.MAX_TREND_RUNS + "):", //$NON-NLS-1$
				Integer.toString(trendRuns),
				newText -> RunHistory.parseTrendRuns(newText) != null ? null
						: "Enter a whole number between " + RunHistory.MIN_TREND_RUNS + " and " //$NON-NLS-1$ //$NON-NLS-2$
								+ RunHistory.MAX_TREND_RUNS + "."); //$NON-NLS-1$
		if (dialog.open() != Window.OK) {
			return;
		}
		Integer value = RunHistory.parseTrendRuns(dialog.getValue());
		if (value == null) {
			return;
		}
		trendRuns = value.intValue();
		storeTrendRunsPreference(trendRuns);
		recomputeTrends();
		if (trendColumn != null && !trendColumn.getColumn().isDisposed()) {
			trendColumn.getColumn().setText(trendColumnTitle());
		}
		viewer.refresh();
		showDetail();
	}

	/**
	 * The label shown in the single "Baseline" column: the human title when the
	 * baseline has one, otherwise its id. Avoids showing both id and title.
	 */
	private static String baselineLabel(Baseline baseline) {
		String title = baseline.title();
		return title != null && !title.isBlank() ? title : baseline.id();
	}

	/**
	 * Evaluates a baseline's optional soft budget against a run's metrics
	 * (SVY-21660), returning a WARN-only message when over budget, or {@code null}
	 * when within budget / no budget / no metrics. Never affects PASS/FAIL.
	 */
	private static String budgetWarning(Baseline baseline, RunMetrics metrics) {
		if (baseline == null || !baseline.hasBudget() || metrics == null) {
			return null;
		}
		return BudgetEvaluator.evaluateAll(baseline.budgets(), metrics).orElse(null);
	}

	private TableViewerColumn createColumn(String title, int width,
			java.util.function.Function<BaselineLoader.Entry, String> value) {
		TableViewerColumn col = new TableViewerColumn(viewer, SWT.NONE);
		col.getColumn().setText(title);
		col.getColumn().setWidth(width);
		col.setLabelProvider(new ColumnLabelProvider() {
			@Override
			public String getText(Object element) {
				return value.apply((BaselineLoader.Entry) element);
			}

			@Override
			public org.eclipse.swt.graphics.Color getForeground(Object element) {
				// Gray out deactivated baselines so it is obvious at a glance which
				// are excluded from "Run all active".
				if (element instanceof BaselineLoader.Entry entry && !entry.baseline().active()) {
					return Display.getDefault().getSystemColor(SWT.COLOR_GRAY);
				}
				return null;
			}
		});
		return col;
	}

	private void createActions() {
		IToolBarManager tb = getViewSite().getActionBars().getToolBarManager();

		Action importAction = new Action("Add session export…") { //$NON-NLS-1$
			@Override
			public void run() {
				importExport();
			}
		};
		importAction.setToolTipText("Add an opencode session export.json from disk as a new baseline"); //$NON-NLS-1$
		importAction.setImageDescriptor(imageDescriptor("icons/skilltest_import.png")); //$NON-NLS-1$

		runAction = new Action("Run") { //$NON-NLS-1$
			@Override
			public void run() {
				runActive();
			}
		};
		runAction.setToolTipText("Run all active baselines"); //$NON-NLS-1$
		runAction.setImageDescriptor(imageDescriptor("icons/skilltest_run.png")); //$NON-NLS-1$

		stopAction = new Action("Stop") { //$NON-NLS-1$
			@Override
			public void run() {
				stopRun();
			}
		};
		stopAction.setToolTipText("Stop the running skill tests"); //$NON-NLS-1$
		stopAction.setImageDescriptor(org.eclipse.ui.PlatformUI.getWorkbench().getSharedImages()
				.getImageDescriptor(org.eclipse.ui.ISharedImages.IMG_ELCL_STOP));
		stopAction.setDisabledImageDescriptor(org.eclipse.ui.PlatformUI.getWorkbench().getSharedImages()
				.getImageDescriptor(org.eclipse.ui.ISharedImages.IMG_ELCL_STOP_DISABLED));
		stopAction.setEnabled(false);

		Action deleteAction = new Action("Delete baseline…") { //$NON-NLS-1$
			@Override
			public void run() {
				deleteBaseline();
			}
		};
		deleteAction.setToolTipText("Delete the selected baseline (removes its folder from disk)"); //$NON-NLS-1$
		org.eclipse.jface.resource.ImageDescriptor deleteIcon = imageDescriptor("icons/skilltest_delete.png"); //$NON-NLS-1$
		if (deleteIcon == null) {
			// Fall back to the shared platform "delete" icon so the toolbar button is
			// always visible even without a bundled skilltest_delete.png.
			deleteIcon = org.eclipse.ui.PlatformUI.getWorkbench().getSharedImages()
					.getImageDescriptor(org.eclipse.ui.ISharedImages.IMG_TOOL_DELETE);
		}
		deleteAction.setImageDescriptor(deleteIcon);

		Action editExpectedAction = new Action("Edit expected outcomes…") { //$NON-NLS-1$
			@Override
			public void run() {
				editExpectedOutcomes();
			}
		};
		editExpectedAction.setToolTipText("Edit the expected Servoy persist outcomes for the selected baseline"); //$NON-NLS-1$
		editExpectedAction.setImageDescriptor(org.eclipse.ui.PlatformUI.getWorkbench().getSharedImages()
				.getImageDescriptor(org.eclipse.ui.ISharedImages.IMG_OBJ_ELEMENT));

		editJsUnitAction = new Action("Edit JSUnit verification…") { //$NON-NLS-1$
			@Override
			public void run() {
				editJsUnitVerify();
			}
		};
		editJsUnitAction.setToolTipText("Edit the JSUnit tests run after the skill run for the selected baseline"); //$NON-NLS-1$
		editJsUnitAction.setImageDescriptor(org.eclipse.ui.PlatformUI.getWorkbench().getSharedImages()
				.getImageDescriptor(org.eclipse.ui.ISharedImages.IMG_OBJ_FILE));

		Action refreshAction = new Action("Refresh") { //$NON-NLS-1$
			@Override
			public void run() {
				refresh();
			}
		};
		refreshAction.setToolTipText("Reload baselines from disk"); //$NON-NLS-1$
		refreshAction.setImageDescriptor(imageDescriptor("icons/skilltest_refresh.png")); //$NON-NLS-1$

		tb.add(importAction);
		tb.add(runAction);
		tb.add(stopAction);
		tb.add(editExpectedAction);
		tb.add(editJsUnitAction);
		tb.add(deleteAction);
		tb.add(refreshAction);

		Action trendWindowAction = new Action("Trend window (last N runs)...") { //$NON-NLS-1$
			@Override
			public void run() {
				configureTrendWindow();
			}
		};
		trendWindowAction.setToolTipText("Set how many of the most recent runs the Trend column and history cover"); //$NON-NLS-1$
		getViewSite().getActionBars().getMenuManager().add(trendWindowAction);
	}

	/**
	 * Builds an {@link org.eclipse.jface.resource.ImageDescriptor} for a
	 * bundle-relative icon path, or {@code null} if the entry cannot be resolved.
	 * Eclipse automatically resolves the {@code @2x} variant for HiDPI displays.
	 *
	 * @param bundlePath the icon path relative to the bundle root (e.g.
	 *                   {@code "icons/skilltest_run.png"})
	 * @return the image descriptor, or {@code null}
	 */
	private static org.eclipse.jface.resource.ImageDescriptor imageDescriptor(String bundlePath) {
		// Resolve icons from THIS (skilltest) bundle - not from the imported opencode
		// Activator's bundle, which has no icons/skilltest_*.png (that was the cause of
		// the text-only Import/Run toolbar buttons).
		org.osgi.framework.Bundle bundle = org.osgi.framework.FrameworkUtil.getBundle(SkillTestView.class);
		if (bundle == null) {
			return null;
		}
		// FileLocator.find resolves the entry (and its @2x sibling) to a loadable URL.
		java.net.URL entry = org.eclipse.core.runtime.FileLocator.find(bundle,
				new org.eclipse.core.runtime.Path(bundlePath), null);
		if (entry == null) {
			entry = bundle.getEntry(bundlePath);
		}
		return entry != null ? org.eclipse.jface.resource.ImageDescriptor.createFromURL(entry) : null;
	}

	private void refresh() {
		List<BaselineLoader.Entry> entries = BaselineLoader.loadAllEntries(resolveBaselinesRoot());
		viewer.setInput(entries);
		showDetail();
	}

	private void showDetail() {
		if (detail == null || detail.isDisposed()) {
			return;
		}
		BaselineLoader.Entry entry = selectedEntry();
		if (entry == null) {
			detail.setText(SkillTestHtml.placeholder());
			return;
		}
		String id = entry.baseline().id();
		SkillTestResult r = lastResults.get(id);
		String historyHtml = RunHistory.historyHtml(history, id, trendRuns);
		if (r == null) {
			detail.setText(SkillTestHtml.withExtraSection(SkillTestHtml.notRun(id), historyHtml));
			return;
		}
		detail.setText(SkillTestHtml.withExtraSection(
				SkillTestHtml.render(r, budgetWarning(entry.baseline(), r.getMetrics())), historyHtml));
	}

	private BaselineLoader.Entry selectedEntry() {
		IStructuredSelection sel = viewer.getStructuredSelection();
		Object first = sel.getFirstElement();
		return first instanceof BaselineLoader.Entry entry ? entry : null;
	}

	// --- actions ---

	private void importExport() {
		openImportWizard(new ImportBaselineWizard(resolveBaselinesRoot()));
	}

	/**
	 * Opens the import wizard. On Finish, logs + refreshes. When the user chose
	 * "Run in background" on the analyze step, the dialog closed early: re-run the
	 * analysis off-screen on a background Job and reopen the wizard - primed with
	 * the result - when it finishes (SVY-21366).
	 */
	private void openImportWizard(ImportBaselineWizard wizard) {
		org.eclipse.jface.wizard.WizardDialog dialog = new org.eclipse.jface.wizard.WizardDialog(getSite().getShell(),
				wizard);
		// A primed reopen (after a background analysis) already has its result, so
		// jump straight to the analyze/review page instead of the details page.
		if (wizard.isPrimed()) {
			dialog.create();
			dialog.showPage(wizard.getAnalyzePage());
		}
		int code = dialog.open();
		if (wizard.isBackgrounded()) {
			runImportAnalysisInBackground(wizard);
			return;
		}
		if (code != Window.OK) {
			return;
		}
		File created = wizard.getCreatedFolder();
		log("Imported baseline '" + wizard.getBaselineId() + "'" //$NON-NLS-1$ //$NON-NLS-2$
				+ (created != null ? " to " + created : "")); //$NON-NLS-1$ //$NON-NLS-2$
		refresh();
	}

	/**
	 * Re-runs the authoring agent + persist loosener off-screen (the "Run in
	 * background" handoff) and, when it completes on the UI thread, reopens a fresh
	 * import wizard primed with the inputs + the computed plan so the user can
	 * finish the import (SVY-21366).
	 */
	private void runImportAnalysisInBackground(ImportBaselineWizard prior) {
		final File baselinesRoot = resolveBaselinesRoot();
		final File exportFile = prior.getExportFile();
		final String id = prior.getBaselineId();
		final String title = prior.getBaselineTitle();
		final File mockup = prior.getMockupFile();
		final Baseline.Source.Type sourceType = prior.getSourceType();
		final String solution = prior.getSolution();
		final String location = prior.getLocation();
		final String ref = prior.getRef();
		final int maxAttempts = prior.getMaxAttempts();
		log("Analyzing '" + id + "' in the background; the import reopens when it is ready\u2026"); //$NON-NLS-1$ //$NON-NLS-2$
		com.servoy.eclipse.opencode.skilltest.outcome.AiExpectationGeneration.chooseAndPlan(null, exportFile, mockup,
				this::log, plan -> {
					ImportBaselineWizard reopened = new ImportBaselineWizard(baselinesRoot);
					reopened.prime(exportFile, id, title, mockup, sourceType, solution, location, ref, maxAttempts,
							plan);
					openImportWizard(reopened);
				});
	}

	private void runActive() {
		final File baselinesRoot = resolveBaselinesRoot();
		startRun("Servoy AI skill tests", () -> { //$NON-NLS-1$
			List<Baseline> baselines = BaselineLoader.loadActive(baselinesRoot);
			if (baselines.isEmpty()) {
				log("No active skill-test baselines found under " + baselinesRoot); //$NON-NLS-1$
			}
			return baselines;
		});
	}

	/**
	 * Runs only the baseline selected in the table, regardless of its
	 * {@code active} flag (so a deactivated baseline can still be run on demand).
	 */
	private void runSelected() {
		BaselineLoader.Entry entry = selectedEntry();
		if (entry == null) {
			MessageDialog.openInformation(getSite().getShell(), "Run selected", //$NON-NLS-1$
					"Select a baseline in the table first."); //$NON-NLS-1$
			return;
		}
		final Baseline baseline = entry.baseline();
		startRun("Servoy AI skill test: " + baseline.id(), () -> List.of(baseline)); //$NON-NLS-1$
	}

	/**
	 * Shared run driver: guards on server-readiness and a run already in progress,
	 * then runs the baselines supplied by {@code baselineSupplier} on a background
	 * Job, records results, persists a report, and refreshes the view. The supplier
	 * is evaluated on the Job thread.
	 *
	 * @param jobLabel         the Job label shown in the progress view
	 * @param baselineSupplier supplies the baselines to run (evaluated off the UI
	 *                         thread)
	 */
	private void startRun(String jobLabel, java.util.function.Supplier<List<Baseline>> baselineSupplier) {
		Activator activator = Activator.getInstance();
		if (activator == null || !activator.isServerReady()) {
			MessageDialog.openInformation(getSite().getShell(), "Servoy AI", //$NON-NLS-1$
					"Servoy AI server not ready - cannot run skill tests yet."); //$NON-NLS-1$
			return;
		}
		if (runJob != null) {
			log("A skill-test run is already in progress."); //$NON-NLS-1$
			return;
		}
		Job job = new Job(jobLabel) {
			@Override
			protected IStatus run(IProgressMonitor monitor) {
				SkillTestRunner runner = new SkillTestRunner(SkillTestView.this::log);
				List<Baseline> baselines = baselineSupplier.get();
				if (baselines == null || baselines.isEmpty()) {
					return Status.OK_STATUS;
				}
				// Per-baseline setup (clean the solution project + materialize the
				// declared precondition.source: empty/git/folder), then replay. Without
				// this the view run replays against whatever the previous run left in the
				// workspace, so the agent sees the artifacts already present and does
				// nothing ("no tool calls"). The headless CI runner does the same.
				int webPort = resolveWebServerPort();
				com.servoy.eclipse.opencode.skilltest.headless.SolutionSetup setup = //
						new com.servoy.eclipse.opencode.skilltest.headless.SolutionSetup(SkillTestView.this::log,
								webPort > 0
										? new com.servoy.eclipse.opencode.skilltest.headless.McpToolClient(webPort,
												SkillTestView.this::log)
										: null);
				List<SkillTestResult> results = new java.util.ArrayList<>();
				for (Baseline baseline : baselines) {
					if (monitor.isCanceled()) {
						break;
					}
					try {
						setup.prepare(baseline, monitor::isCanceled);
						results.add(runner.runBaseline(baseline, monitor::isCanceled));
					} catch (Exception setupEx) {
						// Log the FULL stack trace (not just getMessage) so the real failing
						// frame is visible - a bare message like "Cannot invoke
						// Boolean.booleanValue()" is useless without the frame that threw it.
						ServoyLog.logError("[skilltest] " + baseline.id() + " setup failed", setupEx); //$NON-NLS-1$ //$NON-NLS-2$
						StringBuilder trace = new StringBuilder(
								"[skilltest] " + baseline.id() + " setup failed: " + setupEx); //$NON-NLS-1$ //$NON-NLS-2$
						for (StackTraceElement f : setupEx.getStackTrace()) {
							trace.append("\n    at ").append(f); //$NON-NLS-1$
						}
						Throwable cause = setupEx.getCause();
						while (cause != null) {
							trace.append("\n  Caused by: ").append(cause); //$NON-NLS-1$
							for (StackTraceElement f : cause.getStackTrace()) {
								trace.append("\n    at ").append(f); //$NON-NLS-1$
							}
							cause = cause.getCause();
						}
						log(trace.toString());
						results.add(SkillTestResult.error(baseline.id(), 0, "setup failed: " + setupEx.getMessage())); //$NON-NLS-1$
					}
				}
				for (SkillTestResult r : results) {
					lastResults.put(r.getBaselineId(), r);
				}
				String report = runner.formatResults(results);
				log(report);
				try {
					File reportFile = SkillTestReporter.writeRun(results, report);
					log("Wrote skill-test report: " + reportFile); //$NON-NLS-1$
				} catch (IOException e) {
					log("Could not persist skill-test results: " + e.getMessage()); //$NON-NLS-1$
				}
				// Run history (SVY-21661): outside the writeRun try/catch so a report
				// failure never skips it; append never throws.
				Map<String, String> models = new HashMap<>();
				for (Baseline b : baselines) {
					try {
						String model = SkillTestRunner.resolveModel(b);
						if (model != null) {
							models.put(b.id(), model);
						}
					} catch (RuntimeException e) {
						// unknown model -> field omitted
					}
				}
				RunHistory.append(SkillTestPaths.historyFile(), results, RunHistory.RunIdentity.ide(), models::get,
						SkillTestView.this::log);
				reloadHistory();
				// Coverage report (SVY-21711) - informational, best-effort, written next to
				// last-results.json/run-<timestamp>.md under reportsRoot(). emitCoverage never
				// throws, so it can never affect the run outcome.
				com.servoy.eclipse.opencode.skilltest.coverage.CoverageReportHtml.emitCoverage(results, null,
						SkillTestPaths.reportsRoot().toPath(), SkillTestView.this::log);
				long passed = results.stream().filter(SkillTestResult::isPass).count();
				log("Servoy AI skill tests: " + passed + "/" + results.size() //$NON-NLS-1$ //$NON-NLS-2$
						+ (monitor.isCanceled() ? " passed (run stopped)." : " passed.")); //$NON-NLS-1$ //$NON-NLS-2$
				asyncRefresh();
				return monitor.isCanceled() ? Status.CANCEL_STATUS : Status.OK_STATUS;
			}
		};
		job.setUser(true);
		job.addJobChangeListener(new org.eclipse.core.runtime.jobs.JobChangeAdapter() {
			@Override
			public void done(org.eclipse.core.runtime.jobs.IJobChangeEvent event) {
				runJob = null;
				updateRunStopEnablement();
			}
		});
		runJob = job;
		updateRunStopEnablement();
		job.schedule();
	}

	/**
	 * Resolves the embedded Servoy web-server port (used by the
	 * {@code empty}-source MCP {@code createSolution} call), or -1 when the app
	 * server is not up.
	 */
	private static int resolveWebServerPort() {
		try {
			com.servoy.j2db.server.shared.IApplicationServerSingleton as = //
					com.servoy.j2db.server.shared.ApplicationServerRegistry.get();
			return as != null ? as.getWebServerPort() : -1;
		} catch (RuntimeException | LinkageError ex) {
			return -1;
		}
	}

	/**
	 * Requests cancellation of the in-progress run. The runner checks the Job's
	 * monitor between attempts and on every status poll, and aborts the in-flight
	 * opencode session, so Stop takes effect within one poll interval.
	 */
	private void stopRun() {
		Job job = runJob;
		if (job != null) {
			log("Stopping skill-test run…"); //$NON-NLS-1$
			job.cancel();
		}
	}

	/**
	 * Enables Run when idle and Stop when a run is in progress, on the UI thread.
	 */
	private void updateRunStopEnablement() {
		Display display = Display.getDefault();
		if (display == null || display.isDisposed()) {
			return;
		}
		display.asyncExec(() -> {
			boolean running = runJob != null;
			if (runAction != null) {
				runAction.setEnabled(!running);
			}
			if (stopAction != null) {
				stopAction.setEnabled(running);
			}
		});
	}

	/**
	 * Adds a right-click context menu to the baselines table with a Delete entry
	 * (enabled only when a row is selected), so a baseline can be removed without
	 * relying on the toolbar button.
	 */
	private void createContextMenu() {
		org.eclipse.jface.action.MenuManager menuManager = new org.eclipse.jface.action.MenuManager();
		menuManager.setRemoveAllWhenShown(true);
		menuManager.addMenuListener(manager -> {
			BaselineLoader.Entry entry = selectedEntry();

			Action runOne = new Action("Run") { //$NON-NLS-1$
				@Override
				public void run() {
					runSelected();
				}
			};
			runOne.setEnabled(entry != null && runJob == null);
			manager.add(runOne);

			boolean isActive = entry != null && entry.baseline().active();
			Action toggle = new Action(isActive ? "Deactivate" : "Activate") { //$NON-NLS-1$ //$NON-NLS-2$
				@Override
				public void run() {
					toggleActive();
				}
			};
			toggle.setEnabled(entry != null);
			manager.add(toggle);

			Action setAttempts = new Action("Set max attempts…") { //$NON-NLS-1$
				@Override
				public void run() {
					editMaxAttempts();
				}
			};
			setAttempts.setEnabled(entry != null);
			manager.add(setAttempts);

			Action editSource = new Action("Edit test solution source…") { //$NON-NLS-1$
				@Override
				public void run() {
					editPrecondition();
				}
			};
			editSource.setEnabled(entry != null);
			manager.add(editSource);

			manager.add(new org.eclipse.jface.action.Separator());

			Action editOutcomes = new Action("Edit expected outcomes…") { //$NON-NLS-1$
				@Override
				public void run() {
					editExpectedOutcomes();
				}
			};
			editOutcomes.setEnabled(entry != null);
			manager.add(editOutcomes);

			Action editJsUnit = new Action("Edit JSUnit verification…") { //$NON-NLS-1$
				@Override
				public void run() {
					editJsUnitVerify();
				}
			};
			editJsUnit.setEnabled(entry != null);
			manager.add(editJsUnit);

			Action editAcceptance = new Action("Edit acceptance criteria…") { //$NON-NLS-1$
				@Override
				public void run() {
					editAcceptanceCriteria();
				}
			};
			editAcceptance.setEnabled(entry != null);
			manager.add(editAcceptance);

			Action editBudget = new Action("Edit budget…") { //$NON-NLS-1$
				@Override
				public void run() {
					editBudget();
				}
			};
			editBudget.setEnabled(entry != null);
			manager.add(editBudget);

			manager.add(new org.eclipse.jface.action.Separator());

			Action delete = new Action("Delete baseline…") { //$NON-NLS-1$
				@Override
				public void run() {
					deleteBaseline();
				}
			};
			delete.setEnabled(entry != null);
			delete.setImageDescriptor(org.eclipse.ui.PlatformUI.getWorkbench().getSharedImages()
					.getImageDescriptor(org.eclipse.ui.ISharedImages.IMG_TOOL_DELETE));
			manager.add(delete);
		});
		org.eclipse.swt.widgets.Menu menu = menuManager.createContextMenu(viewer.getControl());
		viewer.getControl().setMenu(menu);
	}

	/**
	 * Opens the persist-assertion editor (Option C) on the selected baseline's
	 * expected outcomes and, on OK, writes them back into its {@code baseline.json}
	 * {@code expect} block.
	 */
	private void editExpectedOutcomes() {
		BaselineLoader.Entry entry = selectedEntry();
		if (entry == null) {
			MessageDialog.openInformation(getSite().getShell(), "Edit expected outcomes", //$NON-NLS-1$
					"Select a baseline in the table first."); //$NON-NLS-1$
			return;
		}
		PersistAssertionEditorDialog editor = new PersistAssertionEditorDialog(getSite().getShell(),
				"Expected outcomes for '" + entry.baseline().id() + "'", entry.baseline().expected()); //$NON-NLS-1$ //$NON-NLS-2$
		if (editor.open() != Window.OK) {
			return;
		}
		try {
			BaselineLoader.writeExpected(entry.folder(), editor.getAssertions());
			log("Updated expected outcomes for baseline '" + entry.baseline().id() + "'"); //$NON-NLS-1$ //$NON-NLS-2$
			refresh();
		} catch (IOException e) {
			MessageDialog.openError(getSite().getShell(), "Edit failed", e.getMessage()); //$NON-NLS-1$
			log("Edit expected outcomes failed: " + e.getMessage()); //$NON-NLS-1$
		}
	}

	/**
	 * Opens the JSUnit verification editor for the selected baseline and, on OK,
	 * writes the {@code verify.jsunit} sidecar block + the injected test script (or
	 * removes the block when disabled).
	 */
	private void editJsUnitVerify() {
		BaselineLoader.Entry entry = selectedEntry();
		if (entry == null) {
			MessageDialog.openInformation(getSite().getShell(), "Edit JSUnit verification", //$NON-NLS-1$
					"Select a baseline in the table first."); //$NON-NLS-1$
			return;
		}
		Baseline.JsUnitVerify current = entry.baseline().jsUnitVerify();
		String currentScript = BaselineLoader.readVerifyScript(entry.folder(), current);
		String currentScriptName = current != null && !current.scripts().isEmpty()
				? JsUnitVerifier.toSolutionRelativePath(current.scripts().get(0))
				: null;
		java.io.File solutionSourceFolder = com.servoy.eclipse.opencode.skilltest.headless.SolutionSetup
				.resolveSolutionSourceFolder(entry.baseline().source(), entry.baseline().solution());
		JsUnitVerifyEditorDialog dialog = new JsUnitVerifyEditorDialog(getSite().getShell(), entry.baseline().id(),
				current, currentScript, currentScriptName, solutionSourceFolder);
		if (dialog.open() != Window.OK) {
			return;
		}
		try {
			BaselineLoader.writeJsUnitVerify(entry.folder(), dialog.getVerify(), dialog.getScriptName(),
					dialog.getScriptSource());
			log((dialog.isEnabled() ? "Updated" : "Removed") + " JSUnit verification for baseline '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
					+ entry.baseline().id() + "'"); //$NON-NLS-1$
			refresh();
		} catch (IOException e) {
			MessageDialog.openError(getSite().getShell(), "Edit failed", e.getMessage()); //$NON-NLS-1$
			log("Edit JSUnit verification failed: " + e.getMessage()); //$NON-NLS-1$
		}
	}

	/**
	 * Opens the acceptance-criteria editor for the selected baseline and, on OK,
	 * writes the {@code verify.acceptanceCriteria} block (or removes it when disabled).
	 */
	private void editAcceptanceCriteria() {
		BaselineLoader.Entry entry = selectedEntry();
		if (entry == null) {
			MessageDialog.openInformation(getSite().getShell(), "Edit acceptance criteria", //$NON-NLS-1$
					"Select a baseline in the table first."); //$NON-NLS-1$
			return;
		}
		AcceptanceCriteriaEditorDialog dialog = new AcceptanceCriteriaEditorDialog(getSite().getShell(),
				entry.baseline().id(), entry.baseline().acceptanceVerify());
		if (dialog.open() != Window.OK) {
			return;
		}
		try {
			BaselineLoader.writeAcceptanceVerify(entry.folder(), dialog.getAcceptance());
			log((dialog.isEnabled() ? "Updated" : "Removed") + " acceptance criteria for baseline '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
					+ entry.baseline().id() + "'"); //$NON-NLS-1$
			refresh();
		} catch (IOException e) {
			MessageDialog.openError(getSite().getShell(), "Edit failed", e.getMessage()); //$NON-NLS-1$
			log("Edit acceptance criteria failed: " + e.getMessage()); //$NON-NLS-1$
		}
	}

	private void editBudget() {
		BaselineLoader.Entry entry = selectedEntry();
		if (entry == null) {
			MessageDialog.openInformation(getSite().getShell(), "Edit budget", //$NON-NLS-1$
					"Select a baseline in the table first."); //$NON-NLS-1$
			return;
		}
		SkillTestResult lastResult = lastResults.get(entry.baseline().id());
		RunMetrics lastMetrics = lastResult != null ? lastResult.getMetrics() : null;
		BudgetEditorDialog dialog = new BudgetEditorDialog(getSite().getShell(), entry.baseline().id(),
				entry.baseline().budgets(), lastMetrics);
		if (dialog.open() != Window.OK) {
			return;
		}
		try {
			BaselineLoader.writeBudgets(entry.folder(), dialog.getBudgets());
			log("Updated budget for baseline '" + entry.baseline().id() + "' (" //$NON-NLS-1$ //$NON-NLS-2$
					+ dialog.getBudgets().size() + " metric(s))"); //$NON-NLS-1$
			refresh();
		} catch (IOException e) {
			MessageDialog.openError(getSite().getShell(), "Edit budget failed", e.getMessage()); //$NON-NLS-1$
			log("Edit budget failed: " + e.getMessage()); //$NON-NLS-1$
		}
	}

	/**
	 * Flips the selected baseline's {@code active} flag in its
	 * {@code baseline.json} and refreshes the table. A deactivated baseline is
	 * skipped by "Run all active" but can still be run via "Run selected".
	 */
	private void toggleActive() {
		BaselineLoader.Entry entry = selectedEntry();
		if (entry == null) {
			MessageDialog.openInformation(getSite().getShell(), "Activate / deactivate", //$NON-NLS-1$
					"Select a baseline in the table first."); //$NON-NLS-1$
			return;
		}
		boolean newActive = !entry.baseline().active();
		try {
			BaselineLoader.setActive(entry.folder(), newActive);
			log((newActive ? "Activated" : "Deactivated") + " baseline '" + entry.baseline().id() + "'"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
			refresh();
		} catch (IOException e) {
			MessageDialog.openError(getSite().getShell(), "Toggle failed", e.getMessage()); //$NON-NLS-1$
			log("Toggle active failed: " + e.getMessage()); //$NON-NLS-1$
		}
	}

	/**
	 * Prompts for the selected baseline's max replay attempts and persists it to
	 * the sidecar ({@code maxAttempts}). The runner replays up to this many times,
	 * passing as soon as one attempt matches.
	 */
	private void editMaxAttempts() {
		BaselineLoader.Entry entry = selectedEntry();
		if (entry == null) {
			MessageDialog.openInformation(getSite().getShell(), "Set max attempts", //$NON-NLS-1$
					"Select a baseline in the table first."); //$NON-NLS-1$
			return;
		}
		int current = entry.baseline().maxAttempts();
		org.eclipse.jface.dialogs.InputDialog dialog = new org.eclipse.jface.dialogs.InputDialog(getSite().getShell(),
				"Set max attempts", //$NON-NLS-1$
				"Number of times to replay '" + entry.baseline().id() + "' before failing\n" //$NON-NLS-1$ //$NON-NLS-2$
						+ "(it passes as soon as one attempt matches):", //$NON-NLS-1$
				Integer.toString(current), input -> {
					try {
						int v = Integer.parseInt(input.trim());
						return v >= 1 ? null : "Must be at least 1."; //$NON-NLS-1$
					} catch (NumberFormatException nfe) {
						return "Enter a whole number."; //$NON-NLS-1$
					}
				});
		if (dialog.open() != Window.OK) {
			return;
		}
		int newValue = Integer.parseInt(dialog.getValue().trim());
		try {
			BaselineLoader.setMaxAttempts(entry.folder(), newValue);
			log("Set max attempts for baseline '" + entry.baseline().id() + "' to " + newValue); //$NON-NLS-1$ //$NON-NLS-2$
			refresh();
		} catch (IOException e) {
			MessageDialog.openError(getSite().getShell(), "Set max attempts failed", e.getMessage()); //$NON-NLS-1$
			log("Set max attempts failed: " + e.getMessage()); //$NON-NLS-1$
		}
	}

	/**
	 * Opens the precondition editor for the selected baseline (solution name +
	 * source: empty/folder/git) and persists it to the sidecar on OK.
	 */
	private void editPrecondition() {
		BaselineLoader.Entry entry = selectedEntry();
		if (entry == null) {
			MessageDialog.openInformation(getSite().getShell(), "Edit test solution source", //$NON-NLS-1$
					"Select a baseline in the table first."); //$NON-NLS-1$
			return;
		}
		PreconditionEditorDialog dialog = new PreconditionEditorDialog(getSite().getShell(), entry.baseline().id(),
				entry.baseline().solution(), entry.baseline().source());
		if (dialog.open() != Window.OK) {
			return;
		}
		try {
			BaselineLoader.writePrecondition(entry.folder(), dialog.getSolution(), dialog.getSource());
			log("Updated test solution source for baseline '" + entry.baseline().id() + "' to " //$NON-NLS-1$ //$NON-NLS-2$
					+ dialog.getSource().type().name().toLowerCase()); // $NON-NLS-1$
			refresh();
		} catch (IOException e) {
			MessageDialog.openError(getSite().getShell(), "Edit failed", e.getMessage()); //$NON-NLS-1$
			log("Edit test solution source failed: " + e.getMessage()); //$NON-NLS-1$
		}
	}

	private void deleteBaseline() {
		BaselineLoader.Entry entry = selectedEntry();
		if (entry == null) {
			MessageDialog.openInformation(getSite().getShell(), "Delete baseline", //$NON-NLS-1$
					"Select a baseline in the table first."); //$NON-NLS-1$
			return;
		}
		String id = entry.baseline().id();
		File folder = entry.folder();
		boolean confirmed = MessageDialog.openConfirm(getSite().getShell(), "Delete baseline", //$NON-NLS-1$
				"Delete baseline '" + id + "'?\n\nThis permanently removes:\n" + folder //$NON-NLS-1$ //$NON-NLS-2$
						+ "\n\n(the baseline.json + export.json). This cannot be undone."); //$NON-NLS-1$
		if (!confirmed) {
			return;
		}
		try {
			BaselineLoader.deleteBaseline(folder);
			lastResults.remove(id);
			log("Deleted baseline '" + id + "' (" + folder + ")"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			refresh();
		} catch (IOException e) {
			MessageDialog.openError(getSite().getShell(), "Delete failed", e.getMessage()); //$NON-NLS-1$
			log("Delete baseline failed: " + e.getMessage()); //$NON-NLS-1$
		}
	}

	private void asyncRefresh() {
		Display display = Display.getDefault();
		if (display != null && !display.isDisposed()) {
			display.asyncExec(() -> {
				if (!viewer.getControl().isDisposed()) {
					refresh();
				}
			});
		}
	}

	private void log(String message) {
		Activator activator = Activator.getInstance();
		if (activator != null) {
			activator.logToConsole(message);
		}
	}

	private static String nullToEmpty(String s) {
		return s == null ? "" : s; //$NON-NLS-1$
	}

	/**
	 * Resolves the baselines root under the workspace
	 * ({@code <workspace>/servoy_ai_skilltests/baselines}).
	 *
	 * @return the baselines root directory
	 */
	private static File resolveBaselinesRoot() {
		return SkillTestPaths.baselinesRoot();
	}

	@Override
	public void setFocus() {
		viewer.getControl().setFocus();
	}
}
