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

package com.servoy.eclipse.opencode.skilltest.headless;

import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;

import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.JobChangeAdapter;

/**
 * Records the Titanium NG build jobs (the {@code CopySourceFolderAction.JOB_FAMILY}
 * family: node folder copy, package checker, npm/pnpm install and the angular build)
 * that ran during the skill-test run, so each baseline's console output can say
 * whether a Titanium build happened while it ran and how long it took (SVY-21659).
 * The build output goes to an Eclipse console that CI does not capture, so without
 * this a scenario that needs the built client (e.g. a Cypress run) gives no clue
 * whether the client was ever built.
 * <p>
 * Registered once on the job manager; {@link #snapshot()} before a baseline and
 * {@link #describeSince(Snapshot, boolean)} after it give the per-baseline line.
 * Thread-safe: job events arrive on worker threads.
 * </p>
 */
final class TitaniumBuildTracker extends JobChangeAdapter {

	/** Totals at one moment; the difference of two is what ran in between. */
	record Snapshot(int finished, long finishedMs, int failed) {
	}

	private final Object family;
	private final LongSupplier nanoTime;
	private final Map<Job, Long> runningSince = new IdentityHashMap<>();
	private final Set<String> namesSinceSnapshot = new LinkedHashSet<>();
	private int finished;
	private long finishedMs;
	private int failed;

	/**
	 * @param family   the job family that marks a Titanium build job
	 * @param nanoTime clock ({@code System::nanoTime} outside tests)
	 */
	TitaniumBuildTracker(Object family, LongSupplier nanoTime) {
		this.family = family;
		this.nanoTime = nanoTime;
	}

	@Override
	public void running(IJobChangeEvent event) {
		Job job = event.getJob();
		if (job != null && job.belongsTo(family)) {
			synchronized (this) {
				runningSince.put(job, Long.valueOf(nanoTime.getAsLong()));
				namesSinceSnapshot.add(job.getName());
			}
		}
	}

	@Override
	public void done(IJobChangeEvent event) {
		Job job = event.getJob();
		if (job == null || !job.belongsTo(family)) {
			return;
		}
		synchronized (this) {
			Long start = runningSince.remove(job);
			if (start == null) {
				return; // done without running (cancelled while waiting): not a build
			}
			finished++;
			finishedMs += (nanoTime.getAsLong() - start.longValue()) / 1_000_000L;
			IStatus result = event.getResult();
			if (result != null && result.getSeverity() == IStatus.ERROR) {
				failed++;
			}
		}
	}

	/** @return the totals so far; resets the job names collected for the next line */
	synchronized Snapshot snapshot() {
		namesSinceSnapshot.clear();
		namesSinceSnapshot.addAll(runningNames());
		return new Snapshot(finished, finishedMs, failed);
	}

	/**
	 * @param before   the snapshot taken before the baseline
	 * @param disabled the current {@code Activator.isNodeExtractionAndTitaniumBuildDisabled()}
	 * @return one line: whether Titanium build jobs ran since {@code before}, how
	 *         many, their total run time, failures, and jobs still running
	 */
	synchronized String describeSince(Snapshot before, boolean disabled) {
		int ran = finished - before.finished();
		long ms = finishedMs - before.finishedMs();
		int errors = failed - before.failed();
		Set<String> stillRunning = runningNames();
		StringBuilder line = new StringBuilder("titanium build: disabled=").append(disabled).append(", "); //$NON-NLS-1$ //$NON-NLS-2$
		if (ran == 0 && stillRunning.isEmpty()) {
			line.append("no build job ran"); //$NON-NLS-1$
		} else {
			line.append(ran).append(" build job(s) finished in ").append(ms / 1000L).append("s"); //$NON-NLS-1$ //$NON-NLS-2$
			if (errors > 0) {
				line.append(", ").append(errors).append(" failed"); //$NON-NLS-1$ //$NON-NLS-2$
			}
			if (!stillRunning.isEmpty()) {
				line.append(", still running: ").append(stillRunning); //$NON-NLS-1$
			}
			line.append(" ").append(namesSinceSnapshot); //$NON-NLS-1$
		}
		return line.toString();
	}

	private Set<String> runningNames() {
		Set<String> names = new LinkedHashSet<>();
		for (Job job : runningSince.keySet()) {
			names.add(job.getName());
		}
		return names;
	}
}
