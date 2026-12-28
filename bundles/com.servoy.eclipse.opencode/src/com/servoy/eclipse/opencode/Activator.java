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

import java.io.File;
import java.io.IOException;
import java.net.URL;

import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Plugin;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.ui.console.ConsolePlugin;
import org.eclipse.ui.console.IConsoleManager;
import org.osgi.framework.BundleContext;

import com.servoy.eclipse.model.util.ServoyLog;
import com.servoy.eclipse.ngclient.ui.EclipseIOConsole;
import com.servoy.eclipse.ngclient.ui.IConsole;
import com.servoy.eclipse.ngclient.ui.IRunNPMCommand;
import com.servoy.eclipse.ngclient.ui.RunNPMCommand;
import com.servoy.eclipse.ngclient.ui.StringOutputStream;

/**
 * Plugin activator for {@code com.servoy.eclipse.opencode}.
 * <p>
 * On startup, schedules {@link OpencodeFolderCreatorJob} (unless the
 * {@code opencode.url} system property is set, which means an external server
 * is used). Holds a reference to the running {@link RunOpencodeCommand} job and
 * the inner {@link RunNPMCommand} so both can be cancelled cleanly on shutdown.
 * </p>
 * <p>
 * Server-ready coordination state is delegated to {@link OpencodeServerState}
 * so that the latch/port logic can be unit-tested without an OSGi runtime.
 * </p>
 *
 * @author jcompagner
 * @since 2026.06
 */
public class Activator extends Plugin {
	public static final String PLUGIN_ID = "com.servoy.eclipse.opencode";

	/**
	 * Grace window (ms) to wait for opencode to exit on its own after the Windows
	 * stdin-lease close before the brute-force fallback is used. Windows gets a
	 * longer window because the {@code --stdio} scoped shutdown has to cancel turns
	 * and tear down MCP child trees itself.
	 */
	private static final long WINDOWS_GRACE_MS = 5000L;

	/**
	 * Grace window (ms) to wait for opencode to exit on its own after the POSIX
	 * group {@code SIGTERM} before the brute-force fallback is used.
	 */
	private static final long POSIX_GRACE_MS = 2500L;

	private static Activator instance;

	/**
	 * The outer Eclipse Job that owns the server lifecycle (used to cancel its
	 * monitor on shutdown).
	 */
	volatile Job serverJob;

	/**
	 * The inner RunNPMCommand that wraps the OS process (used to kill the process
	 * tree on shutdown).
	 */
	volatile IRunNPMCommand serverCommand;

	/** Holds the CountDownLatch and port - extracted for testability. */
	final OpencodeServerState serverState = new OpencodeServerState(RunOpencodeCommand.DEFAULT_PORT);

	/**
	 * Cached opencode install directory, captured while the bundle is fully active.
	 * {@link #getStateLocation()} can throw once the bundle is stopping, so the
	 * orphan sweep in {@link #stopServer()} relies on this cached value instead of
	 * resolving the state location during shutdown.
	 */
	volatile File cachedOpencodeDir;

	IConsole aiConsole;

	public synchronized IConsole getConsole() {
		if (aiConsole == null) {
			try {
				URL imageUrl = getBundle().getEntry("/icons/aichat.png");
				EclipseIOConsole eclipseConsole = new EclipseIOConsole("Servoy AI Console", "servoyAiConsole",
						imageUrl != null ? ImageDescriptor.createFromURL(imageUrl) : null);
				IConsoleManager consoleManager = ConsolePlugin.getDefault().getConsoleManager();
				consoleManager.addConsoles(new org.eclipse.ui.console.IOConsole[] { eclipseConsole });
				aiConsole = eclipseConsole;
			} catch (NullPointerException e) {
				return null;
			}
		}
		return aiConsole;
	}

	public void logToConsole(String message) {
		IConsole c = getConsole();
		if (c != null) {
			try {
				StringOutputStream out = c.outputStream();
				out.write("[Servoy AI] " + message + "\n");
				out.close();
			} catch (IOException ignored) {
			}
		}
	}

