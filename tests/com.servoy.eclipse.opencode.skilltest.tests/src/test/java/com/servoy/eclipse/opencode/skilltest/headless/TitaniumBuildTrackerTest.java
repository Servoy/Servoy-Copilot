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

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.Job;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class TitaniumBuildTrackerTest {

	private static final String FAMILY = "Copy_Build_Sources"; //$NON-NLS-1$

	private final AtomicLong clockNanos = new AtomicLong();
	private final TitaniumBuildTracker tracker = new TitaniumBuildTracker(FAMILY, clockNanos::get);

	/** A never-scheduled job; only its name and family are read by the tracker. */
	private static Job job(String name, Object family) {
		return new Job(name) {
			@Override
			protected IStatus run(IProgressMonitor monitor) {
				return Status.OK_STATUS;
			}

			@Override
			public boolean belongsTo(Object f) {
				return family.equals(f);
			}
		};
	}

	/**
	 * A job event. A dynamic proxy because IJobChangeEvent is an interface and only
	 * getJob/getResult are read (Mockito is not on this fragment's classpath).
	 */
	private static IJobChangeEvent event(Job job, IStatus result) {
		return (IJobChangeEvent) Proxy.newProxyInstance(TitaniumBuildTrackerTest.class.getClassLoader(),
				new Class<?>[] { IJobChangeEvent.class }, (proxy, method, args) -> switch (method.getName()) {
					case "getJob" -> job; //$NON-NLS-1$
					case "getResult" -> result; //$NON-NLS-1$
					default -> throw new UnsupportedOperationException(method.getName());
				});
	}

	private void run(Job job, long seconds, IStatus result) {
		tracker.running(event(job, null));
		clockNanos.addAndGet(seconds * 1_000_000_000L);
		tracker.done(event(job, result));
	}

	@Test
	@DisplayName("no build job during the baseline: says so, with the disabled flag")
	void noBuild() {
		TitaniumBuildTracker.Snapshot before = tracker.snapshot();
		assertEquals("titanium build: disabled=false, no build job ran", tracker.describeSince(before, false)); //$NON-NLS-1$
	}

	@Test
	@DisplayName("finished build jobs: count, total seconds and job names")
	void finishedJobs() {
		TitaniumBuildTracker.Snapshot before = tracker.snapshot();
		run(job("Copy sources", FAMILY), 4, Status.OK_STATUS); //$NON-NLS-1$
		run(job("Titanium NG build", FAMILY), 95, Status.OK_STATUS); //$NON-NLS-1$
		assertEquals("titanium build: disabled=false, 2 build job(s) finished in 99s [Copy sources, Titanium NG build]", //$NON-NLS-1$
				tracker.describeSince(before, false));
	}

	@Test
	@DisplayName("only jobs since the snapshot count; failures and still-running jobs are named")
	void sinceSnapshotFailuresAndRunning() {
		run(job("earlier build", FAMILY), 30, Status.OK_STATUS); //$NON-NLS-1$
		TitaniumBuildTracker.Snapshot before = tracker.snapshot();
		run(job("Titanium NG build", FAMILY), 10, Status.error("boom")); //$NON-NLS-1$ //$NON-NLS-2$
		Job running = job("pnpm install", FAMILY); //$NON-NLS-1$
		tracker.running(event(running, null));
		assertEquals("titanium build: disabled=true, 1 build job(s) finished in 10s, 1 failed, still running: [pnpm install]" //$NON-NLS-1$
				+ " [Titanium NG build, pnpm install]", tracker.describeSince(before, true)); //$NON-NLS-1$
	}

	@Test
	@DisplayName("jobs of other families and jobs done without running are ignored")
	void ignoresOtherJobs() {
		TitaniumBuildTracker.Snapshot before = tracker.snapshot();
		run(job("Building workspace", "other"), 20, Status.OK_STATUS); //$NON-NLS-1$ //$NON-NLS-2$
		tracker.done(event(job("cancelled before running", FAMILY), Status.CANCEL_STATUS)); //$NON-NLS-1$
		assertEquals("titanium build: disabled=false, no build job ran", tracker.describeSince(before, false)); //$NON-NLS-1$
	}
}
