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
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.URI;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;

import com.servoy.eclipse.model.util.ServoyLog;
import com.servoy.eclipse.ngclient.ui.IConsole;
import com.servoy.eclipse.ngclient.ui.IRunNPMCommand;
import com.servoy.eclipse.ngclient.ui.RunNPMCommand;

/**
 * Long-running Eclipse Job that starts the opencode server.
 * <p>
 * The opencode CLI ships as a native executable, so it is launched directly
 * (see {@link #resolveOpencodeExecutable(File)} and
 * {@link RunExecutableCommand}) with the Servoy project root as its working
 * directory. That working directory matters: opencode derives a new session's
 * location from {@code process.cwd()}, so launching in the project root is what
 * makes a created session belong to the project (and show up in the
 * directory-scoped session list) rather than to the managed install/state
 * folder. Launching the executable directly also avoids an intermediate
 * npm/shell process, so the child tracked for shutdown is the opencode process
 * itself. If the executable cannot be resolved, the job falls back to the
 * original {@code npm exec} launch via
 * {@link com.servoy.eclipse.ngclient.ui.Activator#createNPMCommand(File, List)}.
 * </p>
 * <p>
 * Before launching, {@link #findFreePort(int)} scans upward from
 * {@link #DEFAULT_PORT} to find the first TCP port that is not already bound.
 * This handles the common case of a second Eclipse instance (or any other
 * process) already occupying the default port.
 * </p>
 * <p>
 * The job blocks until the opencode process exits. On unexpected exit it
 * reschedules itself up to {@link #MAX_RETRIES} times. A daemon watchdog thread
 * polls the server HTTP endpoint and calls {@link Activator#serverStarted(int)}
 * once it responds.
 * </p>
 * <p>
 * The serve arguments and launch shape differ per platform to enable a
 * graceful-first shutdown (see {@link #computeServeArgs(int, boolean)} and
 * {@link RunExecutableCommand}):
 * </p>
 * <ul>
 * <li><b>Windows:</b> opencode is launched as {@code serve --stdio} with a
 * JVM-held stdin pipe. Closing that stdin lease on teardown
 * ({@code closeStdinLease()}) makes opencode's scoped server effect end on
 * stdin EOF - cancelling running turns and stopping its MCP child process trees
 * - since Windows has no real {@code SIGTERM}.</li>
 * <li><b>POSIX:</b> opencode is launched directly (no wrapper, so the tracked
 * pid is opencode itself) and stopped with a {@code SIGTERM} to opencode and its
 * descendants, sent per exact pid via {@code ProcessHandle}
 * ({@code terminateGracefully()}) - never a group signal or an external
 * {@code kill} (SVY-21643); {@code --stdio} is not used there.</li>
 * </ul>
 * <p>
 * In both cases {@code --port}/{@code --hostname 127.0.0.1} are kept so the
 * HTTP port is still bound for the watchdog and the BFF servlet, and the
 * existing brute-force kill ({@code taskkill}/{@code destroyForcibly()} + orphan sweep)
 * remains as a last-resort fallback in {@code Activator.stopServer()}.
 * </p>
 *
 * @author jcompagner
 * @since 2026.06
 */
public class RunOpencodeCommand extends Job {
	static final int DEFAULT_PORT = 4096;

	private static final int MAX_RETRIES = 3;
	private static final long RETRY_DELAY_MS = 5_000;

	private final File opencodeDir;
	private final int retryCount;
	private final Map<String, String> additionalEnvVars;

	public RunOpencodeCommand(File opencodeDir) {
		this(opencodeDir, Map.of());
	}

	public RunOpencodeCommand(File opencodeDir, Map<String, String> additionalEnvVars) {
		this(opencodeDir, 0, additionalEnvVars);
	}

	RunOpencodeCommand(File opencodeDir, int retryCount, Map<String, String> additionalEnvVars) {
		super("Running Servoy AI server");
		this.opencodeDir = opencodeDir;
		this.retryCount = retryCount;
		this.additionalEnvVars = Map.copyOf(additionalEnvVars);
		setUser(false);
		setSystem(true);
	}

