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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.servoy.eclipse.ngclient.ui.StringOutputStream;

/**
 * Tests {@link RunExecutableCommand} against real, short-lived child JVMs running
 * {@link ChildProcessMain}. A JVM is the one executable that exists on every OS the tests run on,
 * so no opencode, npm or shell is needed. The POSIX-only pieces ({@code setsid}, {@code /proc}) are
 * covered through the {@code buildLaunchCommand} / {@code setProcRoot} seams instead of a real launch.
 */
class RunExecutableCommandTest {
	private static final int CANCELLED = RunExecutableCommand.RunNPMCommandExit.CANCELLED;
	private static final long WAIT_MS = 30_000;

	@TempDir
	Path tempDir;

	private final RecordingConsole console = new RecordingConsole();
	private final AtomicReference<Throwable> lastFailure = new AtomicReference<>();
	private final List<Thread> threads = new ArrayList<>();
	private final List<RunExecutableCommand> started = new ArrayList<>();

	@AfterEach
	void tearDown() {
		RunExecutableCommand.setProcRoot(null);
		// never leave a child JVM behind, whatever the test did
		for (RunExecutableCommand cmd : started) {
			cmd.cancel();
		}
		for (Thread t : threads) {
			t.interrupt();
		}
	}

	private static File javaExecutable() {
		boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
		return new File(System.getProperty("java.home"), "bin/java" + (windows ? ".exe" : ""));
	}

	private static String childClassPath() {
		try {
			return Path.of(ChildProcessMain.class.getProtectionDomain().getCodeSource().getLocation().toURI())
					.toString();
		} catch (java.net.URISyntaxException e) {
			throw new AssertionError("cannot locate ChildProcessMain", e);
		}
	}

	private RunExecutableCommand command(File workingDirectory, String... childArgs) {
		// ChildProcessMain has no dependencies, so the child only needs the location of its own class.
		// (The full java.class.path is far too long for CreateProcess on Windows under the PDE runner.)
		List<String> args = new ArrayList<>(List.of("-cp", childClassPath(), ChildProcessMain.class.getName()));
		args.addAll(List.of(childArgs));
		RunExecutableCommand cmd = new RunExecutableCommand(javaExecutable(), args, workingDirectory);
		// deterministic launch on every OS and however the test JVM was started (see setUseSetsid)
		cmd.setUseSetsid(false);
		cmd.setOutputStream(console);
		started.add(cmd);
		return cmd;
	}

	/** Runs the command on its own thread (like the server Job does) and returns the thread. */
	private Thread runAsync(RunExecutableCommand cmd, AtomicReference<Throwable> failure) {
		Thread t = new Thread(() -> {
			try {
				cmd.runCommand(new NullProgressMonitor());
			} catch (IOException | InterruptedException | RuntimeException e) {
				failure.set(e);
				lastFailure.set(e);
			}
		}, "test-run-executable");
		t.setDaemon(true);
		threads.add(t);
		t.start();
		return t;
	}

	private void await(BooleanSupplier condition, String what) throws InterruptedException {
		long deadline = System.currentTimeMillis() + WAIT_MS;
		while (!condition.getAsBoolean()) {
			if (System.currentTimeMillis() > deadline) {
				throw new AssertionError("timed out waiting for: " + what + " | console=" + console.all()
						+ " | runFailure=" + lastFailure.get());
			}
			Thread.sleep(25);
		}
	}

	private static void joinOrFail(Thread t) throws InterruptedException {
		t.join(WAIT_MS);
		assertFalse(t.isAlive(), "runCommand did not return in time");
	}

	/** Records everything written to the console. */
	private static final class RecordingConsole implements StringOutputStream {
		final List<String> writes = new CopyOnWriteArrayList<>();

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

		String all() {
			return String.join("", writes);
		}
	}

	@Nested
	class RunCommand {
		@Test
		@DisplayName("streams the child's output to the console and reports exit code 0")
		void streamsOutput() throws Exception {
			RunExecutableCommand cmd = command(null, "echo", "3");
			cmd.runCommand(new NullProgressMonitor());

			assertEquals(0, cmd.getExitCode());
			assertTrue(console.contains("line-0"), console.all());
			assertTrue(console.contains("line-1"), console.all());
			assertTrue(console.contains("line-2"), console.all());
			assertTrue(console.contains("Launching opencode"), console.all());
			assertTrue(console.contains("In dir: <inherited>"), console.all());
			assertTrue(console.contains("opencode exited with code 0"), console.all());
			assertNotNull(cmd.getProcess());
		}

		@Test
		@DisplayName("reports a non-zero exit code of the child")
		void reportsExitCode() throws Exception {
			RunExecutableCommand cmd = command(null, "exit", "7");
			cmd.runCommand(new NullProgressMonitor());

			assertEquals(7, cmd.getExitCode());
			assertTrue(console.contains("opencode exited with code 7"), console.all());
		}

