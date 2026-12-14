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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.servoy.eclipse.ngclient.ui.IConsole;
import com.servoy.eclipse.ngclient.ui.IRunNPMCommand;
import com.servoy.eclipse.ngclient.ui.RunNPMCommand;
import com.servoy.eclipse.ngclient.ui.StringOutputStream;
import com.sun.net.httpserver.HttpServer;

/**
 * Drives {@link RunOpencodeCommand#run} and its readiness watchdog without OSGi, a real opencode
 * or a real scheduler: every singleton / process / scheduler access of the job goes through an
 * overridable seam, which this test replaces with fakes.
 */
class RunOpencodeCommandRunTest {
	private static final boolean IS_WINDOWS = System.getProperty("os.name", "").toLowerCase().contains("win");
	private static final String EXE_NAME = IS_WINDOWS ? "opencode.exe" : "opencode";

	@TempDir
	Path tmp;

	/** Activator whose console is a recording fake (the real one needs the Eclipse console plugin). */
	private static final class TestActivator extends Activator {
		final RecordingStream stream = new RecordingStream();

		@Override
		public synchronized IConsole getConsole() {
			return () -> stream;
		}
	}

	private static final class RecordingStream implements StringOutputStream {
		final List<String> writes = new ArrayList<>();

		@Override
		public void write(CharSequence chars) {
			writes.add(chars.toString());
		}

		@Override
		public void close() {
		}

		boolean contains(String text) {
			return writes.stream().anyMatch(w -> w.contains(text));
		}
	}

	/** Fake server command: records what the job configured and returns a canned result. */
	private static final class FakeCommand implements IRunNPMCommand {
		final int exitCode;
		final IOException failure;
		Map<String, String> environment;
		StringOutputStream output;
		boolean ran;

		FakeCommand(int exitCode, IOException failure) {
			this.exitCode = exitCode;
			this.failure = failure;
		}

		@Override
		public void runCommand(IProgressMonitor monitor) throws IOException {
			ran = true;
			if (failure != null) {
				throw failure;
			}
		}

		@Override
		public int getExitCode() {
			return exitCode;
		}

		@Override
		public Process getProcess() {
			return null;
		}

		@Override
		public boolean cancel() {
			return true;
		}

		@Override
		public void setExtraEnvironment(Map<String, String> env) {
			this.environment = env;
		}

		@Override
		public void setOutputStream(StringOutputStream outputStream) {
			this.output = outputStream;
		}

		@Override
		public void setUser(boolean user) {
		}

		@Override
		public void schedule() {
		}

		@Override
		public void join() {
		}
	}

	/** The job under test with every external access replaced. */
	private static class TestJob extends RunOpencodeCommand {
		boolean ngAvailable = true;
		Activator activator;
		String projectPath;
		FakeCommand command = new FakeCommand(0, null);
		File exeCommandFile;
		List<String> exeCommandArgs;
		File exeCommandCwd;
		File npmDir;
		List<String> npmArgs;
		final List<Integer> retries = new ArrayList<>();
		final List<Integer> watchdogs = new ArrayList<>();
		final List<Integer> readyPorts = new ArrayList<>();

		TestJob(File dir, int retryCount, Map<String, String> env) {
			super(dir, retryCount, env);
		}

		@Override
		boolean hasNgActivator() {
			return ngAvailable;
		}

		@Override
		Activator getActivator() {
			return activator;
		}

		@Override
		String getWorkingDirectory() {
			return projectPath;
		}

		@Override
		IRunNPMCommand createExecutableCommand(File executable, List<String> arguments, File workingDirectory) {
			exeCommandFile = executable;
			exeCommandArgs = arguments;
			exeCommandCwd = workingDirectory;
			return command;
		}

		@Override
		IRunNPMCommand createNpmCommand(File dir, List<String> npmArguments) {
			npmDir = dir;
			npmArgs = npmArguments;
			return command;
		}

		@Override
		void scheduleRetry(int nextRetryCount) {
			retries.add(nextRetryCount);
		}

		@Override
		void startWatchdog(int port) {
			watchdogs.add(port);
		}

		@Override
		void onServerReady(int port) {
			readyPorts.add(port);
		}

