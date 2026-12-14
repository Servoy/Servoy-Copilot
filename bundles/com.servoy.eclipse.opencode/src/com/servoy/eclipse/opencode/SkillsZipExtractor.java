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
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.osgi.framework.Version;

import com.servoy.j2db.ClientVersion;
import com.servoy.j2db.persistence.IServer;
import com.servoy.j2db.persistence.IServerInternal;
import com.servoy.j2db.server.shared.ApplicationServerRegistry;
import com.servoy.j2db.util.ITransactionConnection;

/**
 * Extracts a skills zip into the user's opencode config directory and updates
 * the {@code AGENTS.MD} file in the active project root.
 * <p>
 * The zip source is read from the system property
 * {@value #SKILLS_ZIP_PROPERTY}. The value may be an HTTP/HTTPS URL or a local
 * file path. When the property is absent or the file does not exist the feature
 * is silently skipped.
 * </p>
 * <p>
 * All methods are package-private static so they can be exercised from
 * {@code com.servoy.eclipse.opencode.tests} without an OSGi runtime.
 * </p>
 *
 * @author jcompagner
 * @since 2026.06
 */
public class SkillsZipExtractor {

	/**
	 * System property name that carries the URL or absolute path to the skills zip.
	 */
	public static final String SKILLS_ZIP_PROPERTY = "SERVOY_SKILLS_ZIP"; //$NON-NLS-1$

	/**
	 * System property to control whether skills are overwritten on startup. When
	 * set to "false" (case-insensitive), skills extraction is skipped.
	 */
	public static final String SKILL_OVERWRITE_PROPERTY = "SERVOY_SKILL_OVERWRITE"; //$NON-NLS-1$

	/** Hardcoded PostgreSQL version embedded in the AGENTS.MD YAML block. */
	public static final String POSTGRES_VERSION = "17.6"; //$NON-NLS-1$

	private static final String AGENTS_MD = "AGENTS.MD"; //$NON-NLS-1$
	private static final String OPENCODE_JSON = "opencode.json"; //$NON-NLS-1$

	/**
	 * Name of the internal manifest file written into the config dir. It records
	 * the zip-owned top-level skill directory names so they can be cleaned up later
	 * (lifecycle tidiness). Dot-prefixed so it is clearly internal and not mistaken
	 * for shipped content.
	 */
	public static final String SKILLS_MANIFEST = ".servoy-skills-manifest"; //$NON-NLS-1$

	/**
	 * Returns {@code true} if skills extraction should be skipped based on the
	 * {@value #SKILL_OVERWRITE_PROPERTY} system property. Extraction is skipped
	 * only when the property is explicitly set to {@code "false"}
	 * (case-insensitive).
	 */
	public static boolean shouldSkipExtraction() {
		return "false".equalsIgnoreCase(System.getProperty(SKILL_OVERWRITE_PROPERTY));
	}

	/**
	 * Updates {@code AGENTS.MD} in the given project root from the skills zip.
	 * Quietly does nothing when extraction is disabled or no zip source exists.
	 */
	static void updateAgentsMdForProject(Path projectRoot) {
		if (shouldSkipExtraction()) {
			com.servoy.eclipse.model.util.ServoyLog
					.logInfo("SkillsZipExtractor: SERVOY_SKILL_OVERWRITE=false, AGENTS.MD skipped."); //$NON-NLS-1$
			return;
		}
		String source = getSkillsZipSource();
		if (source == null) {
			com.servoy.eclipse.model.util.ServoyLog
					.logInfo("SkillsZipExtractor: no skills zip source, AGENTS.MD skipped."); //$NON-NLS-1$
			return;
		}
		byte[] zipBytes;
		try (InputStream is = openZipStream(source)) {
			zipBytes = is.readAllBytes();
		} catch (IOException e) {
			com.servoy.eclipse.model.util.ServoyLog.logError("SkillsZipExtractor: failed to open skills zip", e); //$NON-NLS-1$
			return;
		}
		updateAgentsMdForProject(zipBytes, projectRoot);
	}

