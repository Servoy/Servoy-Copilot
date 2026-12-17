package com.servoy.eclipse.opencode;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ShutdownDiagnosticsTest {
	private static final String PREFIX = "[opencode-shutdown-diag] ";
	private static final long CHILD_PID = 424242L;

	@TempDir
	Path procRoot;

	private final List<String> lines = new ArrayList<>();
	private String previousProperty;

	@BeforeEach
	void setUp() {
		previousProperty = System.getProperty(ShutdownDiagnostics.DEBUG_PROPERTY);
		ShutdownDiagnostics.setSink(lines::add);
		ShutdownDiagnostics.setProcRoot(procRoot);
	}

	@AfterEach
	void tearDown() {
		ShutdownDiagnostics.setSink(null);
		ShutdownDiagnostics.setProcRoot(null);
		if (previousProperty == null) {
			System.clearProperty(ShutdownDiagnostics.DEBUG_PROPERTY);
		} else {
			System.setProperty(ShutdownDiagnostics.DEBUG_PROPERTY, previousProperty);
		}
	}

	private static void enable() {
		System.setProperty(ShutdownDiagnostics.DEBUG_PROPERTY, "true");
	}

	private static void disable() {
		System.clearProperty(ShutdownDiagnostics.DEBUG_PROPERTY);
	}

	/**
	 * Writes a fake /proc/&lt;pid&gt;/{stat,comm}; the comm deliberately may
	 * contain spaces/parens.
	 */
	private void fakeProc(long pid, String comm, long ppid, long pgrp, long sid) throws IOException {
		Path dir = Files.createDirectories(procRoot.resolve(String.valueOf(pid)));
		Files.writeString(dir.resolve("stat"),
				pid + " (" + comm + ") S " + ppid + " " + pgrp + " " + sid + " 0 -1 4194560\n", StandardCharsets.UTF_8);
		Files.writeString(dir.resolve("comm"), comm + "\n", StandardCharsets.UTF_8);
	}

	private String joined() {
		return String.join("\n", lines);
	}

	/** Minimal Process with a fixed pid and descendants. */
	private static class FakeProcess extends Process {
		private final long pid;
		private final boolean alive;
		private final List<ProcessHandle> descendants;

		FakeProcess(long pid, boolean alive, List<ProcessHandle> descendants) {
			this.pid = pid;
			this.alive = alive;
			this.descendants = descendants;
		}

		@Override
		public long pid() {
			return pid;
		}

		@Override
		public boolean isAlive() {
			return alive;
		}

		@Override
		public Stream<ProcessHandle> descendants() {
			return descendants.stream();
		}

		@Override
		public OutputStream getOutputStream() {
			return OutputStream.nullOutputStream();
		}

		@Override
		public InputStream getInputStream() {
			return InputStream.nullInputStream();
		}

		@Override
		public InputStream getErrorStream() {
			return InputStream.nullInputStream();
		}

		@Override
		public int waitFor() {
			return 0;
		}

		@Override
		public int exitValue() {
			return 0;
		}

		@Override
		public void destroy() {
		}
	}

	@Nested
	class Gate {
		@Test
		@DisplayName("enabled() follows the system property")
		void enabledFollowsProperty() {
			disable();
			assertFalse(ShutdownDiagnostics.enabled());
			enable();
			assertTrue(ShutdownDiagnostics.enabled());
		}

		@Test
		@DisplayName("every method is a no-op when disabled")
		void allNoOpWhenDisabled() {
			disable();
			ShutdownDiagnostics.log("x");
			ShutdownDiagnostics.logLaunchTopology(new FakeProcess(1, true, List.of()));
			ShutdownDiagnostics.logShutdownTrigger("why");
			ShutdownDiagnostics.logProcessTreeSnapshot(new FakeProcess(1, true, List.of()));
			ShutdownDiagnostics.logSignal("d", "9", "123");
			ShutdownDiagnostics.logSweep("d", "c", "p");
			assertTrue(lines.isEmpty());
		}

		@Test
		@DisplayName("log prefixes the message when enabled")
		void logPrefixes() {
			enable();
			ShutdownDiagnostics.log("hello");
			assertEquals(List.of(PREFIX + "hello"), lines);
		}

		@Test
		@DisplayName("a failing sink never throws out of log")
		void failingSinkSwallowed() {
			enable();
			ShutdownDiagnostics.setSink(m -> {
				throw new IllegalStateException("boom");
			});
			assertDoesNotThrow(() -> ShutdownDiagnostics.log("hello"));
		}
	}

	@Nested
	class LaunchTopology {
		@Test
		@DisplayName("null child logs nothing")
		void nullChild() {
			enable();
			ShutdownDiagnostics.logLaunchTopology(null);
			assertTrue(lines.isEmpty());
		}

		@Test
		@DisplayName("child in its own group is reported as isolated")
		void isolatedChild() throws IOException {
			enable();
			long jvm = ProcessHandle.current().pid();
			fakeProc(CHILD_PID, "opencode", 1, CHILD_PID, CHILD_PID);
			fakeProc(jvm, "java", 1, 77, 77);
			ShutdownDiagnostics.logLaunchTopology(new FakeProcess(CHILD_PID, true, List.of()));
			String out = joined();
			assertTrue(out.contains("pgid=" + CHILD_PID), out);
			assertTrue(out.contains("comm=opencode"), out);
			assertTrue(out.contains("leadsOwnGroup=true"), out);
			assertTrue(out.contains("sharesJvmGroup=false"), out);
			assertTrue(out.contains("opencode runs in its own group"), out);
		}

		@Test
		@DisplayName("child sharing the JVM group is flagged as dangerous")
		void sharedGroup() throws IOException {
			enable();
			long jvm = ProcessHandle.current().pid();
			fakeProc(CHILD_PID, "opencode", jvm, 77, 77);
			fakeProc(jvm, "java", 1, 77, 77);
			ShutdownDiagnostics.logLaunchTopology(new FakeProcess(CHILD_PID, true, List.of()));
			String out = joined();
			assertTrue(out.contains("sharesJvmGroup=true"), out);
			assertTrue(out.contains("leadsOwnGroup=false"), out);
			assertTrue(out.contains("shares this JVM's group"), out);
		}

		@Test
		@DisplayName("without /proc data the identity lines use '?' and no group analysis is logged")
		void noProcData() {
			enable();
			ShutdownDiagnostics.logLaunchTopology(new FakeProcess(CHILD_PID, true, List.of()));
			String out = joined();
			assertTrue(out.contains("pgid=?"), out);
			assertFalse(out.contains("group analysis"), out);
		}

		@Test
		@DisplayName("a comm containing spaces and parentheses is parsed from the last ')'")
		void trickyComm() throws IOException {
			enable();
			long jvm = ProcessHandle.current().pid();
			fakeProc(CHILD_PID, "my (odd) name", 5, 6, 7);
			fakeProc(jvm, "java", 1, 77, 77);
			ShutdownDiagnostics.logLaunchTopology(new FakeProcess(CHILD_PID, true, List.of()));
			String out = joined();
			assertTrue(out.contains("ppid=5"), out);
			assertTrue(out.contains("pgid=6"), out);
			assertTrue(out.contains("sid=7"), out);
		}

		@Test
		@DisplayName("a malformed stat file yields '?' instead of failing")
		void malformedStat() throws IOException {
			enable();
			Path dir = Files.createDirectories(procRoot.resolve(String.valueOf(CHILD_PID)));
			Files.writeString(dir.resolve("stat"), "garbage without paren", StandardCharsets.UTF_8);
			Path dir2 = Files.createDirectories(procRoot.resolve(String.valueOf(ProcessHandle.current().pid())));
			Files.writeString(dir2.resolve("stat"), "1 (java) S x y z", StandardCharsets.UTF_8);
			ShutdownDiagnostics.logLaunchTopology(new FakeProcess(CHILD_PID, true, List.of()));
			assertTrue(joined().contains("pgid=?"), joined());
		}
	}

	@Nested
	class ShutdownTrigger {
		@Test
		@DisplayName("logs the reason, the thread and a caller stack")
		void logsReasonAndStack() {
			enable();
			ShutdownDiagnostics.logShutdownTrigger("unit-test");
			String out = joined();
			assertTrue(out.contains("SHUTDOWN TRIGGERED: unit-test"), out);
			assertTrue(out.contains("onThread=" + Thread.currentThread().getName()), out);
			assertTrue(out.contains("SHUTDOWN caller stack:"), out);
			assertTrue(out.contains("    at "), out);
		}
	}

	@Nested
	class ProcessTreeSnapshot {
		@Test
		@DisplayName("null root is reported")
		void nullRoot() {
			enable();
			ShutdownDiagnostics.logProcessTreeSnapshot(null);
			assertTrue(joined().contains("root == null"), joined());
		}

		@Test
		@DisplayName("root without descendants")
		void noDescendants() throws IOException {
			enable();
			fakeProc(CHILD_PID, "opencode", 1, 9, 9);
			ShutdownDiagnostics.logProcessTreeSnapshot(new FakeProcess(CHILD_PID, true, List.of()));
			String out = joined();
			assertTrue(out.contains("SNAPSHOT root opencode pid=" + CHILD_PID + " alive=true"), out);
			assertTrue(out.contains("(pgid=9 sid=9 comm=opencode)"), out);
			assertTrue(out.contains("no live descendants"), out);
		}

		@Test
		@DisplayName("each descendant is listed with its pid and executable name, never its arguments")
		void withDescendants() {
			enable();
			ProcessHandle self = ProcessHandle.current();
			ShutdownDiagnostics.logProcessTreeSnapshot(new FakeProcess(CHILD_PID, false, List.of(self)));
			String out = joined();
			assertTrue(out.contains("alive=false"), out);
			assertTrue(out.contains("descendant pid=" + self.pid()), out);
			String exe = ShutdownDiagnostics.executableName(self);
			assertTrue(exe != null && exe.startsWith("java"), "the test JVM's executable name: " + exe);
			assertTrue(out.contains("exe=" + exe), out);
			assertFalse(out.contains("cmd="), out);
			// the test JVM always has a classpath argument; it must not reach the log
			for (String arg : self.info().arguments().orElse(new String[0])) {
				if (arg.length() > 8) {
					assertFalse(out.contains(arg), "argument leaked into the log: " + arg);
				}
			}
		}

		@Test
		@DisplayName("a failing process never throws")
		void failingProcess() {
			enable();
			Process broken = new FakeProcess(CHILD_PID, true, List.of()) {
				@Override
				public Stream<ProcessHandle> descendants() {
					throw new IllegalStateException("boom");
				}
			};
			assertDoesNotThrow(() -> ShutdownDiagnostics.logProcessTreeSnapshot(broken));
		}
	}

	@Nested
	class Signals {
		@Test
		@DisplayName("a single pid is described with its /proc identity")
		void singleProcess() throws IOException {
			enable();
			fakeProc(CHILD_PID, "node", 1, 5, 6);
			ShutdownDiagnostics.logSignal("kill node", "9", String.valueOf(CHILD_PID));
			String out = joined();
			assertTrue(out.contains("SIGNAL kill node: kill -9 " + CHILD_PID), out);
			assertTrue(out.contains("[single process]"), out);
			assertTrue(out.contains("(pgid=5 sid=6 comm=node)"), out);
		}

		@Test
		@DisplayName("a negative target is a whole process group")
		void wholeGroup() throws IOException {
			enable();
			fakeProc(CHILD_PID, "node", 1, 5, 6);
			ShutdownDiagnostics.logSignal("group kill", "TERM", "-" + CHILD_PID);
			String out = joined();
			assertTrue(out.contains("[WHOLE PROCESS GROUP]"), out);
			assertTrue(out.contains("comm=node"), out);
		}

		@Test
		@DisplayName("a non-numeric target is logged without resolving")
		void nonNumericTarget() {
			enable();
			ShutdownDiagnostics.logSignal("sweep", "9", "marker-xyz");
			String out = joined();
			assertTrue(out.contains("kill -9 marker-xyz"), out);
			assertFalse(out.contains("pgid="), out);
		}

		@Test
		@DisplayName("a null target does not throw")
		void nullTarget() {
			enable();
			assertDoesNotThrow(() -> ShutdownDiagnostics.logSignal("d", "9", null));
			assertTrue(joined().contains("[single process]"), joined());
		}

		@Test
		@DisplayName("a sweep logs its command and pattern")
		void sweep() {
			enable();
			ShutdownDiagnostics.logSweep("orphan sweep", "pkill -9 -f", "marker");
			assertEquals(List.of(PREFIX + "SWEEP orphan sweep: pkill -9 -f matching 'marker'"), lines);
		}
	}
}