		IStatus runJob(IProgressMonitor monitor) {
			return run(monitor);
		}
	}

	private TestJob job(File installDir, int retryCount, Map<String, String> env) {
		TestJob job = new TestJob(installDir, retryCount, env);
		job.activator = new TestActivator();
		return job;
	}

	private File installDirWithExecutable() throws IOException {
		File dir = Files.createTempDirectory(tmp, "install").toFile();
		File bin = new File(dir, "node_modules/@opencode/cli/bin");
		assertTrue(bin.mkdirs());
		assertTrue(new File(bin, EXE_NAME).createNewFile());
		return dir;
	}

	private File installDirWithoutExecutable() throws IOException {
		return Files.createTempDirectory(tmp, "install-empty").toFile();
	}

	@Nested
	class Run {
		@Test
		@DisplayName("launches the native executable in the project root with the server environment")
		void launchesExecutable() throws Exception {
			File dir = installDirWithExecutable();
			TestJob job = job(dir, 0, Map.of("EXTRA", "1"));
			job.projectPath = tmp.resolve("project").toString();

			IStatus status = job.runJob(new NullProgressMonitor());

			assertTrue(status.isOK());
			assertTrue(job.command.ran);
			assertEquals(new File(dir, "node_modules/@opencode/cli/bin/" + EXE_NAME), job.exeCommandFile);
			assertEquals(new File(job.projectPath), job.exeCommandCwd);
			assertTrue(job.exeCommandArgs.contains("serve"));
			assertTrue(job.exeCommandArgs.contains("--port"));
			assertEquals(IS_WINDOWS, job.exeCommandArgs.contains("--stdio"));
			assertEquals("1", job.command.environment.get("EXTRA"));
			assertEquals(job.projectPath, job.command.environment.get("PWD"));
			String password = job.command.environment.get("OPENCODE_SERVER_PASSWORD");
			assertNotNull(password);
			assertEquals(password, job.activator.getServerPassword());
			assertEquals(1, job.watchdogs.size());
			assertTrue(job.retries.isEmpty());
		}

		@Test
		@DisplayName("the console receives the launch message and becomes the command's output")
		void consoleWiring() throws Exception {
			TestJob job = job(installDirWithExecutable(), 0, Map.of());

			job.runJob(new NullProgressMonitor());

			TestActivator activator = (TestActivator) job.activator;
			assertSame(activator.stream, job.command.output);
			assertTrue(activator.stream.contains("Launching server on port"), activator.stream.writes.toString());
		}

		@Test
		@DisplayName("without an active project the server runs in the install directory and gets no PWD")
		void noProject() throws Exception {
			File dir = installDirWithExecutable();
			TestJob job = job(dir, 0, Map.of());
			job.projectPath = null;

			job.runJob(new NullProgressMonitor());

			assertEquals(dir, job.exeCommandCwd);
			assertFalse(job.command.environment.containsKey("PWD"));
		}

		@Test
		@DisplayName("without an active solution the server cwd and PWD follow the fallback working directory")
		void fallbackWorkingDirectory() throws Exception {
			File dir = installDirWithExecutable();
			TestJob job = job(dir, 0, Map.of());
			job.projectPath = tmp.resolve("workspace-root").toString();

			job.runJob(new NullProgressMonitor());

			assertEquals(new File(job.projectPath), job.exeCommandCwd);
			assertEquals(job.projectPath, job.command.environment.get("PWD"));
		}

		@Test
		@DisplayName("falls back to npm exec when the native executable cannot be found")
		void npmFallback() throws Exception {
			File dir = installDirWithoutExecutable();
			TestJob job = job(dir, 0, Map.of());

			job.runJob(new NullProgressMonitor());

			assertTrue(job.command.ran);
			assertNull(job.exeCommandFile);
			assertEquals(dir, job.npmDir);
			assertEquals(List.of("exec", "--", "opencode", "serve"), job.npmArgs.subList(0, 4));
			assertTrue(job.npmArgs.contains("--hostname"));
			assertTrue(job.npmArgs.contains("127.0.0.1"));
		}