	@Override
	protected IStatus run(IProgressMonitor monitor) {
		if (!hasNgActivator()) {
			ServoyLog.logError("OpenCode: ngclient.ui Activator not available - cannot start server.", null);
			return new Status(IStatus.ERROR, Activator.PLUGIN_ID, "Node.js Activator not available");
		}

		// Find the first free port starting at DEFAULT_PORT so we don't clash
		// with a running opencode instance from another Eclipse session.
		int port = findFreePort(DEFAULT_PORT);
		if (port != DEFAULT_PORT) {
			ServoyLog.logInfo("OpenCode: port " + DEFAULT_PORT + " in use, using port " + port + " instead.");
		}

		String projectPath = getWorkingDirectory();

		// opencode ships as a native executable. Launch it directly (rather than
		// via `npm exec`) so its working directory can be the Servoy project root:
		// opencode derives a new session's location from process.cwd(), so this is
		// what makes a created session land under the project instead of the
		// install/state folder. Running the executable directly also removes the
		// intermediate npm/shell process, so the child we track for shutdown is the
		// opencode process itself. If the executable cannot be resolved (unexpected
		// install layout) we fall back to the original `npm exec` launch.
		File opencodeExe = resolveOpencodeExecutable(opencodeDir);
		File serverCwd = chooseWorkingDirectory(projectPath, opencodeDir);
		boolean isWindows = System.getProperty("os.name", "").toLowerCase().contains("win");
		List<String> serveArgs = computeServeArgs(port, isWindows);
		IRunNPMCommand serverCommand;
		if (opencodeExe != null) {
			serverCommand = createExecutableCommand(opencodeExe, serveArgs, serverCwd);
		} else {
			ServoyLog.logInfo(
					"OpenCode: opencode executable not found under install dir; falling back to npm exec launch.");
			serverCommand = createNpmCommand(opencodeDir, List.of("exec", "--", "opencode", "serve",
					"--port", String.valueOf(port), "--hostname", "127.0.0.1"));
		}

		Activator activator = getActivator();
		if (activator == null) {
			ServoyLog.logError("OpenCode: Activator not available - cannot start server.", null);
			return new Status(IStatus.ERROR, Activator.PLUGIN_ID, "Activator not available");
		}

		// opencode 2.x secures its HTTP API with HTTP basic auth when
		// OPENCODE_SERVER_PASSWORD is set (username defaults to "opencode"). Generate
		// a fresh random password each launch and hand it to the Activator so the BFF
		// servlet can authenticate every proxied request. Without this the V2 server
		// answers every /api/** call with 401.
		String serverPassword = UUID.randomUUID().toString();
		Map<String, String> env = buildServerEnvironment(additionalEnvVars, projectPath, serverPassword);
		activator.setServerPassword(serverPassword);

		serverCommand.setExtraEnvironment(Collections.unmodifiableMap(env));

		IConsole aiConsole = activator.getConsole();
		if (aiConsole != null)
		{
			serverCommand.setOutputStream(aiConsole.outputStream());
		}

		// Register both the outer job (this) and the inner command so stopServer()
		// can cancel this job's monitor (preventing spurious retry) AND kill the OS
		// process.
		activator.setServerJob(this);
		activator.setServerCommand(serverCommand);

		activator.logToConsole("Launching server on port " + port + ".");
		startWatchdog(port);

		try {
			serverCommand.runCommand(monitor);
		} catch (IOException | InterruptedException e) {
			if (!monitor.isCanceled()) {
				activator.logToConsole("Server process I/O error: " + e.getMessage());
			}
		}

		// Clear the job registration now that this run is done.
		Activator current = getActivator();
		if (current != null) {
			current.setServerJob(null);
		}

		int exitCode = serverCommand.getExitCode();
		if (isUnexpectedExit(exitCode, monitor.isCanceled())) {
			if (retryCount < MAX_RETRIES) {
				activator.logToConsole("Unexpected exit (code " + exitCode + ") - scheduling retry " + (retryCount + 1)
						+ "/" + MAX_RETRIES + " in 5 s.");
				scheduleRetry(retryCount + 1);
			} else {
				activator.logToConsole("Server exited unexpectedly (code " + exitCode + ") - no more retries.");
			}
		}

		return Status.OK_STATUS;
	}

	// --- seams: everything below that touches singletons, processes, or the scheduler is overridable
	// so run() can be driven in a plain JUnit test ---

	/** @return {@code true} when the ngclient.ui plugin (needed for the npm fallback) is available. */
	boolean hasNgActivator() {
		return com.servoy.eclipse.ngclient.ui.Activator.getInstance() != null;
	}

	/** @return this plugin's activator, or {@code null} when it is not running. */
	Activator getActivator() {
		return Activator.getInstance();
	}

	/** @return the active solution's directory, else the fallback working directory, or {@code null}. */
	String getWorkingDirectory() {
		return OpenCodeUtil.resolveWorkingDirectory();
	}