	@Override
	public void start(BundleContext context) throws Exception {
		super.start(context);
		instance = this;

		// Resolve and cache the opencode install dir eagerly, while the bundle is
		// fully active. getStateLocation() can throw once the bundle is stopping,
		// and the shutdown-time orphan sweep in stopServer() must work even when
		// this session never launched a server itself (e.g. cleaning up a process
		// left over from a previous Developer run).
		try {
			cachedOpencodeDir = new File(getStateLocation().toFile(), "opencode");
		} catch (Exception e) {
			ServoyLog.logInfo("OpenCode: could not resolve opencode dir at start: " + e.getMessage());
		}

		// Setup is deferred until the user has both logged in and has an active
		// solution.
		// OpenCodeView.initUrl() calls ensureServerStarting() when all conditions are
		// met.
	}

	@Override
	public void stop(BundleContext context) throws Exception {
		stopServer("OSGi Activator.stop (IDE/framework shutdown)");
		instance = null;
		super.stop(context);
	}

	public static Activator getInstance() {
		return instance;
	}

	// --- server lifecycle ---

	private volatile boolean setupStarted = false;

	/**
	 * Schedules {@link OpencodeFolderCreatorJob} the first time it is called
	 * (idempotent). Must be called only after login is complete and an active
	 * solution is present.
	 */
	public void ensureServerStarting() {
		String urlOverride = System.getProperty(OpencodePerspective.URL_PROPERTY);
		if (urlOverride != null)
			return; // external server, nothing to do
		if (setupStarted)
			return;
		setupStarted = true;
		log(IStatus.INFO, "OpenCode: prerequisites met Ã¢ scheduling setup job."); //$NON-NLS-1$
		new OpencodeFolderCreatorJob().schedule();
	}

	/**
	 * Called by {@link RunOpencodeCommand} once the server is ready to accept
	 * connections.
	 */
	void serverStarted(int port) {
		log(IStatus.INFO, "OpenCode server ready on port " + port + ".");
		serverState.serverStarted(port);
	}

	/**
	 * Blocks until the opencode server is ready or the timeout elapses.
	 *
	 * @return {@code true} if the server started within the timeout
	 */
	public boolean waitForServer(long timeoutMs) throws InterruptedException {
		return serverState.waitForServer(timeoutMs);
	}

	public int getServerPort() {
		return serverState.getServerPort();
	}

	/**
	 * Records the basic-auth password used to secure the embedded opencode server.
	 * Called by {@link RunOpencodeCommand} once it has generated the credential.
	 */
	void setServerPassword(String password) {
		serverState.setServerPassword(password);
	}

	/** @return the opencode server basic-auth password, or {@code null} if unset */
	public String getServerPassword() {
		return serverState.getServerPassword();
	}

	public boolean isServerReady() {
		return serverState.isReady();
	}

	/**
	 * Registers the outer {@link RunOpencodeCommand} job. Called by
	 * {@link RunOpencodeCommand#run} before the server process is launched so that
	 * {@link #stopServer()} can cancel the job's own monitor, which in turn makes
	 * {@code monitor.isCanceled()} return {@code true} in the retry-guard check.
	 */
	void setServerJob(Job job) {
		this.serverJob = job;
	}

	void setServerCommand(IRunNPMCommand cmd) {
		this.serverCommand = cmd;
		// Capture the install dir now, while the bundle is active and
		// getStateLocation() still works, so the orphan sweep during shutdown
		// does not depend on being able to resolve it while stopping.
		if (cachedOpencodeDir == null) {
			cachedOpencodeDir = getOpencodeDir();
		}
	}