		@Test
		@DisplayName("no ngclient.ui plugin: the job fails with an ERROR status and starts nothing")
		void noNgActivator() throws Exception {
			TestJob job = job(installDirWithExecutable(), 0, Map.of());
			job.ngAvailable = false;

			IStatus status = job.runJob(new NullProgressMonitor());

			assertEquals(IStatus.ERROR, status.getSeverity());
			assertFalse(job.command.ran);
		}

		@Test
		@DisplayName("no opencode activator: the job fails with an ERROR status and starts nothing")
		void noActivator() throws Exception {
			TestJob job = job(installDirWithExecutable(), 0, Map.of());
			job.activator = null;

			IStatus status = job.runJob(new NullProgressMonitor());

			assertEquals(IStatus.ERROR, status.getSeverity());
			assertFalse(job.command.ran);
		}

		@Test
		@DisplayName("an I/O error of the command is reported on the console and does not escape")
		void commandIoError() throws Exception {
			TestJob job = job(installDirWithExecutable(), 0, Map.of());
			job.command = new FakeCommand(0, new IOException("boom"));

			IStatus status = job.runJob(new NullProgressMonitor());

			assertTrue(status.isOK());
			assertTrue(((TestActivator) job.activator).stream.contains("Server process I/O error: boom"));
		}

		@Test
		@DisplayName("an I/O error after the monitor was cancelled is not reported")
		void commandIoErrorWhenCancelled() throws Exception {
			TestJob job = job(installDirWithExecutable(), 0, Map.of());
			job.command = new FakeCommand(0, new IOException("boom"));
			NullProgressMonitor monitor = new NullProgressMonitor();
			monitor.setCanceled(true);

			job.runJob(monitor);

			assertFalse(((TestActivator) job.activator).stream.contains("I/O error"));
		}
	}

	@Nested
	class Retry {
		@Test
		@DisplayName("an unexpected exit schedules retry number retryCount + 1")
		void unexpectedExitRetries() throws Exception {
			TestJob job = job(installDirWithExecutable(), 1, Map.of());
			job.command = new FakeCommand(3, null);

			job.runJob(new NullProgressMonitor());

			assertEquals(List.of(2), job.retries);
			assertTrue(((TestActivator) job.activator).stream.contains("scheduling retry 2/3"));
		}

		@Test
		@DisplayName("after the maximum number of retries no further retry is scheduled")
		void noMoreRetries() throws Exception {
			TestJob job = job(installDirWithExecutable(), 3, Map.of());
			job.command = new FakeCommand(3, null);

			job.runJob(new NullProgressMonitor());

			assertTrue(job.retries.isEmpty());
			assertTrue(((TestActivator) job.activator).stream.contains("no more retries"));
		}

		@Test
		@DisplayName("a clean exit, a cancelled exit and a cancelled monitor never retry")
		void noRetryCases() throws Exception {
			TestJob clean = job(installDirWithExecutable(), 0, Map.of());
			clean.command = new FakeCommand(0, null);
			clean.runJob(new NullProgressMonitor());
			assertTrue(clean.retries.isEmpty());

			TestJob cancelledExit = job(installDirWithExecutable(), 0, Map.of());
			cancelledExit.command = new FakeCommand(RunNPMCommand.EXIT_CODE_CANCELLED, null);
			cancelledExit.runJob(new NullProgressMonitor());
			assertTrue(cancelledExit.retries.isEmpty());

			TestJob cancelledMonitor = job(installDirWithExecutable(), 0, Map.of());
			cancelledMonitor.command = new FakeCommand(5, null);
			NullProgressMonitor monitor = new NullProgressMonitor();
			monitor.setCanceled(true);
			cancelledMonitor.runJob(monitor);
			assertTrue(cancelledMonitor.retries.isEmpty());
		}

		@Test
		@DisplayName("isUnexpectedExit truth table")
		void isUnexpectedExit() {
			assertFalse(RunOpencodeCommand.isUnexpectedExit(0, false));
			assertFalse(RunOpencodeCommand.isUnexpectedExit(RunNPMCommand.EXIT_CODE_CANCELLED, false));
			assertFalse(RunOpencodeCommand.isUnexpectedExit(1, true));
			assertTrue(RunOpencodeCommand.isUnexpectedExit(1, false));
		}
	}