	/** Creates the command that launches the native opencode executable. */
	IRunNPMCommand createExecutableCommand(File executable, List<String> arguments, File workingDirectory) {
		return new RunExecutableCommand(executable, arguments, workingDirectory);
	}

	/** Creates the {@code npm exec} fallback command used when no native executable was found. */
	IRunNPMCommand createNpmCommand(File dir, List<String> npmArguments) {
		return com.servoy.eclipse.ngclient.ui.Activator.getInstance().createNPMCommand(dir, npmArguments);
	}

	/** Reschedules this job as the next retry attempt. */
	void scheduleRetry(int nextRetryCount) {
		new RunOpencodeCommand(opencodeDir, nextRetryCount, additionalEnvVars).schedule(RETRY_DELAY_MS);
	}

	/** Starts the readiness watchdog (replaced in tests so no HTTP polling thread is started). */
	void startWatchdog(int port) {
		startWatchdogThread(port);
	}

	/**
	 * @return {@code true} when the process ended in a way that deserves a retry: a non-zero exit
	 *         that is neither a cancellation nor caused by the job's own monitor being cancelled
	 */
	static boolean isUnexpectedExit(int exitCode, boolean monitorCanceled) {
		return exitCode != 0 && exitCode != RunNPMCommand.EXIT_CODE_CANCELLED && !monitorCanceled;
	}

	/** The server runs in the project root or fallback working directory when known, otherwise in the install directory. */
	static File chooseWorkingDirectory(String projectPath, File opencodeDir) {
		return (projectPath != null && !projectPath.isEmpty()) ? new File(projectPath) : opencodeDir;
	}

	/**
	 * Builds the environment of the server process: the Servoy XDG overrides, the caller's extra
	 * variables, {@code PWD} (when a working directory is known) and the freshly generated basic-auth password.
	 */
	static Map<String, String> buildServerEnvironment(Map<String, String> additional, String projectPath,
			String serverPassword) {
		Map<String, String> env = new HashMap<>(buildServoyXdgEnv());
		env.putAll(additional);
		if (projectPath != null) {
			env.put("PWD", projectPath);
		}
		env.put("OPENCODE_SERVER_PASSWORD", serverPassword);
		return env;
	}

	/**
	 * Builds XDG environment variable overrides that redirect opencode's config,
	 * data, and state directories to {@code {user.home}/.servoy/}. This keeps the
	 * Servoy-managed opencode instance isolated from any standalone opencode
	 * installation the user may have.
	 * <p>
	 * The override can be suppressed by setting the JVM property
	 * {@code opencode.use.default.xdg=true}, which causes this method to return an
	 * empty map so opencode falls back to its default XDG directories.
	 * </p>
	 *
	 * @return a map of XDG environment variables to inject, or an empty map if the
	 *         escape hatch property is set
	 */
	public static Map<String, String> buildServoyXdgEnv() {
		if (Boolean.getBoolean("opencode.use.default.xdg")) {
			return Map.of();
		}
		String servoyHome = System.getProperty("user.home") + File.separator + ".servoy";
		return Map.of("XDG_CONFIG_HOME", servoyHome, "XDG_DATA_HOME", servoyHome, "XDG_STATE_HOME", servoyHome,
				"XDG_CACHE_HOME", servoyHome);
	}

	/**
	 * Computes the {@code opencode serve} arguments for the given platform.
	 * <p>
	 * On Windows the {@code --stdio} flag is added so that closing the child's
	 * stdin pipe (the "stdin lease") becomes a graceful-shutdown signal: opencode's
	 * scoped server effect ends on stdin EOF, cancelling running turns and stopping
	 * its MCP child process trees. Windows has no real {@code SIGTERM}, so stdin
	 * close is the mechanism there. On POSIX the server is instead ended via a
	 * group {@code SIGTERM}, so {@code --stdio} is <em>not</em> added.
	 * </p>
	 * <p>
	 * {@code --port} and {@code --hostname 127.0.0.1} are kept on both platforms so
	 * the HTTP port is still bound for the readiness watchdog and the BFF servlet.
	 * </p>
	 *
	 * @param port      the TCP port opencode should bind
	 * @param isWindows {@code true} for a Windows launch (adds {@code --stdio})
	 * @return the ordered, immutable serve-argument list
	 */
	static List<String> computeServeArgs(int port, boolean isWindows) {
		if (isWindows) {
			return List.of("serve", "--stdio", "--port", String.valueOf(port), "--hostname", "127.0.0.1");
		}
		return List.of("serve", "--port", String.valueOf(port), "--hostname", "127.0.0.1");
	}