	/**
	 * Stops the running opencode server process (called from {@link #stop}).
	 * <p>
	 * The outer {@link RunOpencodeCommand} job is cancelled <em>first</em> so its
	 * {@code monitor.isCanceled()} returns {@code true}. This ensures the retry
	 * guard in {@code run()} sees the cancellation and does not schedule another
	 * attempt after the process is killed.
	 * </p>
	 * <p>
	 * A graceful-first teardown runs before any brute-force kill:
	 * </p>
	 * <ol>
	 * <li><b>Graceful phase:</b> on Windows the command's stdin lease is closed
	 * ({@code closeStdinLease()}), giving the {@code serve --stdio} server its
	 * stdin EOF; on POSIX opencode and its descendants get a {@code SIGTERM}, per
	 * exact pid via {@code ProcessHandle} ({@code terminateGracefully()}). Then we
	 * wait up to {@link #WINDOWS_GRACE_MS} / {@link #POSIX_GRACE_MS} for a clean
	 * exit using a bounded {@code waitFor(timeout)}.</li>
	 * <li><b>Fallback phase (demoted):</b> only if the process is still alive after
	 * the grace window do we run {@link #killProcessTree} ({@code taskkill /F /T}
	 * on Windows, {@code ProcessHandle.destroyForcibly()} on POSIX, + the orphan
	 * sweep + the async stream-closer) - 6d66456's safety net, kept but no longer
	 * exercised on the happy path.</li>
	 * </ol>
	 * <p>
	 * We bypass {@code canceling()} in {@code RunNPMCommand} because during Eclipse
	 * shutdown the ngclient.ui activator is already null, causing
	 * {@code canceling()} to NPE before ever touching the process, which leaves the
	 * {@code readLine()} loop blocked. A final {@link #killOrphansUnderOpencodeDir}
	 * sweep always runs as a last safety net.
	 * </p>
	 */
	public void stopServer() {
		stopServer("unspecified");
	}