		@Test
		@DisplayName("applies the working directory and the extra environment")
		void appliesCwdAndEnvironment() throws Exception {
			RunExecutableCommand cmd = command(tempDir.toFile(), "env");
			cmd.setExtraEnvironment(Map.of(ChildProcessMain.ENV_VAR, "hello-env"));
			cmd.runCommand(new NullProgressMonitor());

			assertEquals(0, cmd.getExitCode());
			assertTrue(console.contains("var=hello-env"), console.all());
			// compare real paths: the temp dir may sit behind a link (macOS /var -> /private/var)
			String cwdLine = console.writes.stream().filter(w -> w.startsWith("cwd=")).findFirst().orElseThrow();
			assertEquals(tempDir.toRealPath(), Path.of(cwdLine.substring(4).trim()).toRealPath());
			assertTrue(console.contains("In dir: " + tempDir.toFile().getAbsolutePath()), console.all());
		}

		@Test
		@DisplayName("setExtraEnvironment(null) clears the environment instead of failing")
		void nullEnvironment() throws Exception {
			RunExecutableCommand cmd = command(null, "env");
			cmd.setExtraEnvironment(Map.of(ChildProcessMain.ENV_VAR, "x"));
			cmd.setExtraEnvironment(null);
			cmd.runCommand(new NullProgressMonitor());

			assertTrue(console.contains("var=null"), console.all());
		}

		@Test
		@DisplayName("an already cancelled monitor reports CANCELLED and starts no process")
		void cancelledMonitor() throws Exception {
			RunExecutableCommand cmd = command(null, "echo", "1");
			IProgressMonitor monitor = new NullProgressMonitor();
			monitor.setCanceled(true);
			cmd.runCommand(monitor);

			assertEquals(CANCELLED, cmd.getExitCode());
			assertNull(cmd.getProcess());
		}

		@Test
		@DisplayName("works without a console")
		void withoutConsole() throws Exception {
			RunExecutableCommand cmd = command(null, "echo", "1");
			cmd.setOutputStream(null);
			cmd.runCommand(new NullProgressMonitor());

			assertEquals(0, cmd.getExitCode());
		}

		@Test
		@DisplayName("a missing executable surfaces as an IOException")
		void missingExecutable() {
			RunExecutableCommand cmd = new RunExecutableCommand(new File(tempDir.toFile(), "does-not-exist"),
					List.of(), null);
			cmd.setUseSetsid(false); // with setsid the failure would surface as an exit code, not an IOException
			assertThrows(IOException.class, () -> cmd.runCommand(new NullProgressMonitor()));
		}

		@Test
		@DisplayName("a failing console write never breaks the run")
		void failingConsole() throws Exception {
			RunExecutableCommand cmd = command(null, "echo", "2");
			cmd.setOutputStream(new StringOutputStream() {
				@Override
				public void write(CharSequence chars) throws IOException {
					throw new IOException("console gone");
				}

				@Override
				public void close() {
				}
			});
			cmd.runCommand(new NullProgressMonitor());

			assertEquals(0, cmd.getExitCode());
		}
	}

	@Nested
	class Shutdown {
		@Test
		@DisplayName("cancel() kills a running child and makes runCommand return CANCELLED")
		void cancelKillsChild() throws Exception {
			RunExecutableCommand cmd = command(null, "sleep");
			AtomicReference<Throwable> failure = new AtomicReference<>();
			Thread t = runAsync(cmd, failure);
			await(() -> console.contains("started"), "child started");

			assertTrue(cmd.cancel());
			joinOrFail(t);

			assertNull(failure.get());
			assertEquals(CANCELLED, cmd.getExitCode());
			assertFalse(cmd.getProcess().isAlive());
		}

		@Test
		@DisplayName("markCancelled() alone kills nothing but turns the exit into CANCELLED")
		void markCancelledDoesNotKill() throws Exception {
			RunExecutableCommand cmd = command(null, "sleep");
			AtomicReference<Throwable> failure = new AtomicReference<>();
			Thread t = runAsync(cmd, failure);
			await(() -> console.contains("started"), "child started");

			cmd.markCancelled();
			assertTrue(cmd.getProcess().isAlive(), "markCancelled must not kill the process");

			// the caller (Activator.stopServer) does the kill; simulate it
			cmd.getProcess().destroyForcibly();
			joinOrFail(t);

			assertNull(failure.get());
			assertEquals(CANCELLED, cmd.getExitCode());
		}

		@Test
		@DisplayName("cancel() before any launch is a harmless no-op that still reports true")
		void cancelWithoutProcess() {
			RunExecutableCommand cmd = new RunExecutableCommand(javaExecutable(), List.of(), null);
			assertTrue(cmd.cancel());
			assertNull(cmd.getProcess());
		}

		@Test
		@DisplayName("terminateGracefully() ends a running child without being cancelled")
		void terminateGracefully() throws Exception {
			RunExecutableCommand cmd = command(null, "sleep");
			AtomicReference<Throwable> failure = new AtomicReference<>();
			Thread t = runAsync(cmd, failure);
			await(() -> console.contains("started"), "child started");

			assertTrue(cmd.terminateGracefully());
			joinOrFail(t);

			assertNull(failure.get());
			assertFalse(cmd.getProcess().isAlive());
			assertTrue(cmd.getExitCode() != 0 && cmd.getExitCode() != CANCELLED,
					"an externally terminated child is an unexpected exit, not a cancellation: " + cmd.getExitCode());
		}