	/**
	 * Writes or updates {@code AGENTS.MD} in the project root from already loaded
	 * zip bytes, logging (not throwing) on failure.
	 */
	static void updateAgentsMdForProject(byte[] zipBytes, Path projectRoot) {
		try {
			writeOrUpdateAgentsMd(new java.io.ByteArrayInputStream(zipBytes), projectRoot);
		} catch (IOException e) {
			com.servoy.eclipse.model.util.ServoyLog.logError("SkillsZipExtractor: failed to write AGENTS.MD", e); //$NON-NLS-1$
		}
	}

	/**
	 * Returns the skills zip source (HTTP URL or file path) from the system
	 * property, or {@code null} if the property is absent or the file does not
	 * exist.
	 * <p>
	 * For HTTP/HTTPS URLs the value is returned as-is. For file paths, existence is
	 * verified before returning.
	 * </p>
	 */
	public static String getSkillsZipSource() {
		String prop = System.getProperty(SKILLS_ZIP_PROPERTY);
		if (prop == null || prop.isBlank())
			return null;
		if (prop.startsWith("http://") || prop.startsWith("https://")) { //$NON-NLS-1$ //$NON-NLS-2$
			Version version = Activator.getInstance().getBundle().getVersion();
			return prop + "&plugin_version=" + version.getMajor() + "." + version.getMinor() + "." + version.getMicro();
		}
		return Files.exists(Paths.get(prop)) ? prop : null;
	}

	/**
	 * Opens an {@link InputStream} from the given source, which may be an
	 * HTTP/HTTPS URL or a local file path.
	 *
	 * @param source HTTP/HTTPS URL or absolute file path
	 * @return an open {@link InputStream} -- caller must close it
	 * @throws IOException on network or file-system failure
	 */
	public static InputStream openZipStream(String source) throws IOException {
		if (source.startsWith("http://") || source.startsWith("https://")) { //$NON-NLS-1$ //$NON-NLS-2$
			return new URL(source).openStream();
		}
		return Files.newInputStream(Paths.get(source));
	}

	/**
	 * Extracts the zip into the opencode config directory. All top-level
	 * directories found in the zip are recursively deleted before their entries are
	 * extracted, ensuring the zip is authoritative. Directories not present in the
	 * zip (e.g. {@code sessions/}) are left untouched.
	 * <ul>
	 * <li>{@code opencode.json} -- written into {@code configDir} as-is</li>
	 * <li>{@code AGENTS.MD} -- skipped (handled by
	 * {@link #writeOrUpdateAgentsMd})</li>
	 * <li>All other entries -- extracted relative to {@code configDir}</li>
	 * </ul>
	 * <p>
	 * Takes ownership of {@code zipStream} and closes it.
	 * </p>
	 *
	 * @param zipStream input stream over the zip bytes
	 * @param configDir target directory (e.g. {@code ~/.servoy/opencode/})
	 * @return {@code true} if {@code opencode.json} was written from the zip
	 *         (caller should skip {@link ProviderConfigWriter})
	 * @throws IOException on read/write failure
	 */
	public static boolean extractToConfigDir(InputStream zipStream, Path configDir) throws IOException {
		Files.createDirectories(configDir);

		Set<String> cleanedDirs = new HashSet<>();
		boolean wroteOpencodeJson = false;

		try (ZipInputStream zis = new ZipInputStream(zipStream)) {
			ZipEntry entry;
			while ((entry = zis.getNextEntry()) != null) {
				String name = entry.getName();

				if (entry.isDirectory())
					continue;

				if (AGENTS_MD.equalsIgnoreCase(name))
					continue;

				if (OPENCODE_JSON.equalsIgnoreCase(name)) {
					Files.write(configDir.resolve(OPENCODE_JSON), zis.readAllBytes());
					wroteOpencodeJson = true;
				} else {
					Path relative = Paths.get(name);
					if (relative.getNameCount() > 1) {
						String topDir = relative.getName(0).toString();
						if (cleanedDirs.add(topDir)) {
							deleteRecursivelyQuietly(configDir.resolve(topDir));
						}
					}
					Path target = configDir.resolve(relative);
					Files.createDirectories(target.getParent());
					Files.write(target, zis.readAllBytes());
				}
			}
		}

		// Record the zip-owned top-level skill directory names so they can be cleaned
		// up on IDE exit / next start (lifecycle tidiness). opencode.json is not
		// recorded: it is kept on cleanup regardless of origin.
		writeManifest(configDir, cleanedDirs);

		return wroteOpencodeJson;
	}