	/**
	 * As {@link #stopServer()}, but {@code reason} names what triggered the stop
	 * (e.g. {@code "OSGi Activator.stop (IDE/framework shutdown)"},
	 * {@code "skill-test
	 * runAndExit finally"}). The reason, the calling thread and a trimmed caller
	 * stack are logged by {@link ShutdownDiagnostics} when
	 * {@code -Dopencode.shutdown.debug=true}, so an unattended CI failure shows WHO
	 * tore the server down - the first half of telling a leaked kill of ours apart
	 * from an external host event (OOM / Jenkins restart). See SVY-21643.
	 */
	public void stopServer(String reason) {
		ServoyLog.logInfo("OpenCode: stopServer() called");
		ShutdownDiagnostics.INSTANCE.logShutdownTrigger(reason);
		boolean isWindows = System.getProperty("os.name", "").toLowerCase().contains("win");

		// Cancel the outer job first so monitor.isCanceled() == true in
		// RunOpencodeCommand.run()
		Job job = serverJob;
		if (job != null) {
			ServoyLog.logInfo("OpenCode: cancelling server job");
			job.cancel();
			serverJob = null;
		} else {
			ServoyLog.logInfo("OpenCode: serverJob was null");
		}

		IRunNPMCommand cmd = serverCommand;
		if (cmd != null) {
			// Graceful phase (preferred): let opencode end its running turns and tear
			// down its own MCP child process trees before any brute-force kill.
			//
			// - Windows: close the child's stdin lease, which gives the
			// `serve --stdio` server its stdin EOF (Windows has no real SIGTERM).
			// - POSIX: SIGTERM opencode's descendants and opencode itself, per exact pid
			// via ProcessHandle (never a group signal / external kill - SVY-21643).
			//
			// Then wait up to the platform grace window for a clean exit, using a
			// bounded Process.waitFor(timeout) so a prompt exit returns immediately and
			// a hung process cannot stall IDE shutdown.
			Process process = cmd.getProcess();
			// Opt-in "before" snapshot: the full opencode descendant tree with each
			// process's pgid/sid, so the per-signal logs below can be read against what
			// actually existed and any non-opencode process stands out (SVY-21643).
			ShutdownDiagnostics.INSTANCE.logProcessTreeSnapshot(process);
			// Snapshot of opencode and ALL its descendants, taken BEFORE any signal: once
			// the root has exited, Process.descendants() no longer finds its children, so
			// this is the only way to still reach a bun/MCP child that outlives it.
			java.util.List<ProcessHandle> processTree = cmd instanceof RunExecutableCommand snap
					? snap.snapshotProcessTree()
					: java.util.List.of();
			long graceMs = isWindows ? WINDOWS_GRACE_MS : POSIX_GRACE_MS;
			long graceDeadlineNanos = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(graceMs);
			boolean exitedGracefully = false;
			try {
				// The graceful hooks live only on RunExecutableCommand (this bundle), not
				// on the IRunNPMCommand interface, so narrow to it. The one real opencode
				// server launch is always a RunExecutableCommand; the npm-exec fallback
				// command is not, and simply goes straight to the brute-force fallback
				// (it never had a graceful shutdown path anyway).
				if (cmd instanceof RunExecutableCommand exec) {
					if (isWindows) {
						ServoyLog.logInfo("OpenCode: graceful shutdown - closing stdin lease (Windows)");
						exec.closeStdinLease();
					} else {
						ServoyLog.logInfo(
								"OpenCode: graceful shutdown - SIGTERM to opencode and its descendants (POSIX)");
						exec.terminateGracefully();
					}
				}

				if (process != null) {
					exitedGracefully = process.waitFor(graceMs, java.util.concurrent.TimeUnit.MILLISECONDS);
					ServoyLog.logInfo(
							"OpenCode: graceful wait (" + graceMs + " ms) result - exited=" + exitedGracefully);
				} else {
					// No tracked process - treat as already gone for the fallback decision.
					exitedGracefully = true;
				}
			} catch (InterruptedException ie) {
				Thread.currentThread().interrupt();
				ServoyLog.logInfo("OpenCode: graceful wait interrupted: " + ie.getMessage());
			} catch (Exception e) {
				ServoyLog.logInfo("OpenCode: graceful shutdown phase error: " + e.getMessage());
			}

			// Fallback phase (demoted): only if the process did not exit on its own
			// within the grace window do we run the brute-force taskkill / kill -9 +
			// orphan-sweep path. This preserves 6d66456's orphan/port-lock safety net
			// without exercising it on the happy path.
			if (!exitedGracefully) {
				ServoyLog.logInfo("OpenCode: grace window elapsed, process still alive - brute-force fallback");
				// killProcessTree() does the forced kill. For the real server command only
				// set its cancel flag here: RunExecutableCommand.cancel() would force-kill
				// the same tree itself, sending every SIGKILL twice. The npm-exec fallback
				// command has no such flag, so it keeps its own cancel() as before.
				if (cmd instanceof RunExecutableCommand exec) {
					exec.markCancelled();
				} else {
					cmd.cancel();
				}
				killProcessTree(cmd);
			} else {
				ServoyLog.logInfo("OpenCode: process exited gracefully - skipping brute-force kill");
				// Still set the command's cancel flag so the runCommand() loop unwinds.
				cmd.cancel();
			}
			// The root exiting does not mean its children did: a bun/MCP child can ignore
			// SIGTERM, or still be shutting down after the stdin EOF. Give the snapshot
			// until the end of the grace window, then force-kill whatever is left - even
			// though the root is gone and descendants() can no longer find them.
			int reaped = RunExecutableCommand.reapSurvivors(processTree,
					exitedGracefully ? graceDeadlineNanos : System.nanoTime());
			if (reaped > 0) {
				ServoyLog.logInfo(
						"OpenCode: force-killed " + reaped + " process(es) that outlived the graceful shutdown");
			}
			serverCommand = null;
		} else {
			ServoyLog.logInfo("OpenCode: serverCommand was null");
		}

		// Always run the orphan sweep as a final safety net, even if there was no
		// tracked command/process or the process exited gracefully. opencode may
		// spawn detached children (opencode.exe / bun.exe) that Windows no longer
		// tracks as descendants once the shell exits or is reparented; a child that
		// outlived its parent can keep the server port bound and hold file locks on
		// the install dir - which is what causes the "Folder In Use" error when the
		// install dir is later cleaned up. This sweep is cheap and covers that case.
		killOrphansUnderOpencodeDir(isWindows);

		// Lifecycle tidiness (SVY-21691): once the opencode child is gone, remove the
		// extracted skill pack so a user who later loses the Servoy AI licence does not
		// have the skill folders lingering on disk. Deletes only the recorded zip-owned
		// skill directories; opencode.db / sessions / auth / opencode.json are kept.
		try {
			SkillsZipExtractor.cleanupZipOwnedEntries(OpenCodeUtil.getServoyOpencodeConfigDir());
		} catch (Exception e) {
			ServoyLog.logInfo("OpenCode: skill-pack cleanup on shutdown failed: " + e.getMessage());
		}
	}