		@Test
		@DisplayName("terminateGracefully() without a process returns false")
		void terminateWithoutProcess() {
			assertFalse(new RunExecutableCommand(javaExecutable(), List.of(), null).terminateGracefully());
		}

		@Test
		@DisplayName("closeStdinLease() gives the child its stdin EOF so it exits by itself")
		void closeStdinLeaseEndsChild() throws Exception {
			RunExecutableCommand cmd = command(null, "stdin");
			AtomicReference<Throwable> failure = new AtomicReference<>();
			Thread t = runAsync(cmd, failure);
			await(() -> console.contains("ready"), "child ready");

			cmd.closeStdinLease();
			cmd.closeStdinLease(); // idempotent
			joinOrFail(t);

			assertNull(failure.get());
			assertEquals(0, cmd.getExitCode());
			assertTrue(console.contains("eof"), console.all());
		}

		@Test
		@DisplayName("a child that outlives its closed output is force-killed after the bounded wait")
		void boundedWaitForceKills() throws Exception {
			RunExecutableCommand cmd = command(null, "hang");
			cmd.setProcessExitWaitMs(300);
			AtomicReference<Throwable> failure = new AtomicReference<>();
			Thread t = runAsync(cmd, failure);

			joinOrFail(t);

			assertNull(failure.get());
			assertFalse(cmd.getProcess().isAlive(), "the surviving child must have been force-killed");
			assertTrue(console.contains("closing-output"), console.all());
		}
	}

	@Nested
	class LaunchCommand {
		@Test
		@DisplayName("without setsid the command is the executable and its arguments")
		void plain() {
			File exe = new File(tempDir.toFile(), "opencode");
			assertEquals(List.of(exe.getAbsolutePath(), "serve", "--port", "4096"),
					RunExecutableCommand.buildLaunchCommand(exe, List.of("serve", "--port", "4096"), false));
		}

		@Test
		@DisplayName("with setsid the executable is prefixed by setsid")
		void withSetsid() {
			File exe = new File(tempDir.toFile(), "opencode");
			assertEquals(List.of("setsid", exe.getAbsolutePath(), "serve"),
					RunExecutableCommand.buildLaunchCommand(exe, List.of("serve"), true));
		}
	}

	@Nested
	class GroupLeaderVerification {
		private void fakeStat(long pid, long pgrp) throws IOException {
			Path dir = Files.createDirectories(tempDir.resolve(String.valueOf(pid)));
			Files.writeString(dir.resolve("stat"), pid + " (opencode) S 1 " + pgrp + " " + pgrp + " 0 -1\n",
					StandardCharsets.UTF_8);
		}

		private final long ownPid = ProcessHandle.current().pid();

		@Test
		@DisplayName("a child that leads its own group, different from the JVM's, is safe")
		void ownGroupLeader() throws IOException {
			RunExecutableCommand.setProcRoot(tempDir);
			fakeStat(555_001L, 555_001L);
			fakeStat(ownPid, 1L);
			assertTrue(RunExecutableCommand.isSafeOwnGroupLeader(555_001L));
		}

		@Test
		@DisplayName("a child that did not become a group leader is unsafe")
		void notGroupLeader() throws IOException {
			RunExecutableCommand.setProcRoot(tempDir);
			fakeStat(555_002L, 42L);
			fakeStat(ownPid, 1L);
			assertFalse(RunExecutableCommand.isSafeOwnGroupLeader(555_002L));
		}

		@Test
		@DisplayName("a child in the JVM's own group is unsafe")
		void sharesJvmGroup() throws IOException {
			RunExecutableCommand.setProcRoot(tempDir);
			fakeStat(555_003L, 555_003L);
			fakeStat(ownPid, 555_003L);
			assertFalse(RunExecutableCommand.isSafeOwnGroupLeader(555_003L));
		}

		@Test
		@DisplayName("an unreadable /proc entry is unsafe")
		void unreadable() {
			RunExecutableCommand.setProcRoot(tempDir);
			assertFalse(RunExecutableCommand.isSafeOwnGroupLeader(555_004L));
		}

		@Test
		@DisplayName("when the JVM's own group cannot be read, a real group leader is still accepted")
		void ownGroupUnknown() throws IOException {
			RunExecutableCommand.setProcRoot(tempDir);
			fakeStat(555_005L, 555_005L);
			assertTrue(RunExecutableCommand.isSafeOwnGroupLeader(555_005L));
		}
	}

	@Nested
	class JobInterfaceMembers {
		@Test
		@DisplayName("schedule() is unsupported, setUser() and join() are no-ops")
		void jobMembers() {
			RunExecutableCommand cmd = new RunExecutableCommand(javaExecutable(), List.of(), null);
			assertThrows(UnsupportedOperationException.class, cmd::schedule);
			cmd.setUser(true);
			cmd.join();
			assertEquals(-1, cmd.getExitCode());
		}
	}
}
