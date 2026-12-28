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

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.core.runtime.IProgressMonitor;

import com.servoy.eclipse.model.util.ServoyLog;
import com.servoy.eclipse.ngclient.ui.IRunNPMCommand;
import com.servoy.eclipse.ngclient.ui.StringOutputStream;

/**
 * Runs a plain OS executable and adapts it to the {@link IRunNPMCommand}
 * contract, so {@link RunOpencodeCommand} can launch the opencode server the
 * same way it launched the {@code npm exec} command, and
 * {@code Activator.stopServer()} can keep stopping it through the identical
 * {@link #getProcess()} / {@link #cancel()} calls.
 * <p>
 * Unlike {@code RunNPMCommand} this does <em>not</em> go through Node/npm: the
 * opencode CLI ships as a native executable, so we start it directly. That has
 * two benefits over {@code npm exec -- opencode serve}:
 * <ul>
 * <li>The process's working directory can be the Servoy project root while the
 * executable still lives in the managed install directory - opencode derives
 * its default {@code location} (and therefore where a newly created session is
 * stored) from {@code process.cwd()}, so this is what makes a created session
 * land under the project instead of the install/state folder.</li>
 * <li>No intermediate shell/Node process sits between us and opencode, so the
 * child that must be killed on shutdown is the process we started - the source
 * of the detached-orphan problem the npm path had.</li>
 * </ul>
 * Only the members {@link RunOpencodeCommand} and {@code Activator} actually
 * use are meaningful ({@link #runCommand}, {@link #getExitCode},
 * {@link #getProcess}, {@link #cancel}, {@link #setExtraEnvironment},
 * {@link #setOutputStream}); the job-scheduling members of the interface are
 * not used for the server command (it is driven synchronously from
 * {@link RunOpencodeCommand#run}) and are implemented as no-ops.
 */
public class RunExecutableCommand implements IRunNPMCommand {

	private final File executable;
	private final List<String> arguments;
	private final File workingDirectory;

	private final Map<String, String> extraEnvironment = new java.util.HashMap<>();
	private StringOutputStream outputStream;

	private volatile Process process;
	private volatile boolean cancelled;
	private int exitCode = -1;

	/**
	 * Upper bound (SVY-21643) on how long {@link #runCommand} waits for the child
	 * to exit after its output stream has closed, before force-killing the whole
	 * tree. The output stream closing already signals the child is on its way out,
	 * so this only guards the pathological case where a grandchild keeps the
	 * process (and thus this non-daemon Job thread, and the forked JVM) alive.
	 */
	private static final long PROCESS_EXIT_WAIT_MS = 5000L;

	/**
	 * Effective bounded-wait; only tests shorten it (see
	 * {@link #setProcessExitWaitMs}).
	 */
	private volatile long processExitWaitMs = PROCESS_EXIT_WAIT_MS;

	/**
	 * Test seam: shortens the bounded wait for a child that survives its closed
	 * output stream.
	 */
	void setProcessExitWaitMs(long millis) {
		this.processExitWaitMs = millis;
	}

	/**
	 * Guards against closing the stdin lease more than once (idempotency).
	 */
	private volatile boolean stdinLeaseClosed;

	/**
	 * @param executable       the executable to run (absolute path)
	 * @param arguments        the arguments passed after the executable
	 * @param workingDirectory the process working directory, or {@code null} to
	 *                         inherit the JVM's
	 */
	public RunExecutableCommand(File executable, List<String> arguments, File workingDirectory) {
		this.executable = executable;
		this.arguments = List.copyOf(arguments);
		this.workingDirectory = workingDirectory;
	}

