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

import java.io.IOException;

/**
 * Tiny program that {@link RunExecutableCommandTest} launches in a real child JVM, so
 * {@link RunExecutableCommand} is exercised against a genuine OS process without needing
 * opencode, npm or a shell (a JVM exists on every OS the tests run on).
 * <p>
 * The first argument selects the behaviour: {@code echo N}, {@code exit N}, {@code env},
 * {@code sleep}, {@code stdin} or {@code hang}. The name deliberately does not end in
 * {@code Test}, so surefire does not treat it as a test class.
 * </p>
 */
public final class ChildProcessMain {
	/** Name of the environment variable the {@code env} mode echoes back. */
	public static final String ENV_VAR = "RXC_TEST_VAR";

	private ChildProcessMain() {
	}

	public static void main(String[] args) throws IOException, InterruptedException {
		String mode = args.length > 0 ? args[0] : "echo";
		switch (mode) {
			case "echo" -> {
				int count = args.length > 1 ? Integer.parseInt(args[1]) : 1;
				for (int i = 0; i < count; i++) {
					System.out.println("line-" + i);
				}
			}
			case "exit" -> {
				System.out.println("exiting");
				System.out.flush();
				System.exit(Integer.parseInt(args[1]));
			}
			case "env" -> {
				System.out.println("cwd=" + System.getProperty("user.dir"));
				System.out.println("var=" + System.getenv(ENV_VAR));
			}
			case "sleep" -> {
				System.out.println("started");
				System.out.flush();
				Thread.sleep(60_000);
			}
			case "stdin" -> {
				System.out.println("ready");
				System.out.flush();
				while (System.in.read() != -1) {
					// drain until EOF
				}
				System.out.println("eof");
			}
			case "hang" -> {
				// close the merged output so the parent's read loop ends, but stay alive
				System.out.println("closing-output");
				System.out.flush();
				System.out.close();
				System.err.close();
				Thread.sleep(60_000);
			}
			default -> {
				System.err.println("unknown mode " + mode);
				System.exit(2);
			}
		}
	}
}
