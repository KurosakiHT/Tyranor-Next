package buildlogic;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

@DisableCachingByDefault(because = "Resolve the latest GitHub release and verify both libraries on every build")
public abstract class FetchOcs2Runtime extends DefaultTask {
    private static final String ENGINE = "libcs2_player_android.so";
    private static final String CXX = "libc++_shared.so";
    private static final String SHA256SUMS = "SHA256SUMS";
    private static final String BUILD_INFO = "BUILD_INFO.txt";
    private static final String REPO = "SIRENA-Core/RealCats2-Emberfall";
    private static final String LATEST = "https://github.com/" + REPO + "/releases/latest";
    private static final String RELEASES = "https://github.com/" + REPO + "/releases/download/";
    private static final String TAG_PATTERN = "(?:native-arm64-([0-9a-f]{7})-([0-9]+)|v(?:0|[1-9][0-9]*)(?:[.](?:0|[1-9][0-9]*)){2})";
    private static final Pattern TAG_FULL = Pattern.compile(TAG_PATTERN);
    private static final Pattern TAG_LOCATION = Pattern.compile(
            "https://github\\.com/" + Pattern.quote(REPO) + "/releases/tag/(" + TAG_PATTERN + ")(?:[?#].*)?");
    private static final Pattern SHA256_PATTERN = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern COMMIT_PATTERN = Pattern.compile("[0-9a-f]{7,40}");
    private static final Pattern CHECKSUM_LINE = Pattern.compile(
            "([0-9a-f]{64}) [ *](" + Pattern.quote(ENGINE) + "|" + Pattern.quote(CXX) + ")");
    private static final Set<String> PIN_KEYS = Set.of("release", ENGINE, CXX, "ocs2_commit");
    private static final int MAX_METADATA_BYTES = 1024 * 1024;
    private static final long MAX_DOWNLOAD_BYTES = 256L * 1024L * 1024L;
    private static final long MIN_PAGE_ALIGN = 16384L;
    private static final int MAX_ELF_SECTION_BYTES = 64 * 1024 * 1024;
    private static final int MAX_ELF_SECTIONS = 1_000_000;

    @Input
    public abstract Property<Boolean> getOffline();

    @OutputDirectory
    public abstract DirectoryProperty getJniDirectory();

    @OutputDirectory
    public abstract DirectoryProperty getGeneratedSourceDirectory();

    /** Optional read-only token; never included in logs, metadata, or error messages. */
    @Internal
    public abstract Property<String> getGithubToken();