	/**
	 * Records the zip-owned top-level directory names into
	 * {@code configDir/}{@value #SKILLS_MANIFEST}, one name per line (UTF-8),
	 * overwriting any previous manifest. An empty set still writes an (empty)
	 * manifest so a later cleanup no-ops cleanly. Non-fatal: a write failure is
	 * swallowed (lifecycle tidiness, never a reason to fail extraction).
	 *
	 * @param configDir the config directory (e.g. {@code ~/.servoy/opencode/})
	 * @param skillDirs the zip's top-level skill directory names
	 */
	public static void writeManifest(Path configDir, Set<String> skillDirs) {
		try {
			Files.createDirectories(configDir);
			StringBuilder sb = new StringBuilder();
			for (String name : skillDirs) {
				sb.append(name).append('\n');
			}
			Files.writeString(configDir.resolve(SKILLS_MANIFEST), sb.toString(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			// non-fatal: lifecycle tidiness only
		}
	}

	/**
	 * Reads {@code configDir/}{@value #SKILLS_MANIFEST} and recursively deletes
	 * each listed top-level entry (a directory is removed with the same
	 * reverse-ordered {@code Files.walk} + {@code Files.delete} style as
	 * {@link #extractToConfigDir}). Everything in {@code configDir} not listed in
	 * the manifest is left untouched. No manifest -&gt; no-op (quiet return).
	 * Per-entry and overall non-fatal: an already-missing entry or a delete failure
	 * is swallowed and cleanup continues. After cleaning the listed entries, the
	 * manifest file itself is deleted so a stale manifest does not linger.
	 *
	 * @param configDir the config directory (e.g. {@code ~/.servoy/opencode/})
	 */
	public static void cleanupZipOwnedEntries(Path configDir) {
		try {
			Path manifest = configDir.resolve(SKILLS_MANIFEST);
			if (!Files.exists(manifest)) {
				return;
			}
			List<String> lines = Files.readAllLines(manifest, StandardCharsets.UTF_8);
			for (String line : lines) {
				String name = line.trim();
				if (name.isEmpty()) {
					continue;
				}
				deleteRecursivelyQuietly(configDir.resolve(name));
			}
			try {
				Files.delete(manifest);
			} catch (IOException e) {
				// non-fatal
			}
		} catch (Exception e) {
			// non-fatal: lifecycle tidiness only, never throw out of cleanup
		}
	}

	/**
	 * Recursively deletes {@code path} (a file or directory tree) using a
	 * reverse-ordered {@link Files#walk} so children are removed before their
	 * parents. A missing path is a no-op; per-path delete failures are swallowed
	 * (non-fatal). Shared by {@link #extractToConfigDir} and
	 * {@link #cleanupZipOwnedEntries} so directory removal behaves identically.
	 */
	private static void deleteRecursivelyQuietly(Path path) {
		if (!Files.exists(path)) {
			return;
		}
		try (var stream = Files.walk(path)) {
			stream.sorted(Comparator.reverseOrder()).forEach(p -> {
				try {
					Files.delete(p);
				} catch (IOException e) {
					// non-fatal
				}
			});
		} catch (IOException e) {
			// non-fatal
		}
	}

	/**
	 * Writes {@code AGENTS.MD} to {@code projectRoot}:
	 * <ul>
	 * <li>If absent: create from zip content as-is.</li>
	 * <li>If present: update only the YAML block fields ({@code servoy_version},
	 * {@code postgres_version}, {@code databases.active}).</li>
	 * </ul>
	 * <p>
	 * Takes ownership of {@code zipStream} and closes it.
	 * </p>
	 *
	 * @param zipStream   input stream over the zip bytes
	 * @param projectRoot project / git-root directory
	 * @throws IOException on read/write failure
	 */
	public static void writeOrUpdateAgentsMd(InputStream zipStream, Path projectRoot) throws IOException {
		String servoyVersion = ClientVersion.getMajorVersion() + "." + //$NON-NLS-1$
				String.format("%02d", ClientVersion.getMiddleVersion()); //$NON-NLS-1$
		String postgresVersion = getPostgresVersion();
		List<String> databases = getDatabaseNames();

		Path agentsMd = projectRoot.resolve(AGENTS_MD);

		if (!Files.exists(agentsMd)) {
			// Create from zip content as-is
			String content = readZipEntry(zipStream, AGENTS_MD);
			if (content != null) {
				Files.writeString(agentsMd, content, StandardCharsets.UTF_8);
			}
			// Whether we wrote it or not, now update the YAML block
			if (Files.exists(agentsMd)) {
				String existing = Files.readString(agentsMd, StandardCharsets.UTF_8);
				String updated = updateAgentsYaml(existing, servoyVersion, postgresVersion, databases);
				if (!updated.equals(existing)) {
					Files.writeString(agentsMd, updated, StandardCharsets.UTF_8);
				}
			}
		} else {
			// Update only the YAML block fields (zip stream not needed)
			try {
				zipStream.close();
			} catch (IOException e) {
				// ignore close failure
			}
			String existing = Files.readString(agentsMd, StandardCharsets.UTF_8);
			String updated = updateAgentsYaml(existing, servoyVersion, postgresVersion, databases);
			if (!updated.equals(existing)) {
				Files.writeString(agentsMd, updated, StandardCharsets.UTF_8);
			}
		}
	}

	/**
	 * Updates the YAML block inside an existing AGENTS.MD string. Fields updated:
	 * {@code servoy_version}, {@code postgres_version}, {@code databases.active}.
	 * Everything else is left unchanged. If a field is missing it is not inserted.
	 * <p>
	 * Package-private for testing.
	 * </p>
	 *
	 * @param content         the full file content
	 * @param servoyVersion   e.g. {@code "2026.06"}
	 * @param postgresVersion e.g. {@code "17.6"}
	 * @param databases       list of enabled server names
	 * @return updated content
	 */
	public static String updateAgentsYaml(String content, String servoyVersion, String postgresVersion,
			List<String> databases) {
		String result = content;

		result = replaceYamlScalar(result, "servoy_version", "\"" + servoyVersion + "\""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		result = replaceYamlScalar(result, "postgres_version", "\"" + postgresVersion + "\""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		result = replaceActiveDatabases(result, databases);

		return result;
	}

	/**
	 * Reads a named entry from the zip stream, or returns {@code null} if the entry
	 * is absent.
	 * <p>
	 * Takes ownership of {@code zipStream} and closes it.
	 * </p>
	 *
	 * @param zipStream input stream over the zip bytes
	 * @param entryName entry name exactly as it appears in the zip
	 * @return UTF-8 decoded content, or {@code null} if not found
	 * @throws IOException on read failure
	 */
	public static String readZipEntry(InputStream zipStream, String entryName) throws IOException {
		try (ZipInputStream zis = new ZipInputStream(zipStream)) {
			ZipEntry entry;
			while ((entry = zis.getNextEntry()) != null) {
				if (entryName.equalsIgnoreCase(entry.getName())) {
					return new String(zis.readAllBytes(), StandardCharsets.UTF_8);
				}
			}
		}
		return null;
	}

	// -------------------------------------------------------------------------
	// Private helpers
	// -------------------------------------------------------------------------

	/**
	 * Queries the first enabled PostgreSQL server in the Servoy server registry and
	 * returns its version as {@code "major.minor"} (e.g. {@code "17.6"}). Falls
	 * back to {@link #POSTGRES_VERSION} when no PostgreSQL server is available or
	 * reachable.
	 */
	public static String getPostgresVersion() {
		try {
			if (!ApplicationServerRegistry.exists())
				return POSTGRES_VERSION;
			String[] names = ApplicationServerRegistry.get().getServerManager().getServerNames(true, false, false,
					false);
			if (names == null)
				return POSTGRES_VERSION;
			for (String name : names) {
				try {
					IServer server = ApplicationServerRegistry.get().getServerManager().getServer(name, true, false);
					if (server == null)
						continue;
					String productName = server.getDatabaseProductName();
					if (productName != null && productName.toLowerCase().contains("postgresql")) { //$NON-NLS-1$
						IServerInternal si = (IServerInternal) server;
						try (ITransactionConnection conn = si.getConnection()) {
							java.sql.DatabaseMetaData md = conn.getMetaData();
							return md.getDatabaseMajorVersion() + "." + md.getDatabaseMinorVersion(); //$NON-NLS-1$
						}
					}
				} catch (Exception e) {
					// skip this server, try the next one
				}
			}
		} catch (Exception e) {
			// fall through to default
		}
		return POSTGRES_VERSION;
	}

	/**
	 * Returns the list of enabled non-system database server names from
	 * {@link ApplicationServerRegistry}.
	 */
	private static List<String> getDatabaseNames() {
		try {
			if (!ApplicationServerRegistry.exists())
				return Collections.emptyList();
			String[] names = ApplicationServerRegistry.get().getServerManager().getServerNames(true, false, false,
					false);
			if (names == null)
				return Collections.emptyList();
			return Arrays.asList(names);
		} catch (Exception e) {
			return Collections.emptyList();
		}
	}

	/**
	 * Replaces the value of a simple YAML scalar field (single line) in
	 * {@code content}. Finds the first line that starts (after optional leading
	 * whitespace) with {@code key:} and replaces everything after the colon with
	 * {@code " " + newValue}.
	 */
	private static String replaceYamlScalar(String content, String key, String newValue) {
		String[] lines = content.split("\n", -1); //$NON-NLS-1$
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < lines.length; i++) {
			String line = lines[i];
			String trimmed = line.stripLeading();
			if (trimmed.startsWith(key + ":")) { //$NON-NLS-1$
				// Preserve leading whitespace, replace value
				int indent = line.length() - trimmed.length();
				sb.append(line, 0, indent).append(key).append(": ").append(newValue); //$NON-NLS-1$
			} else {
				sb.append(line);
			}
			if (i < lines.length - 1) {
				sb.append('\n');
			}
		}
		return sb.toString();
	}

	/**
	 * Replaces the {@code active:} array value inside the {@code databases:} block.
	 * Finds the {@code databases:} key first, then the first {@code active:} line
	 * after it, and replaces the array value.
	 */
	private static String replaceActiveDatabases(String content, List<String> databases) {
		String[] lines = content.split("\n", -1); //$NON-NLS-1$
		StringBuilder sb = new StringBuilder();

		boolean inDatabasesBlock = false;
		boolean replacedActive = false;

		for (int i = 0; i < lines.length; i++) {
			String line = lines[i];
			String trimmed = line.stripLeading();

			if (!inDatabasesBlock) {
				if (trimmed.startsWith("databases:")) { //$NON-NLS-1$
					inDatabasesBlock = true;
				}
				sb.append(line);
			} else {
				// Inside databases block -- look for the active: line
				if (!replacedActive && trimmed.startsWith("active:")) { //$NON-NLS-1$
					int indent = line.length() - trimmed.length();
					sb.append(line, 0, indent).append("active: ").append(buildYamlList(databases)); //$NON-NLS-1$
					replacedActive = true;
				} else {
					// Exit the block when we hit a non-indented key (i.e. a sibling of databases)
					if (!trimmed.isEmpty() && !Character.isWhitespace(line.charAt(0)) && !trimmed.startsWith("#")) { //$NON-NLS-1$
						inDatabasesBlock = false;
					}
					sb.append(line);
				}
			}

			if (i < lines.length - 1) {
				sb.append('\n');
			}
		}
		return sb.toString();
	}

	/**
	 * Builds a YAML inline list string, e.g. {@code ["db1", "db2"]}.
	 */
	private static String buildYamlList(List<String> items) {
		if (items == null || items.isEmpty())
			return "[]"; //$NON-NLS-1$
		StringBuilder sb = new StringBuilder("["); //$NON-NLS-1$
		for (int i = 0; i < items.size(); i++) {
			if (i > 0)
				sb.append(", "); //$NON-NLS-1$
			sb.append('"').append(items.get(i)).append('"');
		}
		sb.append(']');
		return sb.toString();
	}

	/** Private constructor -- static utility class. */
	private SkillsZipExtractor() {
	}
}