	@Nested
	class Helpers {
		@Test
		@DisplayName("buildServerEnvironment merges XDG, extra variables, PWD and the password")
		void buildServerEnvironment() {
			Map<String, String> env = RunOpencodeCommand.buildServerEnvironment(Map.of("A", "b"), "/proj", "pw");

			assertEquals("b", env.get("A"));
			assertEquals("/proj", env.get("PWD"));
			assertEquals("pw", env.get("OPENCODE_SERVER_PASSWORD"));
			assertTrue(env.keySet().containsAll(RunOpencodeCommand.buildServoyXdgEnv().keySet()));
		}

		@Test
		@DisplayName("caller variables override the XDG defaults, the password always wins")
		void overrides() {
			Map<String, String> env = RunOpencodeCommand.buildServerEnvironment(
					Map.of("XDG_CONFIG_HOME", "/mine", "OPENCODE_SERVER_PASSWORD", "caller"), null, "generated");

			assertEquals("/mine", env.get("XDG_CONFIG_HOME"));
			assertEquals("generated", env.get("OPENCODE_SERVER_PASSWORD"));
			assertFalse(env.containsKey("PWD"));
		}

		@Test
		@DisplayName("chooseWorkingDirectory prefers a non-empty project path")
		void chooseWorkingDirectory() {
			File install = new File("install");
			assertEquals(new File("/proj"), RunOpencodeCommand.chooseWorkingDirectory("/proj", install));
			assertSame(install, RunOpencodeCommand.chooseWorkingDirectory(null, install));
			assertSame(install, RunOpencodeCommand.chooseWorkingDirectory("", install));
		}
	}

	@Nested
	class Watchdog {
		@Test
		@DisplayName("reports the server ready on the first HTTP answer")
		void serverAnswers() throws Exception {
			HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			server.createContext("/", ex -> {
				ex.sendResponseHeaders(200, -1);
				ex.close();
			});
			server.start();
			try {
				TestJob job = job(tmp.toFile(), 0, Map.of());

				assertTrue(job.watchForServer(server.getAddress().getPort(), 50, 10));
				assertEquals(List.of(server.getAddress().getPort()), job.readyPorts);
			} finally {
				server.stop(0);
			}
		}

		@Test
		@DisplayName("a server that answers with an error status still counts as up")
		void errorStatusStillUp() throws Exception {
			HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			server.createContext("/", ex -> {
				ex.sendResponseHeaders(401, -1);
				ex.close();
			});
			server.start();
			try {
				TestJob job = job(tmp.toFile(), 0, Map.of());

				assertTrue(job.watchForServer(server.getAddress().getPort(), 50, 10));
			} finally {
				server.stop(0);
			}
		}

		@Test
		@DisplayName("gives up after the maximum number of attempts when nothing listens")
		void timesOut() throws Exception {
			int freePort;
			try (java.net.ServerSocket ss = new java.net.ServerSocket(0)) {
				freePort = ss.getLocalPort();
			}
			TestJob job = job(tmp.toFile(), 0, Map.of());
			AtomicInteger errors = new AtomicInteger();

			assertFalse(job.watchForServer(freePort, 3, 5));
			assertTrue(job.readyPorts.isEmpty());
			assertEquals(0, errors.get());
		}

		@Test
		@DisplayName("stops immediately when the activator is gone")
		void noActivator() {
			TestJob job = job(tmp.toFile(), 0, Map.of());
			job.activator = null;

			assertFalse(job.watchForServer(1, 5, 5));
			assertTrue(job.readyPorts.isEmpty());
		}

		@Test
		@DisplayName("an interrupt ends the watchdog and keeps the interrupt flag")
		void interrupted() {
			TestJob job = job(tmp.toFile(), 0, Map.of());
			Thread.currentThread().interrupt();
			try {
				assertFalse(job.watchForServer(1, 5, 5));
				assertTrue(Thread.currentThread().isInterrupted());
			} finally {
				Thread.interrupted(); // clear the flag so it does not leak into other tests
			}
		}
	}
}