	/**
	 * Kills the OS process (and its entire descendant tree) wrapped inside
	 * {@code cmd}.
	 * <p>
	 * On Windows, uses {@code taskkill /F /T} to kill detached children that Java's
	 * {@code process.descendants()} cannot see (e.g. bun spawned by opencode). On
	 * other platforms, walks the Java process tree.
	 * </p>
	 * <p>
	 * After killing, closes the process streams to unblock the {@code readLine()}
	 * loop in {@code RunNPMCommand.runCommand()}.
	 * </p>
	 */
	private void killProcessTree(IRunNPMCommand cmd) {
		Process process = cmd.getProcess();
		if (process == null) {
			ServoyLog.logInfo("OpenCode: killProcessTree - process is null");
			return;
		}

		long pid = process.pid();
		ServoyLog.logInfo("OpenCode: killing process tree, root PID: " + pid + ", alive: " + process.isAlive());

		boolean isWindows = System.getProperty("os.name", "").toLowerCase().contains("win");
		if (isWindows) {
			try {
				ShutdownDiagnostics.INSTANCE.logSweep("brute-force tree kill (Windows)", "taskkill /F /T /PID",
						String.valueOf(pid));
				Process taskkill = new ProcessBuilder("taskkill", "/F", "/T", "/PID", String.valueOf(pid))
						.redirectErrorStream(true).start();
				taskkill.waitFor(5, java.util.concurrent.TimeUnit.SECONDS);
				ServoyLog.logInfo("OpenCode: taskkill /F /T /PID " + pid + " completed");
			} catch (Exception e) {
				ServoyLog.logInfo("OpenCode: taskkill failed: " + e.getMessage());
			}
			// Fallback for when taskkill failed or did not finish: use the Java API.
			// Only needed on Windows - on POSIX the primary path below already IS the
			// Java API, so repeating it there would just send the same SIGKILL twice.
			if (ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false)) {
				ServoyLog.logInfo("OpenCode: PID " + pid + " still alive after taskkill, using Java API fallback");
				process.descendants().forEach(ProcessHandle::destroyForcibly);
				process.destroyForcibly();
			}
		} else {
			// POSIX: SIGKILL the exact pids through ProcessHandle - descendants first, then
			// the root. Never shell out to `kill`/`pkill` here: without a `--`, procps-ng's
			// /usr/bin/kill parses a negative pid as options (kill -TERM -1993873 became
			// kill(-1, SIGTERM)) and took down every process of the jenkins user, including
			// the Jenkins controller (SVY-21643). destroyForcibly() is a direct per-pid
			// syscall, no parsing.
			ShutdownDiagnostics.INSTANCE.logSignal("brute-force SIGKILL via ProcessHandle (descendants + root)", "9",
					String.valueOf(pid));
			try {
				process.descendants().forEach(ProcessHandle::destroyForcibly);
			} catch (RuntimeException ignored) {
				// descendants() can race with exit; the root destroy below still runs.
			}
			process.destroyForcibly();
			ServoyLog.logInfo("OpenCode: SIGKILL sent to pid " + pid + " and its descendants");
		}

