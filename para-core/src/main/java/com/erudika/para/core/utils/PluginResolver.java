/*
 * Copyright 2013-2026 Erudika. https://erudika.com
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * For issues and patches go to: https://github.com/erudika
 */
package com.erudika.para.core.utils;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Downloads Para plugins and their runtime dependencies from Maven Central into the plugin folder.
 *
 * <p>
 * Plugins are published as thin JARs. Each one carries a precomputed list of its runtime dependencies in
 * {@code META-INF/para/plugin-deps.txt}, generated at build time by {@code maven-dependency-plugin:list}. This class
 * fetches a plugin JAR, reads that manifest without executing anything, then downloads each listed artifact into the
 * plugin folder where {@link Para#getParaClassLoader()} can see it.</p>
 *
 * <p>
 * Every downloaded artifact is checksum-verified before it is moved into place. SHA-256 is preferred, SHA-1 is accepted
 * as a fallback for artifacts that predate SHA-256 publication, and a download is discarded if neither digest is
 * available. Files are written to a temporary location and atomically renamed, so a partial or corrupt download can
 * never become visible to the classloader.</p>
 *
 * <p>
 * The plugin folder is a flat classpath, so at most one version of any given library is kept. When two plugins disagree
 * about a version, the higher one wins and the lower one is removed. This keeps the classpath deterministic regardless
 * of the order plugins were installed in.</p>
 *
 * <p>
 * Version conflicts are resolved per artifact, not per library. Installing {@code para-search-lucene} after
 * {@code para-search-elasticsearch} therefore leaves the Lucene modules that only Elasticsearch needs at the version
 * Elasticsearch asked for, and upgrades only the modules both plugins declare. For the official plugins this means
 * Lucene patch versions can coexist, which is safe because a patch release of the same Lucene minor version is binary
 * compatible.</p>
 *
 * @author Alex Bogdanovski [alex@erudika.com]
 */
public final class PluginResolver {

	private static final Logger logger = LoggerFactory.getLogger(PluginResolver.class);
	/**
	 * Location of the dependency manifest inside a plugin JAR.
	 */
	private static final String MANIFEST_PATH = "META-INF/para/plugin-deps.txt";
	private static final String POM_PROPERTIES_SUFFIX = "/pom.properties";
	private static final List<String> PLUGIN_SERVICES = List.of(
			"META-INF/services/com.erudika.para.core.persistence.DAO",
			"META-INF/services/com.erudika.para.core.search.Search",
			"META-INF/services/com.erudika.para.core.cache.Cache",
			"META-INF/services/com.erudika.para.core.storage.FileStore",
			"META-INF/services/com.erudika.para.core.queue.Queue",
			"META-INF/services/com.erudika.para.core.email.Emailer",
			"META-INF/services/com.erudika.para.core.rest.CustomResourceHandler");
	private static final String CENTRAL = "https://repo1.maven.org/maven2/";
	private static final Pattern GROUP_ID = Pattern.compile("[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)*");
	private static final Pattern COORDINATE = Pattern.compile("(?!\\.{1,2}$)[A-Za-z0-9_.+-]+");
	private static final Pattern DEPENDENCY_FILE = Pattern.compile("[A-Za-z0-9_.+-]+\\.jar");
	private static final int CONNECT_TIMEOUT_SECONDS = 15;
	private static final int REQUEST_TIMEOUT_SECONDS = 120;
	/**
	 * Cap on a single artifact, to bound damage from a misconfigured or hostile response.
	 */
	private static final long MAX_ARTIFACT_BYTES = 512L * 1024L * 1024L;
	/**
	 * Cap on the decompressed size of the dependency manifest.
	 */
	private static final int MAX_MANIFEST_BYTES = 1024 * 1024;

	private final HttpClient httpClient;
	private final Path pluginFolder;
	private final URI repository;

	/**
	 * Creates a resolver that writes into the configured plugin folder.
	 */
	public PluginResolver() {
		this(new File(Para.getConfig().pluginFolder()).toPath(), CENTRAL);
	}

	/**
	 * Creates a resolver that writes into the given folder.
	 *
	 * @param pluginFolder the destination folder for plugins and their dependencies
	 */
	public PluginResolver(Path pluginFolder) {
		this(pluginFolder, CENTRAL);
	}

	/**
	 * Creates a resolver that writes into the given folder and fetches from the given repository.
	 *
	 * @param pluginFolder the destination folder for plugins and their dependencies
	 * @param repositoryUrl trusted HTTP(S) base URL of a Maven repository that serves artifacts directly
	 */
	public PluginResolver(Path pluginFolder, String repositoryUrl) {
		this.pluginFolder = pluginFolder.toAbsolutePath().normalize();
		URI base = URI.create(repositoryUrl.endsWith("/") ? repositoryUrl : repositoryUrl + "/").normalize();
		if (!("https".equalsIgnoreCase(base.getScheme()) || "http".equalsIgnoreCase(base.getScheme()))
				|| base.getHost() == null || base.getRawUserInfo() != null
				|| base.getRawQuery() != null || base.getRawFragment() != null) {
			throw new IllegalArgumentException("Expected an HTTP(S) Maven repository base URL");
		}
		this.repository = base;
		this.httpClient = HttpClient.newBuilder()
				.connectTimeout(Duration.ofSeconds(CONNECT_TIMEOUT_SECONDS))
				.followRedirects(HttpClient.Redirect.NEVER)
				.build();
	}

	/**
	 * Resolves dependencies for every Para plugin already present in the plugin folder.
	 *
	 * <p>
	 * Only JARs that publish a Para {@link java.util.ServiceLoader} provider are considered plugins. Ordinary
	 * libraries, JDBC drivers and operator-provided support JARs are left untouched. Plugin coordinates are read from
	 * Maven's standard {@code META-INF/maven/.../pom.properties} entry.</p>
	 *
	 * <p>
	 * There must be one JAR per plugin artifact. Multiple versions, including duplicate copies of the same version, are
	 * rejected because the plugin folder is a flat classpath.</p>
	 *
	 * @return the resolution results, in filename order
	 * @throws IOException if a plugin is malformed, duplicated, or its dependencies cannot be resolved
	 */
	public List<ResolutionResult> resolveInstalledPlugins() throws IOException {
		if (!Files.isDirectory(pluginFolder)) {
			return List.of();
		}
		List<Path> jars;
		try (var stream = Files.list(pluginFolder)) {
			jars = stream.filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))
					.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
					.sorted().toList();
		}
		Map<String, PluginMetadata> plugins = new LinkedHashMap<>();
		for (Path jar : jars) {
			if (!isPluginJar(jar)) {
				continue;
			}
			PluginMetadata metadata = readPluginMetadata(jar);
			if (metadata == null) {
				throw new IOException("Plugin JAR " + jar.getFileName()
						+ " has no Maven coordinates in META-INF/maven/.../pom.properties");
			}
			PluginMetadata previous = plugins.putIfAbsent(metadata.artifactId, metadata);
			if (previous != null) {
				throw new IOException("Multiple versions of plugin " + metadata.artifactId + " are installed: "
						+ previous.version + " (" + previous.pluginJar.getFileName() + ") and "
						+ metadata.version + " (" + metadata.pluginJar.getFileName() + ")");
			}
		}

		List<ResolutionResult> results = new ArrayList<>();
		for (PluginMetadata metadata : plugins.values()) {
			validateCoordinates(metadata.groupId, metadata.artifactId, metadata.version);
			results.add(resolvePluginJar(metadata.groupId, metadata.artifactId, metadata.version,
					metadata.pluginJar));
		}
		return List.copyOf(results);
	}

	/**
	 * Downloads a plugin and all of its runtime dependencies into the plugin folder.
	 *
	 * <p>
	 * This is the bootstrap sequence: the plugin JAR is fetched first, then its embedded manifest is read as a ZIP
	 * entry (no classloading, no code execution), then each listed dependency is fetched and verified. The plugin is
	 * not usable until this method returns without error, and a restart is required before the plugin can be
	 * loaded.</p>
	 *
	 * @param groupId the Maven groupId of the plugin
	 * @param artifactId the Maven artifactId of the plugin
	 * @param version the plugin version
	 * @return a result describing what was downloaded and what was already present
	 * @throws IOException if the plugin cannot be fetched, its manifest is missing or unreadable, or any artifact fails
	 * checksum verification
	 */
	public ResolutionResult resolvePlugin(String groupId, String artifactId, String version) throws IOException {
		validateCoordinates(groupId, artifactId, version);
		Files.createDirectories(pluginFolder);
		logger.info("Resolving plugin {}:{}:{}", groupId, artifactId, version);

		String pluginFileName = artifactId + "-" + version + ".jar";
		Path pluginJar = pluginFile(pluginFileName);

		boolean downloadedPlugin = false;
		try {
			if (Files.isRegularFile(pluginJar, LinkOption.NOFOLLOW_LINKS)) {
				logger.info("Plugin JAR already present: {}", pluginFileName);
			} else {
				download(artifactPath(groupId, artifactId, version), pluginJar);
				downloadedPlugin = true;
			}

			ResolutionResult result = resolvePluginJar(groupId, artifactId, version, pluginJar);
			removeOtherPluginVersions(artifactId, pluginJar);
			return result;
		} catch (IOException e) {
			if (downloadedPlugin) {
				Files.deleteIfExists(pluginJar);
			}
			throw e;
		}
	}

	private ResolutionResult resolvePluginJar(String groupId, String artifactId, String version, Path pluginJar)
			throws IOException {
		List<String> dependencyLines = readDependencyManifest(pluginJar);
		Set<String> previousClaims = readDependencyMarker(artifactId);
		Set<String> managedByOthers = managedDependencies(artifactId);
		if (dependencyLines.isEmpty()) {
			logger.info("Plugin {} declares no runtime dependencies", artifactId);
			removeStaleDependencies(artifactId, Set.of());
			return new ResolutionResult(pluginJar.toFile(), List.of(), List.of(), 0);
		}

		// groupId:artifactId -> version, first declaration wins so that ordering is deterministic
		Map<String, String> coordinates = new LinkedHashMap<>();
		// Dependency file names do not include the groupId, so two groups sharing an artifactId would
		// collide on disk. Track the file name to make that visible rather than silently overwriting.
		Map<String, String> ownersByFileName = new LinkedHashMap<>();
		for (String line : dependencyLines) {
			String[] parts = line.trim().split(":");
			// format is groupId:artifactId:type:version:scope
			if (parts.length < 4 || StringUtils.isBlank(parts[0]) || StringUtils.isBlank(parts[1])) {
				continue;
			}
			validateCoordinates(parts[0], parts[1], parts[3]);
			String gav = parts[0] + ":" + parts[1];
			if (coordinates.putIfAbsent(gav, parts[3]) != null) {
				continue;
			}
			String fileName = parts[1] + "-" + parts[3] + ".jar";
			String previousOwner = ownersByFileName.putIfAbsent(fileName, gav);
			if (previousOwner != null && !previousOwner.equals(gav)) {
				logger.warn("Plugin {} maps both {} and {} onto the file {}. The folder is flat, so one"
						+ " of them will be unavailable at runtime", artifactId, previousOwner, gav, fileName);
			}
			logger.debug("Plugin {} requires {}", artifactId, gav);
		}

		Set<String> resolvedNames = new LinkedHashSet<>();
		Set<String> claimedNames = new LinkedHashSet<>();
		List<File> downloaded = new ArrayList<>();
		List<File> superseded = new ArrayList<>();
		for (Map.Entry<String, String> entry : coordinates.entrySet()) {
			String[] gav = entry.getKey().split(":");
			String depArtifactId = gav[1];
			String depVersion = entry.getValue();

			// The plugin folder is a flat classpath, so two copies of one library make class loading
			// depend on directory listing order. If a newer version is already installed for another
			// plugin, reuse it instead of downloading the one declared here.
			String newest = newestManagedVersion(depArtifactId, depVersion, managedByOthers);
			if (newest != null) {
				logger.info("{}:{} is already satisfied by {} installed for another plugin",
						depArtifactId, depVersion, newest);
				resolvedNames.add(depArtifactId + "-" + newest + ".jar");
				claimedNames.add(depArtifactId + "-" + newest + ".jar");
				continue;
			}

			String depFileName = depArtifactId + "-" + depVersion + ".jar";
			resolvedNames.add(depFileName);
			Path target = pluginFile(depFileName);
			String artifact = artifactPath(gav[0], depArtifactId, depVersion);
			if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
				boolean managed = previousClaims.contains(depFileName) || managedByOthers.contains(depFileName);
				// Resolver-owned files are re-verified. An unclaimed file may have been supplied by an operator,
				// so it is kept and never deleted by uninstall.
				if (!managed || isValidChecksum(target, artifact)) {
					logger.info("Dependency already present: {}", depFileName);
					if (managed) {
						claimedNames.add(depFileName);
					}
					continue;
				}
				logger.warn("Checksum mismatch for existing {}, re-downloading", depFileName);
			}
			download(artifact, target);
			downloaded.add(target.toFile());
			claimedNames.add(depFileName);

			// Clean up older copies left behind by a previous install of a different plugin.
			superseded.addAll(removeOlderVersions(depArtifactId, depVersion, managedByOthers));
		}
		removeStaleDependencies(artifactId, claimedNames);
		logger.info("Resolved plugin {}:{}:{} ({} dependencies downloaded, {} already present, {} superseded)",
				groupId, artifactId, version, downloaded.size(),
				coordinates.size() - downloaded.size(), superseded.size());
		return new ResolutionResult(pluginJar.toFile(), List.copyOf(downloaded),
				List.copyOf(superseded), coordinates.size());
	}

	/**
	 * Removes one installed plugin and dependencies that no other plugin claims.
	 *
	 * @param artifactId the plugin artifactId
	 * @param version the installed plugin version
	 * @return true if the plugin JAR existed and was removed
	 * @throws IOException if a file cannot be removed or its marker cannot be read
	 */
	public boolean uninstallPlugin(String artifactId, String version) throws IOException {
		validateArtifact(artifactId, version);
		Path pluginJar = pluginFile(artifactId + "-" + version + ".jar");
		if (!Files.isRegularFile(pluginJar, LinkOption.NOFOLLOW_LINKS)) {
			return false;
		}
		Path marker = pluginFile(artifactId + ".deps");
		Set<String> previousClaims = readMarker(marker);
		Set<String> claimedByOthers = managedDependencies(artifactId);
		Files.delete(pluginJar);
		for (String dependency : previousClaims) {
			if (!claimedByOthers.contains(dependency)) {
				deleteDependency(dependency);
			}
		}
		if (Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)) {
			Files.deleteIfExists(marker);
		}
		return true;
	}

	private boolean isPluginJar(Path jarPath) throws IOException {
		try (JarFile jar = new JarFile(jarPath.toFile())) {
			for (String service : PLUGIN_SERVICES) {
				if (jar.getEntry(service) != null) {
					return true;
				}
			}
			return false;
		}
	}

	private PluginMetadata readPluginMetadata(Path jarPath) throws IOException {
		try (JarFile jar = new JarFile(jarPath.toFile())) {
			var entries = jar.stream().filter(entry -> entry.getName().startsWith("META-INF/maven/")
					&& entry.getName().endsWith(POM_PROPERTIES_SUFFIX)).toList();
			for (ZipEntry entry : entries) {
				Properties properties = new Properties();
				try (InputStream is = jar.getInputStream(entry)) {
					properties.load(is);
				}
				String groupId = properties.getProperty("groupId");
				String artifactId = properties.getProperty("artifactId");
				String version = properties.getProperty("version");
				if (!StringUtils.isAnyBlank(groupId, artifactId, version)) {
					return new PluginMetadata(groupId.trim(), artifactId.trim(), version.trim(), jarPath);
				}
			}
			return null;
		}
	}

	private void removeOtherPluginVersions(String artifactId, Path retainedJar) throws IOException {
		if (!Files.isDirectory(pluginFolder)) {
			return;
		}
		try (var stream = Files.list(pluginFolder)) {
			for (Path candidate : stream.filter(path -> path.getFileName().toString().endsWith(".jar")).toList()) {
				if (candidate.equals(retainedJar) || !Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) {
					continue;
				}
				boolean pluginJar;
				try {
					pluginJar = isPluginJar(candidate);
				} catch (IOException e) {
					// A non-JAR file with a .jar suffix may be an operator file. It is not a plugin version.
					continue;
				}
				if (!pluginJar) {
					continue;
				}
				PluginMetadata metadata = readPluginMetadata(candidate);
				if (metadata != null && artifactId.equals(metadata.artifactId)) {
					Files.delete(candidate);
					logger.info("Removed previous version of plugin {}: {}", artifactId, candidate.getFileName());
				}
			}
		}
	}

	private Set<String> readDependencyMarker(String artifactId) throws IOException {
		return readMarker(pluginFile(artifactId + ".deps"));
	}

	private Set<String> readMarker(Path marker) throws IOException {
		Set<String> names = new LinkedHashSet<>();
		if (Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)) {
			try (var reader = new BufferedReader(new InputStreamReader(
					Files.newInputStream(marker, LinkOption.NOFOLLOW_LINKS), StandardCharsets.UTF_8))) {
				String name;
				while ((name = reader.readLine()) != null) {
					if (DEPENDENCY_FILE.matcher(name).matches()) {
						names.add(name);
					}
				}
			}
		}
		return names;
	}

	/**
	 * Reads the dependency markers of every plugin in the folder, giving the set of dependency files that Para
	 * installed and therefore owns. Files not listed in any marker were put there by an operator and are never touched.
	 *
	 * @param excludeArtifactId a plugin whose marker to ignore, or null to include all of them
	 * @return the file names of all managed dependency JARs
	 */
	private Set<String> managedDependencies(String excludeArtifactId) {
		Set<String> managed = new LinkedHashSet<>();
		File[] markers = pluginFolder.toFile().listFiles(
				(dir, name) -> name.endsWith(".deps")
				&& !(excludeArtifactId != null && name.equals(excludeArtifactId + ".deps")));
		if (markers == null) {
			return managed;
		}
		for (File marker : markers) {
			try {
				managed.addAll(readMarker(marker.toPath()));
			} catch (IOException e) {
				logger.warn("Could not read dependency marker {}", marker.getName(), e);
			}
		}
		return managed;
	}

	/**
	 * Finds the highest version of an artifact already installed for another plugin.
	 *
	 * @param artifactId the Maven artifactId to look for
	 * @param requiredVersion the version the plugin being installed asks for
	 * @param managed the dependency files owned by plugins in this folder
	 * @return the higher installed version, or null if nothing newer is installed
	 */
	private String newestManagedVersion(String artifactId, String requiredVersion, Set<String> managed) throws IOException {
		String prefix = artifactId + "-";
		String newest = null;
		for (String fileName : managed) {
			if (!fileName.startsWith(prefix) || !fileName.endsWith(".jar")) {
				continue;
			}
			String version = fileName.substring(prefix.length(), fileName.length() - ".jar".length());
			if (!Files.isRegularFile(pluginFile(fileName), LinkOption.NOFOLLOW_LINKS)) {
				continue;
			}
			if (compareVersions(version, requiredVersion) > 0
					&& (newest == null || compareVersions(version, newest) > 0)) {
				newest = version;
			}
		}
		return newest;
	}

	/**
	 * Removes managed older versions of an artifact from the plugin folder, keeping the highest one.
	 *
	 * <p>
	 * Two plugins can require different versions of the same library. For example {@code para-search-lucene} and
	 * {@code para-search-elasticsearch} both pull in Lucene, at different patch versions. Because the folder is a flat
	 * classpath, leaving both copies installed would make it undefined which one wins. The highest version is kept,
	 * which is the convention Maven uses and is safe for the patch-level conflicts that occur between official
	 * plugins.</p>
	 *
	 * @param artifactId the Maven artifactId whose other versions should be removed
	 * @param keepVersion the version that was just installed and must be retained
	 * @param managed the dependency files owned by plugins in this folder
	 * @return the files that were removed
	 * @throws IOException if a stale file cannot be deleted
	 */
	private List<File> removeOlderVersions(String artifactId, String keepVersion, Set<String> managed)
			throws IOException {
		List<File> removed = new ArrayList<>();
		for (String fileName : managed) {
			String prefix = artifactId + "-";
			if (!fileName.startsWith(prefix) || !fileName.endsWith(".jar")) {
				continue;
			}
			String version = fileName.substring(prefix.length(), fileName.length() - ".jar".length());
			if (version.equals(keepVersion) || compareVersions(keepVersion, version) <= 0) {
				continue;
			}
			Path stale = pluginFile(fileName);
			if (Files.isRegularFile(stale, LinkOption.NOFOLLOW_LINKS) && Files.deleteIfExists(stale)) {
				logger.warn("Removed older dependency {} in favour of {}:{}",
						fileName, artifactId, keepVersion);
				removed.add(stale.toFile());
			}
		}
		return removed;
	}

	/**
	 * Compares two dotted version strings numerically, falling back to a lexical comparison of any non-numeric
	 * segments. Returns a positive number if {@code a} is newer than {@code b}.
	 */
	private static int compareVersions(String a, String b) {
		String[] left = a.split("[.\\-]");
		String[] right = b.split("[.\\-]");
		int length = Math.max(left.length, right.length);
		for (int i = 0; i < length; i++) {
			String l = i < left.length ? left[i] : "0";
			String r = i < right.length ? right[i] : "0";
			int result;
			if (hasDigit(l) && hasDigit(r)) {
				result = Long.compare(Long.parseLong(stripLeadingZeros(l)), Long.parseLong(stripLeadingZeros(r)));
			} else {
				result = l.compareTo(r);
			}
			if (result != 0) {
				return result;
			}
		}
		return 0;
	}

	private static String stripLeadingZeros(String s) {
		int i = 0;
		while (i < s.length() - 1 && s.charAt(i) == '0') {
			i++;
		}
		return s.substring(i);
	}

	private static boolean hasDigit(String s) {
		if (s.isEmpty()) {
			return false;
		}
		for (int i = 0; i < s.length(); i++) {
			if (!Character.isDigit(s.charAt(i))) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Removes managed JARs that this plugin installed but no longer needs.
	 *
	 * <p>
	 * A plugin folder is shared across plugins, so a file is only deleted when two conditions hold: this plugin
	 * installed it, as recorded in its dependency marker, and no other plugin in the folder still claims it. Without
	 * the second check, upgrading one plugin would break another that shares the same library.</p>
	 *
	 * @param artifactId the plugin whose marker is being updated
	 * @param keep the dependency file names this plugin now requires
	 */
	private void removeStaleDependencies(String artifactId, Set<String> keep) {
		try {
			Path marker = pluginFile(artifactId + ".deps");
			Set<String> previous = readMarker(marker);
			Set<String> claimedByOthers = managedDependencies(artifactId);
			for (String old : previous) {
				if (keep.contains(old) || claimedByOthers.contains(old)) {
					continue;
				}
				deleteDependency(old);
			}
			writeAtomically(marker, String.join("\n", keep).getBytes(StandardCharsets.UTF_8));
		} catch (IOException e) {
			// Non-fatal: leftover files are a disk-usage concern, not a correctness one.
			logger.warn("Could not update dependency marker for plugin {}", artifactId, e);
		}
	}

	private void deleteDependency(String name) throws IOException {
		Path stale = pluginFile(name);
		if (Files.isRegularFile(stale, LinkOption.NOFOLLOW_LINKS) && Files.deleteIfExists(stale)) {
			logger.info("Removed stale dependency {}", name);
		}
	}

	private Path pluginFile(String name) throws IOException {
		Path file = pluginFolder.resolve(name).normalize();
		if (!file.startsWith(pluginFolder) || !pluginFolder.equals(file.getParent())
				|| !file.getFileName().toString().equals(name)) {
			throw new IOException("Expected a file name directly inside the plugin folder");
		}
		return file;
	}

	/**
	 * Reads the dependency manifest out of a plugin JAR.
	 *
	 * <p>
	 * The JAR is opened as a ZIP and the entry is read directly. Nothing on the classpath is touched, so this is safe
	 * to call on a JAR whose dependencies are not yet present.</p>
	 */
	private List<String> readDependencyManifest(Path pluginJar) throws IOException {
		List<String> lines = new ArrayList<>();
		try (JarFile jar = new JarFile(pluginJar.toFile())) {
			ZipEntry entry = jar.getEntry(MANIFEST_PATH);
			if (entry == null) {
				throw new IOException("Plugin JAR " + pluginJar.getFileName()
						+ " has no " + MANIFEST_PATH + " manifest; it was likely not built with"
						+ " maven-dependency-plugin configured");
			}
			try (InputStream is = jar.getInputStream(entry)) {
				byte[] buf = readBounded(is, MAX_MANIFEST_BYTES, MANIFEST_PATH);
				for (String line : new String(buf, StandardCharsets.UTF_8).split("\\R")) {
					String trimmed = line.trim();
					// skip the "The following files have been resolved:" header and comments
					if (!trimmed.isEmpty() && !trimmed.startsWith("The following")
							&& trimmed.contains("jar:") && !trimmed.startsWith("#")) {
						lines.add(trimmed);
					}
				}
			}
		}
		if (lines.isEmpty()) {
			logger.debug("Dependency manifest in {} is empty", pluginJar.getFileName());
		}
		return lines;
	}

	/**
	 * Downloads an artifact and verifies its checksum before moving it into place.
	 */
	private void download(String artifact, Path target) throws IOException {
		logger.debug("Downloading {}", artifact);
		byte[] payload = fetch(artifact);
		verifyChecksum(artifact, payload);
		writeAtomically(target, payload);
		logger.debug("Installed {}", target.getFileName());
	}

	private void writeAtomically(Path target, byte[] payload) throws IOException {
		if (Files.isSymbolicLink(target)) {
			throw new IOException("Refusing to replace a symbolic link in the plugin folder");
		}
		Path tmp = Files.createTempFile(pluginFolder, "para-", ".part");
		try {
			Files.write(tmp, payload);
			// atomic so a half-written JAR is never visible to the classloader
			Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} finally {
			Files.deleteIfExists(tmp);
		}
	}

	/**
	 * Fetches a URL, enforcing a size ceiling.
	 */
	private byte[] fetch(String artifact) throws IOException {
		URI url = repository.resolve(artifact);
		if (!repository.getHost().equals(url.getHost()) || !repository.getScheme().equals(url.getScheme())
				|| repository.getPort() != url.getPort() || !url.getRawPath().startsWith(repository.getRawPath())) {
			throw new IOException("Artifact URL is outside the configured Maven repository");
		}
		try {
			HttpRequest request = HttpRequest.newBuilder(url)
					.timeout(Duration.ofSeconds(REQUEST_TIMEOUT_SECONDS))
					.header("User-Agent", "Para-PluginResolver")
					.GET().build();
			HttpResponse<byte[]> response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
			if (response.statusCode() != 200) {
				throw new IOException("Download failed with HTTP " + response.statusCode() + ": " + url);
			}
			byte[] body = response.body();
			if (body.length > MAX_ARTIFACT_BYTES) {
				throw new IOException("Artifact exceeds maximum size of " + MAX_ARTIFACT_BYTES + " bytes: " + url);
			}
			return body;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IOException("Download interrupted: " + url, e);
		}
	}

	/**
	 * Verifies a downloaded artifact against the checksum published by Maven Central. SHA-256 is preferred; SHA-1 is
	 * accepted only when no SHA-256 exists. Fails closed when neither digest is published, so an artifact is never
	 * installed unverified.
	 */
	private void verifyChecksum(String artifact, byte[] payload) throws IOException {
		String fileName = artifact.substring(artifact.lastIndexOf('/') + 1);

		String sha256 = fetchDigest(artifact + ".sha256");
		if (sha256 != null) {
			String actual = sha256(payload);
			if (!constantTimeEquals(sha256, actual)) {
				throw new IOException("SHA-256 checksum mismatch for " + fileName
						+ " (expected " + sha256 + ", got " + actual + "); download discarded");
			}
			logger.debug("Verified {} with SHA-256", fileName);
			return;
		}

		String sha1 = fetchDigest(artifact + ".sha1");
		if (sha1 != null) {
			String actual = sha1(payload);
			if (!constantTimeEquals(sha1, actual)) {
				throw new IOException("SHA-1 checksum mismatch for " + fileName
						+ " (expected " + sha1 + ", got " + actual + "); download discarded");
			}
			// SHA-1 is a weak digest. Surface it so operators know what verified the artifact.
			logger.warn("{} has no published SHA-256; falling back to SHA-1 (weak)", fileName);
			return;
		}

		throw new IOException("No published checksum (.sha256 or .sha1) for " + fileName
				+ "; refusing to install an unverified artifact");
	}

	/**
	 * Checks whether the currently installed file for an artifact is still valid.
	 */
	private boolean isValidChecksum(Path target, String artifact) {
		try (InputStream input = Files.newInputStream(target, LinkOption.NOFOLLOW_LINKS)) {
			byte[] existing = readBounded(input, (int) MAX_ARTIFACT_BYTES, target.getFileName().toString());
			String sha256 = fetchDigest(artifact + ".sha256");
			if (sha256 != null) {
				return constantTimeEquals(sha256, sha256(existing));
			}
			String sha1 = fetchDigest(artifact + ".sha1");
			return sha1 != null && constantTimeEquals(sha1, sha1(existing));
		} catch (IOException e) {
			logger.debug("Could not verify existing {}", target.getFileName(), e);
			return false;
		}
	}

	/**
	 * Fetches a published digest, returning null when it is not present.
	 */
	private String fetchDigest(String digestPath) {
		try {
			byte[] body = fetch(digestPath);
			return new String(body, StandardCharsets.UTF_8).trim().toLowerCase(Locale.ROOT);
		} catch (IOException e) {
			logger.debug("No published digest {}", digestPath, e);
			return null;
		}
	}

	private static void validateCoordinates(String groupId, String artifactId, String version) throws IOException {
		if (groupId == null || !GROUP_ID.matcher(groupId).matches()) {
			throw new IOException("Invalid Maven group ID");
		}
		validateArtifact(artifactId, version);
	}

	private static void validateArtifact(String artifactId, String version) throws IOException {
		if (!COORDINATE.matcher(StringUtils.defaultString(artifactId)).matches()
				|| !COORDINATE.matcher(StringUtils.defaultString(version)).matches()) {
			throw new IOException("Invalid Maven artifact ID or version");
		}
	}

	private static String artifactPath(String groupId, String artifactId, String version) {
		return groupId.replace('.', '/') + "/" + artifactId + "/" + version
				+ "/" + artifactId + "-" + version + ".jar";
	}

	private static String sha256(byte[] data) {
		return digest("SHA-256", data);
	}

	private static String sha1(byte[] data) {
		return digest("SHA-1", data);
	}

	private static String digest(String algorithm, byte[] data) {
		try {
			return hex(MessageDigest.getInstance(algorithm).digest(data));
		} catch (java.security.NoSuchAlgorithmException e) {
			throw new IllegalStateException(algorithm + " is required but unavailable", e);
		}
	}

	private static String hex(byte[] bytes) {
		StringBuilder sb = new StringBuilder(bytes.length * 2);
		for (byte b : bytes) {
			sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
		}
		return sb.toString();
	}

	private static boolean constantTimeEquals(String a, String b) {
		return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
	}

	private static byte[] readBounded(InputStream is, int max, String what) throws IOException {
		java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
		byte[] buf = new byte[8192];
		int total = 0;
		int n;
		while ((n = is.read(buf)) != -1) {
			total += n;
			if (total > max) {
				throw new IOException(what + " is larger than the permitted " + max + " bytes");
			}
			out.write(buf, 0, n);
		}
		return out.toByteArray();
	}

	private static final class PluginMetadata {

		private final String groupId;
		private final String artifactId;
		private final String version;
		private final Path pluginJar;

		PluginMetadata(String groupId, String artifactId, String version, Path pluginJar) {
			this.groupId = groupId;
			this.artifactId = artifactId;
			this.version = version;
			this.pluginJar = pluginJar;
		}
	}

	/**
	 * The outcome of resolving a single plugin.
	 */
	public static final class ResolutionResult {

		private final File pluginJar;
		private final List<File> downloadedDependencies;
		private final List<File> supersededDependencies;
		private final int totalDependencies;

		ResolutionResult(File pluginJar, List<File> downloadedDependencies,
				List<File> supersededDependencies, int totalDependencies) {
			this.pluginJar = pluginJar;
			this.downloadedDependencies = Collections.unmodifiableList(downloadedDependencies);
			this.supersededDependencies = Collections.unmodifiableList(supersededDependencies);
			this.totalDependencies = totalDependencies;
		}

		/**
		 * Returns the plugin JAR in the plugin folder.
		 *
		 * @return the plugin JAR file
		 */
		public File getPluginJar() {
			return pluginJar;
		}

		/**
		 * Returns the dependency JARs that were downloaded by this call.
		 *
		 * @return an unmodifiable list of newly downloaded files, possibly empty
		 */
		public List<File> getDownloadedDependencies() {
			return downloadedDependencies;
		}

		/**
		 * Returns the older-version dependency JARs that were removed because another plugin required a newer version
		 * of the same library.
		 *
		 * @return an unmodifiable list of removed files, possibly empty
		 */
		public List<File> getSupersededDependencies() {
			return supersededDependencies;
		}

		/**
		 * Returns the total number of runtime dependencies the plugin declares.
		 *
		 * @return the dependency count
		 */
		public int getTotalDependencies() {
			return totalDependencies;
		}
	}
}
