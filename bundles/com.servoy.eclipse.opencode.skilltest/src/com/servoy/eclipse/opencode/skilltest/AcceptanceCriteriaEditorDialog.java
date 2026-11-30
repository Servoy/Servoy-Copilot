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

import java.util.ArrayList;
import java.util.List;

import org.eclipse.jface.dialogs.IMessageProvider;
import org.eclipse.jface.dialogs.TitleAreaDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

/**
 * Edits a baseline's acceptance criteria (the LLM judge): one criterion per
 * line, whether a judge FAIL fails the baseline, and an optional judge model.
 * Unchecking "Include" removes the judge from the baseline. The caller persists
 * the result via {@link BaselineLoader#writeAcceptanceVerify(java.io.File, Baseline.AcceptanceVerify)}.
 */
public class AcceptanceCriteriaEditorDialog extends TitleAreaDialog {

	private final String baselineId;
	private final Baseline.AcceptanceVerify current;

	private Button enabledCheck;
	private Text criteriaText;
	private Button requiredCheck;
	private Text judgeModelText;

	private Baseline.AcceptanceVerify result;

	/**
	 * @param parentShell the parent shell
	 * @param baselineId  the baseline id (shown in the title)
	 * @param current     the baseline's current criteria, or {@code null} when it has none
	 */
	public AcceptanceCriteriaEditorDialog(Shell parentShell, String baselineId, Baseline.AcceptanceVerify current) {
		super(parentShell);
		this.baselineId = baselineId;
		this.current = current;
	}

	@Override
	protected void configureShell(Shell shell) {
		super.configureShell(shell);
		shell.setText("Edit acceptance criteria"); //$NON-NLS-1$
	}

	@Override
	protected boolean isResizable() {
		return true;
	}

	@Override
	protected Control createDialogArea(Composite parent) {
		setTitle("Acceptance criteria (LLM judge) for '" + baselineId + "'"); //$NON-NLS-1$ //$NON-NLS-2$
		setMessage("One criterion per line, each an outcome the judge can check from the solution files " //$NON-NLS-1$
				+ "or the run's final answer.", IMessageProvider.INFORMATION); //$NON-NLS-1$

		Composite area = (Composite) super.createDialogArea(parent);
		Composite form = new Composite(area, SWT.NONE);
		form.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
		form.setLayout(new GridLayout(2, false));

		enabledCheck = new Button(form, SWT.CHECK);
		enabledCheck.setText("Include acceptance criteria in this baseline"); //$NON-NLS-1$
		enabledCheck.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		enabledCheck.setSelection(current != null && current.hasCriteria());

		Label criteriaLabel = new Label(form, SWT.NONE);
		criteriaLabel.setText("Criteria (one per line):"); //$NON-NLS-1$
		criteriaLabel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));

		criteriaText = new Text(form, SWT.MULTI | SWT.BORDER | SWT.WRAP | SWT.V_SCROLL);
		GridData cgd = new GridData(SWT.FILL, SWT.FILL, true, true, 2, 1);
		cgd.widthHint = 640;
		cgd.heightHint = 220;
		criteriaText.setLayoutData(cgd);
		criteriaText.setText(current != null ? String.join("\n", current.criteria()) : ""); //$NON-NLS-1$ //$NON-NLS-2$
		criteriaText.getAccessible().addAccessibleListener(new org.eclipse.swt.accessibility.AccessibleAdapter() {
			@Override
			public void getName(org.eclipse.swt.accessibility.AccessibleEvent e) {
				e.result = "Acceptance criteria, one per line"; //$NON-NLS-1$
			}
		});

		requiredCheck = new Button(form, SWT.CHECK);
		requiredCheck.setText("Required: a judge FAIL fails the baseline (otherwise advisory)"); //$NON-NLS-1$
		requiredCheck.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		requiredCheck.setSelection(current == null || current.required());

		new Label(form, SWT.NONE).setText("Judge model (optional):"); //$NON-NLS-1$
		judgeModelText = new Text(form, SWT.BORDER);
		judgeModelText.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		judgeModelText.setMessage("blank = a default model that differs from the builder"); //$NON-NLS-1$
		if (current != null && current.judgeModel() != null) {
			judgeModelText.setText(current.judgeModel());
		}

		enabledCheck.addListener(SWT.Selection, e -> updateEnablement());
		updateEnablement();
		return area;
	}

	private void updateEnablement() {
		boolean on = enabledCheck.getSelection();
		criteriaText.setEnabled(on);
		requiredCheck.setEnabled(on);
		judgeModelText.setEnabled(on);
	}

	/**
	 * Splits the editor text into criteria: one per non-blank line, trimmed.
	 *
	 * @param text the editor text (may be {@code null})
	 * @return the criteria, in order
	 */
	static List<String> parseCriteria(String text) {
		List<String> out = new ArrayList<>();
		if (text == null) {
			return out;
		}
		for (String line : text.split("\\R")) { //$NON-NLS-1$
			String c = line.strip();
			if (!c.isEmpty()) {
				out.add(c);
			}
		}
		return out;
	}

	@Override
	protected void okPressed() {
		if (!enabledCheck.getSelection()) {
			result = null;
			super.okPressed();
			return;
		}
		List<String> criteria = parseCriteria(criteriaText.getText());
		if (criteria.isEmpty()) {
			setErrorMessage("Enter at least one criterion, or uncheck \"Include\" to remove the judge."); //$NON-NLS-1$
			return;
		}
		String model = judgeModelText.getText().strip();
		result = new Baseline.AcceptanceVerify(criteria, model.isEmpty() ? null : model, requiredCheck.getSelection());
		super.okPressed();
	}

	/** @return {@code true} when the user kept the judge enabled (only valid after OK) */
	public boolean isEnabled() {
		return result != null;
	}

	/** @return the new criteria, or {@code null} to remove the judge (only valid after OK) */
	public Baseline.AcceptanceVerify getAcceptance() {
		return result;
	}
}