		// taskkill /T (and the JDK's ProcessHandle.descendants()) only see processes
		// that Windows/the JVM still track as children/descendants of pid at the
		// moment they run. npm/opencode commonly launches through an intermediate
		// shell (e.g. "cmd.exe /c opencode serve"); if that shell has already
		// exited or been reparented by the time taskkill runs, the real opencode.exe
		// (and any bun.exe it spawns) becomes an orphan with no traceable parent and
		// survives both the taskkill tree-kill and the Java descendants() fallback.
		// Sweep for any leftover process whose command line points at *this*
		// bundle's managed opencode install directory, independent of any
		// parent/child relationship. This directory is always the same
		// workspace-relative OSGi state location - {workspace}/.metadata/.plugins/
		// com.servoy.eclipse.opencode/opencode - whether Eclipse is running from
		// source or from an installed Servoy Developer product, so the sweep works
		// identically in both cases.
		killOrphansUnderOpencodeDir(isWindows);

		// Close streams to unblock readLine() in RunNPMCommand.runCommand().
		//
		// IMPORTANT: this must never be done synchronously on this thread. On Windows,
		// closing a stream's underlying handle while another thread has a pending
		// blocking read() on that same handle causes CloseHandle to block until that
		// read completes. If taskkill did not manage to kill a detached grandchild
		// (npm/bun can spawn processes outside the tracked tree) the pipe's write end
		// may still be open somewhere, so the read never completes - and neither would
		// this close() call. Since this method runs on the OSGi "Framework stop"
		// thread during Eclipse shutdown, a blocked close() here would hang the entire
		// IDE shutdown forever (the main thread waits on SystemModule.waitForStop()
		// for this bundle's stop() to return). Doing the close on a daemon thread
		// guarantees stopServer()/stop() always return promptly, even if the OS-level
		// close never unblocks.
		Thread closer = new Thread(() -> {
			try {
				process.getInputStream().close();
			} catch (Exception ignored) {
			}
			try {
				process.getErrorStream().close();
			} catch (Exception ignored) {
			}
			ServoyLog.logInfo("OpenCode: process streams closed for PID: " + pid);
		}, "OpenCode-ProcessStreamCloser");
		closer.setDaemon(true);
		closer.start();
		ServoyLog.logInfo("OpenCode: process stream close scheduled (async) for PID: " + pid);
	}

	/**
	 * Force-kills any remaining OS process whose command line references this
	 * bundle's managed opencode install directory
	 * ({@code {stateLocation}/opencode}), regardless of parent/child relationship.
	 * This is a safety net for processes orphaned by {@link #killProcessTree} (see
	 * the comment there for why that can happen), so leftover {@code opencode.exe}
	 * / {@code bun.exe} processes don't keep running - and keep the port bound -
	 * after Eclipse shuts down.
	 * <p>
	 * The marker directory is this bundle's OSGi state location
	 * ({@code getStateLocation()/opencode}), which resolves the same way whether
	 * Eclipse is launched from source (workspace {@code .metadata/.plugins/...}) or
	 * from an installed Servoy Developer product (product's
	 * {@code configuration/.../ .metadata/.plugins/...}) - both cases go through
	 * the same {@code Plugin#getStateLocation()} API, so this sweep works
	 * identically for both.
	 * </p>
	 */
	private void killOrphansUnderOpencodeDir(boolean isWindows) {
		File opencodeDir = getOpencodeDir();
		if (opencodeDir == null) {
			ServoyLog.logInfo("OpenCode: orphan sweep skipped - opencode dir unknown");
			return;
		}
		String marker = opencodeDir.getAbsolutePath();
		try {
			if (isWindows) {
				String escaped = marker.replace("'", "''");
				// For every process whose command line references the managed
				// opencode dir, kill the whole tree rooted at it via
				// `taskkill /F /T /PID`. Using taskkill (not Stop-Process) is
				// important: opencode.exe spawns its own children, and Stop-Process
				// -Force only kills the matched PID, leaving grandchildren behind
				// that keep the port bound and hold locks on the install folder.
				// The whole thing is retried a few times because a process can be
				// spawned/reparented in between the enumeration and the kill (this
				// is exactly the race that let the previous single-pass sweep leave
				// one opencode.exe alive after shutdown).
				String script = "for ($i=0; $i -lt 5; $i++) {"
						+ " $procs = Get-CimInstance Win32_Process | Where-Object { $_.CommandLine -and $_.CommandLine.Contains('"
						+ escaped + "') };" + " if (-not $procs) { break }"
						+ " foreach ($p in $procs) { & taskkill /F /T /PID $p.ProcessId 2>$null | Out-Null }"
						+ " Start-Sleep -Milliseconds 300 }";
				ShutdownDiagnostics.INSTANCE.logSweep("orphan sweep (Windows)", "taskkill /F /T /PID per matching process",
						marker);
				Process ps = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script)
						.redirectErrorStream(true).start();
				ps.waitFor(15, java.util.concurrent.TimeUnit.SECONDS);
			} else {
				// Same match as the old `pkill -9 -f <marker>` (full command line contains
				// this bundle's absolute install dir), but done in-JVM with ProcessHandle so
				// no external kill binary is involved (SVY-21643: /usr/bin/kill misparsed a
				// negative pid into kill(-1) and killed the Jenkins controller). It also lets
				// us explicitly skip this JVM and its ancestors, which an external pkill
				// could not guarantee.
				ShutdownDiagnostics.INSTANCE.logSweep("orphan sweep (POSIX, ProcessHandle)", "destroyForcibly per matching pid",
						marker);
				java.util.Set<Long> protectedPids = protectedPids();
				ProcessHandle.allProcesses().filter(h -> !protectedPids.contains(Long.valueOf(h.pid()))).filter(
						h -> h.info().commandLine().map(cl -> cl.contains(marker)).orElse(Boolean.FALSE).booleanValue())
						.forEach(h -> {
							ShutdownDiagnostics.INSTANCE.logSignal("orphan sweep SIGKILL", "9", String.valueOf(h.pid()));
							h.destroyForcibly();
						});
			}
			ServoyLog.logInfo("OpenCode: orphan sweep completed for dir: " + marker);
		} catch (Exception e) {
			ServoyLog.logInfo("OpenCode: orphan sweep failed: " + e.getMessage());
		}
	}

	/**
	 * @return the pids the orphan sweep must never touch: this JVM and every
	 *         ancestor of it (on CI that chain is mvn, the Jenkins build shell and
	 *         the Jenkins controller itself). Defence in depth for SVY-21643 - the
	 *         sweep matches by command line, so this guarantees it can never hit
	 *         the process tree that launched us even if an ancestor's command line
	 *         happened to contain the install dir.
	 */
	private static java.util.Set<Long> protectedPids() {
		java.util.Set<Long> pids = new java.util.HashSet<>();
		java.util.Optional<ProcessHandle> h = java.util.Optional.of(ProcessHandle.current());
		while (h.isPresent()) {
			pids.add(Long.valueOf(h.get().pid()));
			h = h.get().parent();
		}
		return pids;
	}

	/**
	 * @return the opencode install directory managed by
	 *         {@link OpencodeFolderCreatorJob} / {@link RunOpencodeCommand} (i.e.
	 *         {@code {stateLocation}/opencode}), or {@code null} if the state
	 *         location is not available (e.g. plugin not properly started, as in
	 *         some unit tests).
	 */
	private File getOpencodeDir() {
		File cached = cachedOpencodeDir;
		if (cached != null) {
			return cached;
		}
		try {
			return new File(getStateLocation().toFile(), "opencode");
		} catch (Exception e) {
			return null;
		}
	}

	// --- logging helpers ---

	/**
	 * Writes directly to this plugin's log (i.e. {@code .metadata/.log}) using our
	 * own bundle ID. Safe to call during {@link #stop} because the platform log
	 * outlives individual plugin activators.
	 */
	private void log(int severity, String message) {
		ILog log = getLog();
		if (log != null) {
			log.log(new Status(severity, PLUGIN_ID, message));
		}
	}
}