	@Override
	public void runCommand(IProgressMonitor monitor) throws IOException, InterruptedException {
		StringOutputStream console = outputStream;
		if (monitor != null && monitor.isCanceled()) {
			exitCode = RunNPMCommandExit.CANCELLED;
			return;
		}

		List<String> command = new ArrayList<>();
		command.add(executable.getAbsolutePath());
		command.addAll(arguments);

		ProcessBuilder builder = new ProcessBuilder(command);
		if (workingDirectory != null) {
			builder.directory(workingDirectory);
		}
		builder.environment().putAll(extraEnvironment);
		// Keep the child's stdin as a JVM-held pipe (the ProcessBuilder default), so
		// process.getOutputStream() is a usable write end. Closing that write end
		// (closeStdinLease()) gives `opencode serve --stdio` its stdin EOF, which is
		// the Windows graceful-shutdown signal. Do NOT redirect stdin to INHERIT.
		builder.redirectInput(ProcessBuilder.Redirect.PIPE);
		// Merge stderr into stdout so a single reader captures everything, exactly
		// like the npm command did.
		builder.redirectErrorStream(true);

		writeConsole(console, "\n---- Launching opencode:\n" + String.join(" ", command));
		writeConsole(console,
				"In dir: " + (workingDirectory != null ? workingDirectory.getAbsolutePath() : "<inherited>"));

		process = builder.start();

		// Opt-in: record the launch-time process topology (pid/pgid/sid of the child
		// and of this JVM) so a later shutdown log can be read against it (SVY-21643).
		ShutdownDiagnostics.INSTANCE.logLaunchTopology(process);

		// Stream the merged output to the console until the process closes it.
		try (BufferedReader reader = new BufferedReader(
				new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
			String line;
			while ((line = reader.readLine()) != null) {
				writeConsole(console, line);
			}
		} catch (IOException e) {
			// Stream torn down (e.g. process killed on shutdown) - not fatal.
			if (!cancelled) {
				ServoyLog.logInfo("OpenCode: error reading server output: " + e.getMessage());
			}
		}

		// Bounded wait (SVY-21643): never block the (non-daemon) server Job thread on
		// an unbounded waitFor(). If the child survived the shutdown signals (a
		// bun/node
		// grandchild kept the group alive on CI), an unbounded wait here holds this
		// thread - and therefore the forked workbench JVM - open forever, which hung
		// the
		// headless skilltest build for hours (build #76). Once cancelled, force-kill
		// the
		// whole tree and stop waiting so the thread returns and the JVM can exit.
		if (!process.waitFor(processExitWaitMs, java.util.concurrent.TimeUnit.MILLISECONDS)) {
			ServoyLog.logInfo("OpenCode: process did not exit within " + processExitWaitMs
					+ " ms of its output stream closing - force-killing the tree");
			forceKillTree();
			// Give the force-kill a brief moment; do not wait unbounded again.
			process.waitFor(2000, java.util.concurrent.TimeUnit.MILLISECONDS);
		}
		exitCode = cancelled ? RunNPMCommandExit.CANCELLED
				: (process.isAlive() ? RunNPMCommandExit.CANCELLED : process.exitValue());
		writeConsole(console, "opencode exited with code " + exitCode);
	}

	private static void writeConsole(StringOutputStream console, String message) {
		if (console == null) {
			return;
		}
		try {
			console.write(message + "\n");
		} catch (IOException ignored) {
			// Console gone - nothing useful to do.
		}
	}

	@Override
	public int getExitCode() {
		return exitCode;
	}

	@Override
	public Process getProcess() {
		return process;
	}

	@Override
	public boolean cancel() {
		markCancelled();
		// Force-kill the whole tree and break the pipe the reader loop is blocked on,
		// so the (non-daemon) server Job thread in runCommand() unwinds promptly
		// instead of sitting in readLine()/waitFor() on a surviving child (SVY-21643).
		forceKillTree();
		return true;
	}

	/**
	 * Flags this command as cancelled WITHOUT killing anything, so
	 * {@link #runCommand} reports {@code CANCELLED} (no retry) and treats a
	 * torn-down output stream as expected. Used by {@code Activator.stopServer()}
	 * when its own {@code killProcessTree()} does the forced kill, so the tree is
	 * not SIGKILLed twice. Idempotent.
	 */
	public void markCancelled() {
		cancelled = true;
	}

	/**
	 * Force-terminates the launched process and its descendant tree, and closes its
	 * output stream so the {@code readLine()} loop in {@link #runCommand} returns
	 * (SVY-21643). Best-effort and idempotent; never throws out of shutdown.
	 * Reaches bun/node/MCP grandchildren through {@link Process#descendants()};
	 * {@code destroyForcibly()} on each handle is the cross-platform safety net.
	 */
	private void forceKillTree() {
		Process p = process;
		if (p == null) {
			return;
		}
		try {
			p.descendants().forEach(ProcessHandle::destroyForcibly);
		} catch (RuntimeException ignored) {
			// descendants() can race with exit; ignore.
		}
		p.destroyForcibly();
		// Closing the child's stdout unblocks the readLine() loop even if a detached
		// grandchild still holds the write end; this must not block the caller, so a
		// close that hangs (Windows, pending read on the same handle) is isolated on a
		// daemon thread - exactly as Activator.killProcessTree does.
		Thread closer = new Thread(() -> {
			try {
				p.getInputStream().close();
			} catch (Exception ignored) {
				// stream already gone - nothing to do
			}
		}, "OpenCode-ExecStreamCloser");
		closer.setDaemon(true);
		closer.start();
	}

	/**
	 * Closes the write end of the child's stdin pipe, giving a
	 * {@code opencode serve --stdio} server its stdin EOF. opencode's scoped server
	 * effect ends on that EOF, which cancels running turns and stops its MCP child
	 * process trees - the Windows graceful-shutdown mechanism.
	 * <p>
	 * Null-safe (no-op when the process never started) and idempotent (safe to call
	 * repeatedly); never throws out of shutdown.
	 */
	public void closeStdinLease() {
		if (stdinLeaseClosed) {
			return;
		}
		stdinLeaseClosed = true;
		Process p = process;
		if (p == null) {
			return;
		}
		try {
			p.getOutputStream().close();
			ServoyLog.logInfo("OpenCode: stdin lease closed (graceful --stdio shutdown signal)");
		} catch (Exception e) {
			// Stream already gone or process dead - graceful signal is best-effort.
			ServoyLog.logInfo("OpenCode: closeStdinLease() - nothing to close: " + e.getMessage());
		}
	}

	/**
	 * POSIX graceful termination: sends {@code SIGTERM} to opencode's descendants
	 * (bun, MCP servers) and then to opencode itself, through
	 * {@link ProcessHandle#destroy()} - one direct syscall per exact pid - so they
	 * can dispose cleanly. The caller then waits a grace window before escalating
	 * to a forced kill.
	 * <p>
	 * No external {@code kill} binary and no negative-pid (process-group) signal is
	 * ever used: that is what took down the Jenkins controller (SVY-21643, see the
	 * comment in the body).
	 * </p>
	 *
	 * @return {@code true} if the SIGTERM to opencode itself was issued,
	 *         {@code false} when no process was started or it was already gone.
	 *         Never throws.
	 */
	public boolean terminateGracefully() {
		Process p = process;
		if (p == null) {
			return false;
		}
		long pid = p.pid();
		// SVY-21643 root cause (builds #80/#81/#83): this used to run the external
		// `kill -TERM -<pid>` binary to signal opencode's process group, WITHOUT the
		// `--` that POSIX requires before a negative pid. procps-ng's /usr/bin/kill
		// then parses the negative pid as options, and on the build server
		// `kill -TERM -1993873` became kill(-1, SIGTERM) - "signal every process this
		// user may signal" - which SIGTERM'd the Jenkins controller, the workbench and
		// mvn all at once (confirmed with strace: `kill -TERM -2023865` issued
		// kill(-2, SIGTERM)). Whether it hit -1 depended on the pid's digits, which is
		// why earlier runs survived.
		//
		// So NEVER shell out to kill. Signal the exact pids through ProcessHandle
		// instead: destroy() is a direct SIGTERM syscall to one pid, with no command
		// line to parse and no group / -1 targeting possible. Descendants first, then
		// opencode itself, so opencode still gets its graceful SIGTERM and its children
		// (bun / MCP servers) are not orphaned. Not gated on the process-group check
		// any
		// more: no group signal is sent, so the SIGTERM must always go out.
		//
		// POSIX only: on Windows ProcessHandle.destroy() is a hard TerminateProcess, so
		// the caller uses closeStdinLease() there instead.
		ShutdownDiagnostics.INSTANCE.logSignal("graceful SIGTERM via ProcessHandle (descendants + root)", "TERM",
				String.valueOf(pid));
		try {
			p.descendants().forEach(ProcessHandle::destroy);
		} catch (RuntimeException ignored) {
			// descendants() can race with exit; the root destroy below still runs.
		}
		boolean sent = p.toHandle().destroy();
		ServoyLog.logInfo("OpenCode: sent SIGTERM to opencode pid " + pid + " and its descendants (graceful shutdown)");
		return sent;
	}

	/**
	 * Snapshot of the launched process and every descendant it has right now (bun,
	 * MCP servers, ...). Take it BEFORE any shutdown signal: once the root has
	 * exited, {@link Process#descendants()} no longer finds its children, so this
	 * list is the only way to still reach a child that outlives it (SVY-21643).
	 * Each {@link ProcessHandle} is bound to its pid and start time, so a recycled
	 * pid is never signalled.
	 *
	 * @return the root and its descendants, or an empty list when nothing was
	 *         started
	 */
	public List<ProcessHandle> snapshotProcessTree() {
		Process p = process;
		if (p == null) {
			return List.of();
		}
		List<ProcessHandle> tree = new ArrayList<>();
		try {
			p.descendants().forEach(tree::add);
		} catch (RuntimeException ignored) {
			// descendants() can race with exit; the root is still added below.
		}
		tree.add(p.toHandle());
		return tree;
	}

	/**
	 * Waits until {@code deadlineNanos} ({@link System#nanoTime()} based) for every
	 * process of {@code snapshot} to exit on its own, then force-kills the ones
	 * that are still alive. Unlike {@link #forceKillTree()} this works after the
	 * root has already exited, which is when a surviving child would otherwise be
	 * missed. Bounded and best-effort; never throws.
	 *
	 * @return the number of processes that had to be force-killed
	 */
	public static int reapSurvivors(List<ProcessHandle> snapshot, long deadlineNanos) {
		int killed = 0;
		for (ProcessHandle handle : snapshot) {
			try {
				long remainingNanos = Math.max(0L, deadlineNanos - System.nanoTime());
				if (handle.isAlive()) {
					try {
						handle.onExit().get(remainingNanos, java.util.concurrent.TimeUnit.NANOSECONDS);
					} catch (java.util.concurrent.TimeoutException | java.util.concurrent.ExecutionException e) {
						// still running after the grace window - handled below
					}
				}
				if (handle.isAlive() && handle.destroyForcibly()) {
					killed++;
					ServoyLog.logInfo("OpenCode: force-killed surviving process " + handle.pid());
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				break;
			} catch (RuntimeException e) {
				ServoyLog.logInfo("OpenCode: could not reap process " + handle.pid() + ": " + e.getMessage());
			}
		}
		return killed;
	}

	@Override
	public void setExtraEnvironment(Map<String, String> environment) {
		extraEnvironment.clear();
		if (environment != null) {
			extraEnvironment.putAll(environment);
		}
	}

	@Override
	public void setOutputStream(StringOutputStream outputStream) {
		this.outputStream = outputStream;
	}

	// --- Job-scheduling members of the interface: not used for the server
	// command, which RunOpencodeCommand drives directly via runCommand(). ---

	@Override
	public void setUser(boolean user) {
		// No-op: this command is not scheduled as a standalone job.
	}

	@Override
	public void schedule() {
		throw new UnsupportedOperationException("RunExecutableCommand is run directly, not scheduled");
	}

	@Override
	public void join() {
		// No-op: nothing to join, runCommand() is synchronous.
	}

	/** Exit-code constant mirror to avoid a hard dependency on RunNPMCommand's. */
	static final class RunNPMCommandExit {
		static final int CANCELLED = com.servoy.eclipse.ngclient.ui.RunNPMCommand.EXIT_CODE_CANCELLED;

		private RunNPMCommandExit() {
		}
	}
}