    @TaskAction
    public void fetch() throws Exception {
        Path root = getJniDirectory().get().getAsFile().toPath();
        Files.createDirectories(root);
        Path dir = root.resolve("arm64-v8a");
        Files.createDirectories(dir);
        try (FileChannel channel = FileChannel.open(
                        root.resolve(".fetch.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                FileLock ignored = channel.lock()) {
            fetchLocked(root, dir);
        }
    }

    private void fetchLocked(Path root, Path dir) throws Exception {
        cleanupTemporaryFiles(root);
        cleanupTemporaryFiles(dir);
        Path metadata = root.resolve("runtime.properties");
        Path engineTarget = dir.resolve(ENGINE);
        Path cxxTarget = dir.resolve(CXX);
        Path buildInfoFile = root.resolve(BUILD_INFO);
        String release;
        String engineSha;
        String cxxSha;
        String commit;
        if (getOffline().get()) {
            ResolvedPins pins = readPins(metadata);
            release = pins.release;
            engineSha = pins.engineSha;
            cxxSha = pins.cxxSha;
            commit = pins.commit;
            requireVerifiedCachedLibrary(engineTarget, ENGINE, engineSha, release, true);
            requireVerifiedCachedLibrary(cxxTarget, CXX, cxxSha, release, false);
            verifyBuildInfoIfPresent(buildInfoFile, release, commit);
            getLogger().lifecycle("Reusing verified ocs2 runtime for release {} (offline)", release);
        } else {
            String token = tokenOrNull();
            release = resolveLatestRelease(token);
            Map<String, String> checksums = fetchChecksums(release, token);
            BuildInfo buildInfo = fetchBuildInfo(release, token);
            String tagCommit = legacyCommitPrefix(release);
            commit = buildInfo != null ? buildInfo.commit : tagCommit;
            engineSha = checksums.get(ENGINE);
            cxxSha = checksums.get(CXX);
            Path engineTemp = null;
            Path cxxTemp = null;
            try {
                if (matchesDigest(engineTarget, engineSha)) {
                    verifyElf(engineTarget, ENGINE, true);
                    getLogger().lifecycle("Reusing verified {} for latest release {}", engineTarget, release);
                } else {
                    engineTemp = downloadLibrary(release, ENGINE, engineSha, dir, token);
                    verifyElf(engineTemp, ENGINE, true);
                }
                if (matchesDigest(cxxTarget, cxxSha)) {
                    verifyElf(cxxTarget, CXX, false);
                    getLogger().lifecycle("Reusing verified {} for latest release {}", cxxTarget, release);
                } else {
                    cxxTemp = downloadLibrary(release, CXX, cxxSha, dir, token);
                    verifyElf(cxxTemp, CXX, false);
                }
                List<Path[]> replacements = new ArrayList<>();
                if (engineTemp != null) {
                    replacements.add(new Path[] {engineTemp, engineTarget});
                }
                if (cxxTemp != null) {
                    replacements.add(new Path[] {cxxTemp, cxxTarget});
                }
                replaceLibraries(replacements);
                if (buildInfo != null) {
                    writeIfChanged(buildInfoFile, buildInfo.text);
                } else {
                    Files.deleteIfExists(buildInfoFile);
                }
            } finally {
                if (engineTemp != null) {
                    deleteQuietly(engineTemp);
                }
                if (cxxTemp != null) {
                    deleteQuietly(cxxTemp);
                }
            }
        }
        writeIfChanged(metadata, metadataText(release, engineSha, cxxSha, commit));
        writeRuntimeInfo(release, engineSha, cxxSha);
        getLogger().lifecycle(
                "Resolved ocs2 runtime: release {} (commit {}, engine SHA-256 {}, libc++ SHA-256 {})",
                release, commit, engineSha, cxxSha);
    }

    private String tokenOrNull() {
        String token = getGithubToken().getOrNull();
        if (token == null) {
            return null;
        }
        token = token.trim();
        if (token.isEmpty()) {
            return null;
        }
        if (token.indexOf('\r') >= 0 || token.indexOf('\n') >= 0) {
            throw new GradleException("Invalid OCS2_GITHUB_TOKEN value");
        }
        return token;
    }

    private static ResolvedPins readPins(Path metadata) {
        if (!Files.isRegularFile(metadata)) {
            throw new GradleException("Offline ocs2 build has no resolved runtime metadata at " + metadata
                    + ". Run fetchOcs2Runtime online first.");
        }
        try {
            Map<String, String> values = readStrictProperties(metadata);
            if (!values.keySet().equals(PIN_KEYS)) {
                throw new IllegalArgumentException("expected exactly keys " + PIN_KEYS);
            }
            String release = values.get("release");
            String engineSha = values.get(ENGINE);
            String cxxSha = values.get(CXX);
            String commit = values.get("ocs2_commit");
            Matcher tag = TAG_FULL.matcher(release);
            if (!tag.matches()) {
                throw new IllegalArgumentException("invalid release '" + release + "'");
            }
            if (!SHA256_PATTERN.matcher(engineSha).matches()) {
                throw new IllegalArgumentException("invalid " + ENGINE + " SHA-256");
            }
            if (!SHA256_PATTERN.matcher(cxxSha).matches()) {
                throw new IllegalArgumentException("invalid " + CXX + " SHA-256");
            }
            if (!COMMIT_PATTERN.matcher(commit).matches()) {
                throw new IllegalArgumentException("invalid ocs2_commit");
            }
            if (tag.group(1) == null ? commit.length() != 40 : !commit.startsWith(tag.group(1))) {
                throw new IllegalArgumentException("ocs2_commit does not match release " + release);
            }
            return new ResolvedPins(release, engineSha, cxxSha, commit);
        } catch (IOException | IllegalArgumentException error) {
            throw new GradleException("Invalid resolved ocs2 runtime metadata: " + metadata + " ("
                    + error.getMessage() + "). Run fetchOcs2Runtime online first.", error);
        }
    }

    private static Map<String, String> readStrictProperties(Path file) throws IOException {
        Map<String, String> values = new HashMap<>();
        for (String raw : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int separator = line.indexOf('=');
            if (separator <= 0) {
                throw new IllegalArgumentException("malformed line '" + line + "'");
            }
            String key = line.substring(0, separator);
            String value = line.substring(separator + 1);
            if (values.put(key, value) != null) {
                throw new IllegalArgumentException("duplicate key '" + key + "'");
            }
        }
        return values;
    }

    private static void requireVerifiedCachedLibrary(
            Path target, String name, String expected, String release, boolean engine) {
        if (!Files.isRegularFile(target)) {
            throw new GradleException("Missing cached " + target + " for ocs2 release " + release
                    + ". Run fetchOcs2Runtime online first.");
        }
        String actual;
        try {
            actual = digest(target);
        } catch (IOException error) {
            throw new GradleException("Cannot read cached " + target + " for ocs2 release " + release
                    + ". Run fetchOcs2Runtime online first.", error);
        }
        if (!actual.equals(expected)) {
            throw new GradleException("Cached " + name + " SHA-256 mismatch for " + release
                    + ": expected " + expected + ", got " + actual
                    + ". Run fetchOcs2Runtime online first.");
        }
        try {
            verifyElf(target, name, engine);
        } catch (GradleException error) {
            throw new GradleException("Invalid cached " + name + " for ocs2 release " + release + ": "
                    + error.getMessage() + ". Run fetchOcs2Runtime online first.", error);
        }
    }

    private static void verifyBuildInfoIfPresent(Path file, String release, String commit) {
        if (!Files.exists(file) && legacyCommitPrefix(release) != null) {
            return;
        }
        if (!Files.isRegularFile(file)) {
            throw new GradleException("Invalid ocs2 BUILD_INFO at " + file
                    + ". Run fetchOcs2Runtime online first.");
        }
        try {
            String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            String fullCommit = parseBuildInfoCommit(text, release);
            if (!fullCommit.startsWith(commit)) {
                throw new IllegalArgumentException("ocs2_commit does not match runtime metadata");
            }
        } catch (IOException | GradleException error) {
            throw new GradleException("Invalid ocs2 BUILD_INFO at " + file + ": " + error.getMessage()
                    + ". Run fetchOcs2Runtime online first.", error);
        }
    }

    private static String resolveLatestRelease(String token) {
        HttpURLConnection connection = null;
        try {
            URL url = URI.create(LATEST).toURL();
            connection = (HttpURLConnection) url.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(30000);
            connection.setReadTimeout(90000);
            connection.setRequestProperty("User-Agent", "TyranorNext-build");
            if (token != null) {
                connection.setRequestProperty("Authorization", "Bearer " + token);
            }
            int status = connection.getResponseCode();
            if (status < 300 || status >= 400) {
                throw new GradleException("Cannot resolve latest ocs2 release: "
                        + LATEST + " returned HTTP " + status);
            }
            String location = connection.getHeaderField("Location");
            if (location == null || location.isBlank()) {
                throw new GradleException("Cannot resolve latest ocs2 release: "
                        + LATEST + " redirected without a Location");
            }
            URI resolved = url.toURI().resolve(location.trim());
            if (!"https".equalsIgnoreCase(resolved.getScheme())
                    || !"github.com".equalsIgnoreCase(resolved.getHost())) {
                throw new GradleException("Unexpected latest ocs2 release location: " + resolved);
            }
            Matcher matcher = TAG_LOCATION.matcher(resolved.toString());
            if (!matcher.matches()) {
                throw new GradleException("Unexpected latest ocs2 release location: " + resolved);
            }
            return matcher.group(1);
        } catch (IOException | URISyntaxException | IllegalArgumentException error) {
            throw new GradleException("Cannot resolve latest ocs2 release from " + LATEST + ": "
                    + error.getMessage(), error);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static Map<String, String> fetchChecksums(String release, String token) throws Exception {
        String url = RELEASES + release + "/" + SHA256SUMS;
        String text = fetchText(url, token, false);
        Map<String, String> digests = new HashMap<>();
        for (String raw : text.split("\\R")) {
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            Matcher matcher = CHECKSUM_LINE.matcher(line);
            if (!matcher.matches()) {
                throw new GradleException("Malformed SHA256SUMS for release " + release + ": " + url);
            }
            String name = matcher.group(2);
            if (digests.put(name, matcher.group(1)) != null) {
                throw new GradleException("Duplicate " + name + " in SHA256SUMS for release "
                        + release + ": " + url);
            }
        }
        if (!digests.keySet().equals(Set.of(ENGINE, CXX))) {
            throw new GradleException("SHA256SUMS for release " + release + " must list exactly "
                    + ENGINE + " and " + CXX + ": " + url);
        }
        return digests;
    }

    private static BuildInfo fetchBuildInfo(String release, String token) throws Exception {
        String url = RELEASES + release + "/" + BUILD_INFO;
        String text = fetchText(url, token, legacyCommitPrefix(release) != null);
        if (text == null) {
            return null;
        }
        String commit = parseBuildInfoCommit(text, release);
        return new BuildInfo(commit, text);
    }

    private static String parseBuildInfoCommit(String text, String release) {
        String commit = null;
        for (String raw : text.split("\\R")) {
            String line = raw.trim();
            if (!line.startsWith("ocs2_commit:")) {
                continue;
            }
            if (commit != null) {
                throw new GradleException("Duplicate ocs2_commit in BUILD_INFO for " + release);
            }
            commit = line.substring("ocs2_commit:".length()).trim();
        }
        if (commit == null) {
            throw new GradleException("Missing ocs2_commit in BUILD_INFO for " + release);
        }
        if (!COMMIT_PATTERN.matcher(commit).matches() || commit.length() != 40) {
            throw new GradleException("Invalid ocs2_commit in BUILD_INFO for " + release);
        }
        String prefix = legacyCommitPrefix(release);
        if (prefix != null && !commit.startsWith(prefix)) {
            throw new GradleException("BUILD_INFO ocs2_commit does not match release " + release);
        }
        return commit;
    }

    private static String fetchText(String url, String token, boolean allowNotFound) throws Exception {
        HttpURLConnection connection;
        try {
            connection = open(url, token, allowNotFound);
        } catch (IOException error) {
            throw new GradleException("Cannot fetch " + url + ": " + error.getMessage(), error);
        }
        if (connection == null) {
            return null;
        }
        try (InputStream in = connection.getInputStream()) {
            byte[] data = in.readNBytes(MAX_METADATA_BYTES + 1);
            if (data.length > MAX_METADATA_BYTES) {
                throw new GradleException("Response is too large: " + url);
            }
            return new String(data, StandardCharsets.UTF_8);
        } catch (IOException error) {
            throw new GradleException("Cannot fetch " + url + ": " + error.getMessage(), error);
        } finally {
            connection.disconnect();
        }
    }

    private Path downloadLibrary(
            String release, String name, String expected, Path dir, String token) throws Exception {
        String url = RELEASES + release + "/" + name;
        getLogger().lifecycle("Downloading {} (release {})", url, release);
        Path temp;
        try {
            temp = Files.createTempFile(dir, name + ".", ".tmp");
        } catch (IOException error) {
            throw new GradleException("Cannot create temporary download for " + url + ": "
                    + error.getMessage(), error);
        }
        HttpURLConnection connection = null;
        try {
            connection = open(url, token, false);
            try (InputStream in = connection.getInputStream()) {
                copyLimited(in, temp, MAX_DOWNLOAD_BYTES, name + " from " + url);
            }
            String actual = digest(temp);
            if (!actual.equals(expected)) {
                throw new GradleException(name + " SHA-256 mismatch for " + url + ": expected "
                        + expected + ", got " + actual);
            }
            return temp;
        } catch (IOException error) {
            deleteQuietly(temp);
            throw new GradleException("Cannot fetch " + url + " to " + dir + ": "
                    + error.getMessage(), error);
        } catch (GradleException error) {
            deleteQuietly(temp);
            throw error;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static void copyLimited(InputStream in, Path target, long maxBytes, String what)
            throws IOException {
        long total = 0;
        try (OutputStream out = Files.newOutputStream(target)) {
            byte[] buffer = new byte[65536];
            while (true) {
                int read = in.read(buffer);
                if (read < 0) {
                    break;
                }
                total += read;
                if (total > maxBytes) {
                    throw new IOException("Downloaded " + what + " exceeds " + maxBytes + " bytes");
                }
                out.write(buffer, 0, read);
            }
        }
    }

    private static HttpURLConnection open(String location, String token, boolean allowNotFound)
            throws IOException {
        String current = location;
        String authorization = token;
        for (int redirects = 0; redirects <= 5; redirects++) {
            URI uri;
            try {
                uri = URI.create(current);
            } catch (IllegalArgumentException error) {
                throw new IOException("Invalid URL: " + current, error);
            }
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || uri.getHost() == null
                    || uri.getRawUserInfo() != null) {
                throw new IOException("Refusing non-HTTPS URL: " + current);
            }
            HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(30000);
            connection.setReadTimeout(90000);
            connection.setRequestProperty("User-Agent", "TyranorNext-build");
            if (authorization != null && !authorization.isEmpty()) {
                connection.setRequestProperty("Authorization", "Bearer " + authorization);
            }
            int status = connection.getResponseCode();
            if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                String next = connection.getHeaderField("Location");
                connection.disconnect();
                if (next == null || next.isBlank()) {
                    throw new IOException("Redirect from " + current + " has no Location");
                }
                URI nextUri;
                try {
                    nextUri = uri.resolve(next.trim());
                } catch (IllegalArgumentException error) {
                    throw new IOException("Invalid redirect from " + current + ": " + next, error);
                }
                if (!"https".equalsIgnoreCase(nextUri.getScheme())
                        || nextUri.getHost() == null
                        || nextUri.getRawUserInfo() != null) {
                    throw new IOException("Refusing non-HTTPS redirect: " + nextUri);
                }
                if (!uri.getHost().equalsIgnoreCase(nextUri.getHost())) {
                    authorization = null;
                }
                current = nextUri.toString();
                continue;
            }
            if (allowNotFound && status == 404) {
                connection.disconnect();
                return null;
            }
            if (status != 200) {
                connection.disconnect();
                throw new IOException("HTTP " + status + " from " + current);
            }
            return connection;
        }
        throw new IOException("Too many redirects from " + location);
    }

    private static void replaceLibraries(List<Path[]> replacements) throws IOException {
        if (replacements.isEmpty()) {
            return;
        }
        List<Path> targets = new ArrayList<>();
        List<Path> backups = new ArrayList<>();
        List<Path> installed = new ArrayList<>();
        try {
            for (Path[] pair : replacements) {
                Path target = pair[1];
                Path backup = null;
                if (Files.exists(target)) {
                    backup = target.resolveSibling(target.getFileName().toString() + ".bak.tmp");
                    Files.deleteIfExists(backup);
                    Files.move(target, backup, StandardCopyOption.REPLACE_EXISTING);
                }
                targets.add(target);
                backups.add(backup);
            }
            for (int index = 0; index < replacements.size(); index++) {
                Path target = targets.get(index);
                moveReplacing(replacements.get(index)[0], target);
                installed.add(target);
            }
        } catch (IOException error) {
            for (Path target : installed) {
                deleteQuietly(target);
            }
            for (int index = 0; index < backups.size(); index++) {
                Path backup = backups.get(index);
                if (backup != null) {
                    try {
                        Files.move(backup, targets.get(index), StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException ignored) {
                        // The task still fails; the next online fetch rebuilds the cache.
                    }
                }
            }
            throw error;
        }
        for (Path backup : backups) {
            if (backup != null) {
                deleteQuietly(backup);
            }
        }
    }

    private static void moveReplacing(Path source, Path target) throws IOException {
        try {
            Files.move(source, target,
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException error) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String metadataText(String release, String engineSha, String cxxSha, String commit) {
        return "release=" + release + "\n"
                + ENGINE + "=" + engineSha + "\n"
                + CXX + "=" + cxxSha + "\n"
                + "ocs2_commit=" + commit + "\n";
    }

    private void writeRuntimeInfo(String release, String engineSha, String cxxSha) throws IOException {
        Path generatedSource = getGeneratedSourceDirectory().get().getAsFile().toPath()
                .resolve("com/core/nativeplugin/Ocs2RuntimeInfo.kt");
        writeIfChanged(generatedSource, "package com.core.nativeplugin\n\n"
                + "internal object Ocs2RuntimeInfo {\n"
                + "    const val RELEASE: String = \"" + release + "\"\n"
                + "    const val ENGINE_SHA256: String = \"" + engineSha + "\"\n"
                + "    const val CXX_SHA256: String = \"" + cxxSha + "\"\n"
                + "}\n");
    }

    private static String legacyCommitPrefix(String release) {
        Matcher matcher = TAG_FULL.matcher(release);
        if (!matcher.matches()) {
            throw new GradleException("Invalid ocs2 release tag: " + release);
        }
        return matcher.group(1);
    }

    private static void cleanupTemporaryFiles(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (var entries = Files.list(dir)) {
            entries.filter(path -> path.getFileName().toString().endsWith(".tmp"))
                    .forEach(FetchOcs2Runtime::deleteQuietly);
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // A concurrent download may own this temporary file.
        }
    }

    private static boolean matchesDigest(Path file, String expected) {
        if (!Files.isRegularFile(file)) {
            return false;
        }
        try {
            return digest(file).equals(expected);
        } catch (IOException error) {
            return false;
        }
    }

    private static void writeIfChanged(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        if (Files.isRegularFile(file)
                && Files.size(file) == bytes.length
                && Arrays.equals(Files.readAllBytes(file), bytes)) {
            return;
        }
        Path temp = Files.createTempFile(file.getParent(), file.getFileName().toString(), ".tmp");
        try {
            Files.write(temp, bytes);
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static String digest(Path file) throws IOException {
        MessageDigest hash;
        try {
            hash = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
        try (var in = new DigestInputStream(Files.newInputStream(file), hash)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(hash.digest());
    }

    private static void verifyElf(Path file, String libraryName, boolean engine) {
        try {
            verifyElfInternal(file, libraryName, engine);
        } catch (IOException error) {
            throw new GradleException("Cannot read " + file + " for ELF validation: "
                    + error.getMessage(), error);
        }
    }

    private static void verifyElfInternal(Path file, String libraryName, boolean engine)
            throws IOException {
        long fileSize = Files.size(file);
        if (fileSize < 64) {
            throw invalidElf(libraryName, "file is too small for an ELF64 header");
        }
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            byte[] header = readBytes(channel, 0, 64, "ELF header");
            if (header[0] != 0x7f || header[1] != 'E' || header[2] != 'L' || header[3] != 'F') {
                throw invalidElf(libraryName, "not an ELF file");
            }
            if ((header[4] & 0xff) != 2) {
                throw invalidElf(libraryName, "expected ELF64");
            }
            if ((header[5] & 0xff) != 1) {
                throw invalidElf(libraryName, "expected little-endian ELF");
            }
            if (u16(header, 16) != 3) {
                throw invalidElf(libraryName, "expected ET_DYN shared library");
            }
            if (u16(header, 18) != 183) {
                throw invalidElf(libraryName, "expected AArch64 (EM_AARCH64)");
            }
            long programHeaderOffset = u64(header, 32);
            long sectionHeaderOffset = u64(header, 40);
            int programHeaderSize = u16(header, 54);
            int programHeaderCount = u16(header, 56);
            int sectionHeaderSize = u16(header, 58);
            int sectionHeaderCount = u16(header, 60);
            if (programHeaderCount == 0) {
                throw invalidElf(libraryName, "missing program headers");
            }
            if (programHeaderSize != 56) {
                throw invalidElf(libraryName, "unsupported program header size " + programHeaderSize);
            }
            long programTableSize = (long) programHeaderCount * 56L;
            checkFileRange(programHeaderOffset, programTableSize, fileSize,
                    libraryName, "program header table");
            int loadSegments = 0;
            for (int index = 0; index < programHeaderCount; index++) {
                byte[] programHeader = readBytes(channel,
                        programHeaderOffset + (long) index * 56L, 56, "program header");
                if (u32(programHeader, 0) != 1L) {
                    continue;
                }
                loadSegments++;
                long fileOffset = u64(programHeader, 8);
                long virtualAddress = u64(programHeader, 16);
                long fileBytes = u64(programHeader, 32);
                long memoryBytes = u64(programHeader, 40);
                long alignment = u64(programHeader, 48);
                if (alignment < MIN_PAGE_ALIGN) {
                    throw invalidElf(libraryName, "PT_LOAD segment " + index + " p_align "
                            + Long.toUnsignedString(alignment) + " is smaller than 16384");
                }
                if ((alignment & (alignment - 1)) != 0) {
                    throw invalidElf(libraryName, "PT_LOAD segment " + index
                            + " p_align is not a power of two");
                }
                if (Long.compareUnsigned(fileBytes, memoryBytes) > 0) {
                    throw invalidElf(libraryName, "PT_LOAD segment " + index
                            + " p_filesz exceeds p_memsz");
                }
                if (Long.remainderUnsigned(virtualAddress, alignment)
                        != Long.remainderUnsigned(fileOffset, alignment)) {
                    throw invalidElf(libraryName, "PT_LOAD segment " + index
                            + " p_vaddr is not congruent to p_offset modulo p_align");
                }
            }
            if (loadSegments == 0) {
                throw invalidElf(libraryName, "missing PT_LOAD segment");
            }
            if (!engine) {
                return;
            }
            if (sectionHeaderSize != 64) {
                throw invalidElf(libraryName, "unsupported section header size " + sectionHeaderSize);
            }
            if (sectionHeaderCount != 0 && sectionHeaderOffset == 0) {
                throw invalidElf(libraryName, "missing section headers");
            }
            long sectionCount = sectionHeaderCount;
            if (sectionCount == 0) {
                if (sectionHeaderOffset == 0) {
                    throw invalidElf(libraryName, "missing section headers");
                }
                checkFileRange(sectionHeaderOffset, 64, fileSize, libraryName, "section header 0");
                byte[] sectionZero = readBytes(channel, sectionHeaderOffset, 64, "section header 0");
                sectionCount = u64(sectionZero, 32);
            }
            if (sectionCount <= 0 || sectionCount > MAX_ELF_SECTIONS
                    || sectionCount > fileSize / 64L) {
                throw invalidElf(libraryName, "invalid section count " + sectionCount);
            }
            checkFileRange(sectionHeaderOffset, sectionCount * 64L, fileSize,
                    libraryName, "section header table");
            List<Section> sections = new ArrayList<>((int) sectionCount);
            for (long index = 0; index < sectionCount; index++) {
                byte[] sectionHeader = readBytes(channel,
                        sectionHeaderOffset + index * 64L, 64, "section header " + index);
                sections.add(new Section(
                        u32(sectionHeader, 4),
                        u64(sectionHeader, 24),
                        u64(sectionHeader, 32),
                        u32(sectionHeader, 40),
                        u64(sectionHeader, 56)));
            }
            Section dynsym = null;
            Section dynamic = null;
            for (Section section : sections) {
                if (section.type == 11 && dynsym == null) {
                    dynsym = section;
                } else if (section.type == 6 && dynamic == null) {
                    dynamic = section;
                }
            }
            if (dynsym == null) {
                throw invalidElf(libraryName, "missing SHT_DYNSYM section");
            }
            if (dynamic == null) {
                throw invalidElf(libraryName, "missing SHT_DYNAMIC section");
            }
            if (dynsym.link < 0 || dynsym.link >= sections.size()) {
                throw invalidElf(libraryName, "SHT_DYNSYM string table link is out of range");
            }
            byte[] symbolTable = readSection(
                    channel, fileSize, dynsym, libraryName, "SHT_DYNSYM section");
            byte[] symbolStrings = readSection(
                    channel, fileSize, sections.get((int) dynsym.link), libraryName,
                    "dynamic symbol string table");
            if (dynsym.entsize != 0 && dynsym.entsize != 24) {
                throw invalidElf(libraryName, "unsupported SHT_DYNSYM entry size " + dynsym.entsize);
            }
            if (symbolTable.length % 24 != 0) {
                throw invalidElf(libraryName, "SHT_DYNSYM size is not a multiple of 24");
            }
            boolean foundOnCreate = false;
            boolean foundAndroidMain = false;
            for (int offset = 0; offset < symbolTable.length; offset += 24) {
                long nameOffset = u32(symbolTable, offset);
                int info = symbolTable[offset + 4] & 0xff;
                int sectionIndex = u16(symbolTable, offset + 6);
                if (sectionIndex == 0 || (info >>> 4) == 0) {
                    continue;
                }
                String name = readCString(symbolStrings, nameOffset,
                        libraryName, "dynamic symbol name");
                if (name.equals("ANativeActivity_onCreate")) {
                    foundOnCreate = true;
                } else if (name.equals("android_main")) {
                    foundAndroidMain = true;
                }
            }
            if (!foundOnCreate || !foundAndroidMain) {
                throw invalidElf(libraryName,
                        "SHT_DYNSYM is missing ANativeActivity_onCreate or android_main");
            }
            if (dynamic.link < 0 || dynamic.link >= sections.size()) {
                throw invalidElf(libraryName, "SHT_DYNAMIC string table link is out of range");
            }
            byte[] dynamicEntries = readSection(
                    channel, fileSize, dynamic, libraryName, "SHT_DYNAMIC section");
            byte[] dynamicStrings = readSection(
                    channel, fileSize, sections.get((int) dynamic.link), libraryName,
                    "dynamic string table");
            if (dynamic.entsize != 0 && dynamic.entsize != 16) {
                throw invalidElf(libraryName, "unsupported SHT_DYNAMIC entry size " + dynamic.entsize);
            }
            if (dynamicEntries.length % 16 != 0) {
                throw invalidElf(libraryName, "SHT_DYNAMIC size is not a multiple of 16");
            }
            boolean needsCxx = false;
            for (int offset = 0; offset < dynamicEntries.length; offset += 16) {
                long tag = u64(dynamicEntries, offset);
                long value = u64(dynamicEntries, offset + 8);
                if (tag == 0) {
                    break;
                }
                if (tag == 1) {
                    String needed = readCString(dynamicStrings, value,
                            libraryName, "DT_NEEDED name");
                    if (needed.equals(CXX)) {
                        needsCxx = true;
                    }
                }
            }
            if (!needsCxx) {
                throw invalidElf(libraryName, "DT_NEEDED is missing " + CXX);
            }
        }
    }

    private static byte[] readSection(
            FileChannel channel, long fileSize, Section section, String libraryName, String description)
            throws IOException {
        checkFileRange(section.offset, section.size, fileSize, libraryName, description);
        if (section.size > MAX_ELF_SECTION_BYTES) {
            throw invalidElf(libraryName, description + " is too large");
        }
        return readBytes(channel, section.offset, (int) section.size, description);
    }

    private static void checkFileRange(
            long offset, long length, long fileSize, String libraryName, String description) {
        if (offset < 0 || length < 0 || offset > fileSize || length > fileSize - offset) {
            throw invalidElf(libraryName, description + " is outside the file");
        }
    }

    private static byte[] readBytes(FileChannel channel, long offset, int length, String description)
            throws IOException {
        byte[] buffer = new byte[length];
        ByteBuffer target = ByteBuffer.wrap(buffer);
        long position = offset;
        while (target.hasRemaining()) {
            int read = channel.read(target, position);
            if (read <= 0) {
                throw new IOException("Unexpected end of file while reading " + description);
            }
            position += read;
        }
        return buffer;
    }

    private static String readCString(byte[] table, long offset, String libraryName, String description) {
        if (offset < 0 || offset >= table.length) {
            throw invalidElf(libraryName, description + " offset is out of range");
        }
        int start = (int) offset;
        int end = start;
        while (end < table.length && table[end] != 0) {
            end++;
        }
        if (end >= table.length) {
            throw invalidElf(libraryName, "unterminated " + description);
        }
        return new String(table, start, end - start, StandardCharsets.ISO_8859_1);
    }

    private static int u16(byte[] bytes, int offset) {
        return (bytes[offset] & 0xff) | ((bytes[offset + 1] & 0xff) << 8);
    }

    private static long u32(byte[] bytes, int offset) {
        return (bytes[offset] & 0xffL)
                | ((bytes[offset + 1] & 0xffL) << 8)
                | ((bytes[offset + 2] & 0xffL) << 16)
                | ((bytes[offset + 3] & 0xffL) << 24);
    }

    private static long u64(byte[] bytes, int offset) {
        long value = 0;
        for (int index = 7; index >= 0; index--) {
            value = (value << 8) | (bytes[offset + index] & 0xffL);
        }
        return value;
    }

    private static GradleException invalidElf(String libraryName, String reason) {
        return new GradleException("Invalid " + libraryName + " for ocs2 Android runtime: " + reason);
    }

    private static final class Section {
        final long type;
        final long offset;
        final long size;
        final long link;
        final long entsize;

        Section(long type, long offset, long size, long link, long entsize) {
            this.type = type;
            this.offset = offset;
            this.size = size;
            this.link = link;
            this.entsize = entsize;
        }
    }

    private static final class ResolvedPins {
        final String release;
        final String engineSha;
        final String cxxSha;
        final String commit;

        ResolvedPins(String release, String engineSha, String cxxSha, String commit) {
            this.release = release;
            this.engineSha = engineSha;
            this.cxxSha = cxxSha;
            this.commit = commit;
        }
    }

    private static final class BuildInfo {
        final String commit;
        final String text;

        BuildInfo(String commit, String text) {
            this.commit = commit;
            this.text = text;
        }
    }
}