	/**
	 * Polls {@code http://127.0.0.1:<port>/} every 500 ms (up to 120 s). Calls
	 * {@link Activator#serverStarted(int)} on the first successful HTTP response.
	 *
	 * @param port the port opencode was launched on
	 */
	private void startWatchdogThread(int port) {
		Thread watchdog = new Thread(() -> watchForServer(port, WATCHDOG_ATTEMPTS, WATCHDOG_INTERVAL_MS),
				"opencode-watchdog");
		watchdog.setDaemon(true);
		watchdog.start();
	}

	/** 240 attempts x 500 ms = the 120 s the server gets to answer. */
	private static final int WATCHDOG_ATTEMPTS = 240;
	private static final long WATCHDOG_INTERVAL_MS = 500;

	/**
	 * The watchdog loop: polls the server up to {@code maxAttempts} times, {@code intervalMs} apart,
	 * and reports readiness through {@link #onServerReady(int)} on the first HTTP response.
	 * Package-private with injectable timing so it can be tested against a local HTTP server.
	 *
	 * @return {@code true} when the server answered, {@code false} on timeout, interrupt, or when the
	 *         activator is gone or already knows the server is ready
	 */
	boolean watchForServer(int port, int maxAttempts, long intervalMs) {
		for (int i = 0; i < maxAttempts; i++) {
			Activator activator = getActivator();
			if (activator == null || activator.isServerReady())
				return false;
			try {
				Thread.sleep(intervalMs);
				HttpURLConnection conn = (HttpURLConnection) URI.create("http://127.0.0.1:" + port + "/").toURL()
						.openConnection();
				conn.setConnectTimeout(400);
				conn.setReadTimeout(400);
				try {
					if (conn.getResponseCode() > 0) {
						activator = getActivator();
						if (activator != null && !activator.isServerReady()) {
							onServerReady(port);
						}
						return true;
					}
				} finally {
					conn.disconnect();
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return false;
			} catch (IOException ignored) {
				// server not yet ready - keep polling
			}
		}
		ServoyLog.logError(
				"OpenCode: watchdog timed out - server did not respond on port " + port + " within 120 s.", null);
		return false;
	}

	/** Marks the server ready and tells the console (overridden in tests, where there is no OSGi log). */
	void onServerReady(int port) {
		Activator activator = getActivator();
		activator.serverStarted(port);
		activator.logToConsole("Server ready on port " + port + ".");
	}

	/**
	 * Finds the first available TCP port starting at {@code startPort}, scanning
	 * upward up to 100 ports.
	 * <p>
	 * Uses a {@link ServerSocket} bind-test: if the bind succeeds the port is free;
	 * the socket is closed immediately so opencode can use it.
	 * </p>
	 *
	 * @param startPort the preferred port (normally {@link #DEFAULT_PORT})
	 * @return the first free port found, or {@code startPort} as a last resort
	 */
	/**
	 * Resolves the native opencode executable inside the managed install directory.
	 * The opencode CLI is published as a platform-specific native binary under
	 * {@code node_modules/@opencode/cli/bin/}, named {@code opencode.exe} on
	 * Windows and {@code opencode} elsewhere. The first existing candidate is
	 * returned so a future layout tweak (or a fallback to the {@code .bin} shim
	 * directory) does not silently break the launch.
	 *
	 * @param opencodeDir the managed install directory ({@code {state}/opencode})
	 * @return the executable {@link File}, or {@code null} if none was found (the
	 *         caller then falls back to the {@code npm exec} launch)
	 */
	static File resolveOpencodeExecutable(File opencodeDir) {
		if (opencodeDir == null) {
			return null;
		}
		boolean isWindows = System.getProperty("os.name", "").toLowerCase().contains("win");
		String exeName = isWindows ? "opencode.exe" : "opencode";
		File cliBin = new File(opencodeDir, "node_modules/@opencode/cli/bin/" + exeName);
		if (cliBin.isFile()) {
			return cliBin;
		}
		File shimBin = new File(opencodeDir, "node_modules/.bin/" + exeName);
		if (shimBin.isFile()) {
			return shimBin;
		}
		return null;
	}

	static int findFreePort(int startPort) {
		for (int port = startPort; port < startPort + 100; port++) {
			try (ServerSocket ss = new ServerSocket(port)) {
				ss.setReuseAddress(true);
				return port;
			} catch (IOException e) {
				// port occupied, try next
			}
		}
		return startPort;
	}
}
