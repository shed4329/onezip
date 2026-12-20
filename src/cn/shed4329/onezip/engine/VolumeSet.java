package cn.shed4329.onezip.engine;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Multi-volume archive sets. Raw numbered volumes ({@code name.7z.001, .002, ...}, as produced by
 * 7-Zip and by {@link #split}) and RAR volume sets ({@code name.part1.rar} or {@code name.rar,
 * .r00, .r01, ...}) are presented to the readers as one ordinary file. The volumes are joined
 * into a private temporary file that lives until the JVM exits. A joined file is reused while the
 * volumes look unchanged (names, sizes, modification times and a digest of the first and last
 * bytes of every volume); it is never deleted earlier, because a running operation, including
 * its worker readers, may still be reading it.
 */
final class VolumeSet {
    private static final Pattern NUMBERED = Pattern.compile("(?i)^(.+)\\.(\\d{3,})$");
    private static final Pattern RAR_PART = Pattern.compile("(?i)^(.+)\\.part(\\d+)\\.rar$");
    private static final Pattern RAR_OLD = Pattern.compile("(?i)^(.+)\\.([rs])(\\d{2})$");

    /** Old-style RAR names run .rar, .r00 ... .r99, .s00 ... .s99. */
    private static final int OLD_RAR_VOLUMES = 200;

    private record Joined(Path file, List<String> signature) {}

    private static final Map<Path, Joined> CACHE = new HashMap<>();

    /** In-JVM guard complementing OS {@link java.nio.channels.FileLock} (which is per-process). */
    private static final Set<Path> ACTIVE_SPLIT_LOCKS =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    private VolumeSet() {}

    /** True for names that denote a volume of a set (not an ordinary single file). */
    static boolean isVolumeName(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        Matcher numbered = NUMBERED.matcher(lower);
        if (numbered.matches()) return ArchiveEngine.readableName(numbered.group(1));
        return RAR_PART.matcher(lower).matches() || RAR_OLD.matcher(lower).matches();
    }

    /** Strips a raw numbered volume suffix ({@code .001}) to expose the underlying archive name. */
    static String baseArchiveName(String name) {
        if (name == null) return "";
        Matcher numbered = NUMBERED.matcher(name);
        if (numbered.matches() && ArchiveEngine.readableName(numbered.group(1)))
            return numbered.group(1);
        return name;
    }

    /**
     * Deterministic, bounded-length, case-folded reusable lock path in {@code java.io.tmpdir}. Lock
     * files are never unlinked so concurrent processes always synchronize on the same inode.
     */
    static Path splitLockPath(Path volumeBase) throws IOException {
        Path normalized = volumeBase.toAbsolutePath().normalize();
        Path parent = normalized.getParent();
        Path canonicalParent = parent;
        if (parent != null && Files.exists(parent)) {
            try {
                canonicalParent = parent.toRealPath();
            } catch (IOException ignored) {
            }
        }
        String key =
                (canonicalParent == null ? "" : canonicalParent.toString().toLowerCase(Locale.ROOT))
                        + "|"
                        + normalized.getFileName().toString().toLowerCase(Locale.ROOT);
        try {
            byte[] hash =
                    java.security.MessageDigest.getInstance("SHA-256")
                            .digest(key.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            String hex = HexFormat.of().formatHex(hash).substring(0, 32);
            Path lockDir = Path.of(System.getProperty("java.io.tmpdir"), "onezip-split-locks");
            Files.createDirectories(lockDir);
            return lockDir.resolve("split-" + hex + ".lock");
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IOException(impossible);
        }
    }

    /** Returns {@code source} itself, or a joined single-file view when it belongs to a volume set. */
    static Path resolve(Path source, BooleanSupplier cancel) throws IOException {
        if (source == null || source.getFileName() == null) return source;
        Path absolute = source.toAbsolutePath().normalize();
        String name = absolute.getFileName().toString();
        Path directory = absolute.getParent();
        Matcher m = NUMBERED.matcher(name);
        if (m.matches() && ArchiveEngine.readableName(m.group(1))) {
            int width = m.group(2).length();
            return join(
                    directory, volumes(directory, m.group(1), "", 3, width, 1), m.group(1), cancel);
        }
        m = RAR_PART.matcher(name);
        if (m.matches()) {
            int width = m.group(2).length();
            return join(
                    directory,
                    volumes(directory, m.group(1) + ".part", ".rar", 1, width, 1),
                    m.group(1) + ".rar",
                    cancel);
        }
        m = RAR_OLD.matcher(name);
        if (m.matches())
            return join(directory, oldRar(directory, m.group(1), cancel), m.group(1) + ".rar", cancel);
        if (name.toLowerCase(Locale.ROOT).endsWith(".rar")) {
            String base = name.substring(0, name.length() - 4);
            // Same case-insensitive lookup as when the set is opened from one of its .rNN volumes.
            if (find(directory, base + ".r00") != null)
                return join(directory, oldRar(directory, base, cancel), name, cancel);
        }
        return source;
    }

    /** Old RAR naming: base.rar, base.r00 ... base.r99, base.s00 ... base.s99. */
    private static List<Path> oldRar(Path directory, String base, BooleanSupplier cancel)
            throws IOException {
        Path first = find(directory, base + ".rar");
        if (first == null) throw new IOException("缺少第一分卷：" + base + ".rar");
        List<Path> result = new ArrayList<>(List.of(first));
        for (int i = 0; i < OLD_RAR_VOLUMES; i++) {
            ReadSupport.check(cancel);
            Path next = find(directory, oldName(base, i));
            if (next == null) {
                if (i + 1 < OLD_RAR_VOLUMES && find(directory, oldName(base, i + 1)) != null)
                    throw new IOException("缺少分卷：" + oldName(base, i));
                return result;
            }
            result.add(next);
        }
        return result;
    }

    private static String oldName(String base, int index) {
        return String.format(Locale.ROOT, "%s.%c%02d", base, index < 100 ? 'r' : 's', index % 100);
    }

    /** Case-insensitive lookup of one sibling file name using {@link Locale#ROOT} folding. */
    private static Path find(Path directory, String name) throws IOException {
        Path direct = directory.resolve(name);
        if (Files.isRegularFile(direct)) return direct;
        String lower = name.toLowerCase(Locale.ROOT);
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory)) {
            for (Path candidate : entries)
                if (candidate.getFileName().toString().toLowerCase(Locale.ROOT).equals(lower)
                        && Files.isRegularFile(candidate)) return candidate;
        }
        return null;
    }

    private static List<Path> volumes(
            Path directory, String prefix, String suffix, int minWidth, int requestedWidth, int start)
            throws IOException {
        String dot = suffix.isEmpty() ? "." : "";
        // Determine the padding width from the actual first volume so opening .1000 or .part10.rar
        // still finds .001 or .part1.rar.
        int width = requestedWidth;
        String firstNumber = String.format(Locale.ROOT, "%0" + width + "d", start);
        if (find(directory, prefix + dot + firstNumber + suffix) == null) {
            for (int w = minWidth; w < requestedWidth; w++) {
                String candidate = String.format(Locale.ROOT, "%0" + w + "d", start);
                if (find(directory, prefix + dot + candidate + suffix) != null) {
                    width = w;
                    break;
                }
            }
        }
        List<Path> result = new ArrayList<>();
        for (int i = start; ; i++) {
            String number = String.format(Locale.ROOT, "%0" + width + "d", i);
            Path volume = find(directory, prefix + dot + number + suffix);
            if (volume == null) {
                if (result.isEmpty())
                    throw new IOException("缺少第一分卷：" + prefix + dot + number + suffix);
                String following = String.format(Locale.ROOT, "%0" + width + "d", i + 1);
                if (find(directory, prefix + dot + following + suffix) != null)
                    throw new IOException("缺少分卷：" + prefix + dot + number + suffix);
                return result;
            }
            result.add(volume);
        }
    }

    /** Discovers all volumes belonging to {@code source}, or returns a singleton for ordinary files. */
    static List<Path> members(Path source, BooleanSupplier cancel) throws IOException {
        if (source == null || source.getFileName() == null) return List.of();
        Path absolute = source.toAbsolutePath().normalize();
        String name = absolute.getFileName().toString();
        Path directory = absolute.getParent();
        Matcher m = NUMBERED.matcher(name);
        if (m.matches() && ArchiveEngine.readableName(m.group(1))) {
            int width = m.group(2).length();
            return volumes(directory, m.group(1), "", 3, width, 1);
        }
        m = RAR_PART.matcher(name);
        if (m.matches()) {
            int width = m.group(2).length();
            return volumes(directory, m.group(1) + ".part", ".rar", 1, width, 1);
        }
        m = RAR_OLD.matcher(name);
        if (m.matches()) return oldRar(directory, m.group(1), cancel);
        if (name.toLowerCase(Locale.ROOT).endsWith(".rar")) {
            String base = name.substring(0, name.length() - 4);
            // Same case-insensitive lookup as when the set is opened from one of its .rNN volumes.
            if (find(directory, base + ".r00") != null) return oldRar(directory, base, cancel);
        }
        return List.of(absolute);
    }

    /** Full content stamp across all members; used as background fallback if watching fails. */
    static String contentStamp(Path path, BooleanSupplier cancel) throws IOException {
        if (path == null || path.getFileName() == null || !Files.isRegularFile(path)) return "";
        List<Path> files = members(path, cancel);
        StringBuilder out = new StringBuilder();
        for (Path member : files) {
            ReadSupport.check(cancel);
            if (!Files.isRegularFile(member)) return "";
            out.append(member.toAbsolutePath())
                    .append('|')
                    .append(Files.size(member))
                    .append('|')
                    .append(Files.getLastModifiedTime(member).toMillis())
                    .append('|')
                    .append(fingerprint(member, cancel))
                    .append('\n');
        }
        return out.toString();
    }

    private static String fingerprint(Path volume, BooleanSupplier cancel) throws IOException {
        Crc32 crc = new Crc32();
        try (InputStream in = Files.newInputStream(volume)) {
            byte[] buffer = new byte[1 << 20];
            int n;
            while ((n = in.read(buffer)) != -1) {
                ReadSupport.check(cancel);
                crc.update(buffer, 0, n);
            }
        }
        return Long.toHexString(crc.value());
    }

    private static synchronized Path join(
            Path directory, List<Path> volumes, String joinedName, BooleanSupplier cancel)
            throws IOException {
        List<String> signature = new ArrayList<>();
        for (Path volume : volumes)
            signature.add(
                    volume.toAbsolutePath()
                            + "|"
                            + Files.size(volume)
                            + "|"
                            + Files.getLastModifiedTime(volume).toMillis()
                            + "|"
                            + fingerprint(volume, cancel));
        Path key = volumes.getFirst().toAbsolutePath().normalize();
        Joined cached = CACHE.get(key);
        if (cached != null && cached.signature.equals(signature) && Files.isRegularFile(cached.file))
            return cached.file;
        // A superseded joined file is left in place: operations that already obtained it (and the
        // worker readers they fork later) keep using it. All of them are removed at JVM exit.
        Path folder = Files.createTempDirectory("onezip-volumes-");
        Path target = folder.resolve(joinedName);
        folder.toFile().deleteOnExit();
        target.toFile().deleteOnExit();
        boolean done = false;
        try {
            try (OutputStream out = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW)) {
                byte[] buffer = new byte[1 << 20];
                for (Path volume : volumes)
                    try (InputStream in = Files.newInputStream(volume)) {
                        int n;
                        while ((n = in.read(buffer)) != -1) {
                            ReadSupport.check(cancel);
                            out.write(buffer, 0, n);
                        }
                    }
            }
            done = true;
        } finally {
            if (!done) {
                Files.deleteIfExists(target);
                Files.deleteIfExists(folder);
            }
        }
        CACHE.put(key, new Joined(target, List.copyOf(signature)));
        return target;
    }

    /**
     * Rejects an output name whose numbered namespace ({@code name.NNN}) already has any volume: a
     * reader opening the new first volume would append a stale higher-numbered one. Nothing is
     * removed.
     */
    static void requireNoVolumes(Path output) throws IOException {
        Path absolute = output.toAbsolutePath().normalize();
        if (absolute.getFileName() == null) return;
        String prefix = absolute.getFileName().toString().toLowerCase(Locale.ROOT) + ".";
        Path directory = absolute.getParent();
        if (directory == null || !Files.isDirectory(directory)) return;
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory)) {
            for (Path candidate : entries) {
                String name = candidate.getFileName().toString().toLowerCase(Locale.ROOT);
                if (name.startsWith(prefix) && name.substring(prefix.length()).matches("\\d{3,}"))
                    throw new FileAlreadyExistsException(candidate.toString());
            }
        }
    }

    /**
     * Splits a finished archive into {@code volumeBase.001, volumeBase.002, ...} of at most {@code
     * size} bytes and then removes the single file. Existing volumes are never overwritten. If
     * anything fails or the operation is cancelled before the single file has been removed, every
     * volume written here is deleted again and the single file stays untouched.
     */
    static List<Path> split(Path archive, Path volumeBase, long size, BooleanSupplier cancel)
            throws IOException {
        if (size < 64 * 1024) throw new IllegalArgumentException("分卷大小至少為 64 KiB");
        long total = Files.size(archive);
        long count = Math.max(1, Math.ceilDiv(total, size));
        if (count > 999_999) throw new IOException("分卷數量過多");
        int width = Math.max(3, Long.toString(count).length());
        List<Path> volumes = new ArrayList<>();
        for (long i = 1; i <= count; i++)
            volumes.add(
                    volumeBase.resolveSibling(
                            volumeBase.getFileName()
                                    + "."
                                    + String.format(Locale.ROOT, "%0" + width + "d", i)));
        // Reserve the entire case-insensitive numbered namespace for volumeBase with a bounded-
        // length OS FileLock (automatically released if the process terminates abnormally) plus an
        // in-JVM set so concurrent splits with different cases or padding widths cannot interleave.
        Path namespaceLock = splitLockPath(volumeBase);
        if (!ACTIVE_SPLIT_LOCKS.add(namespaceLock))
            throw new FileAlreadyExistsException(volumes.getFirst().toString());
        java.nio.channels.FileChannel lockChannel = null;
        java.nio.channels.FileLock lock = null;
        Path outputDir = volumeBase.toAbsolutePath().normalize().getParent();
        List<Path> tempVolumes = new ArrayList<>();
        List<Path> published = new ArrayList<>();
        boolean done = false;
        IOException primaryFailure = null;
        try {
            lockChannel =
                    java.nio.channels.FileChannel.open(
                            namespaceLock,
                            StandardOpenOption.CREATE,
                            StandardOpenOption.WRITE);
            try {
                lock = lockChannel.tryLock();
            } catch (java.nio.channels.OverlappingFileLockException busy) {
                lock = null;
            }
            if (lock == null) throw new FileAlreadyExistsException(volumes.getFirst().toString());
            requireNoVolumes(volumeBase);
            // Stage each volume in a private temp file (0600 on POSIX) so permissions match the
            // single-file staging path, then publish all volumes atomically.
            try (InputStream in = Files.newInputStream(archive)) {
                byte[] buffer = new byte[1 << 20];
                for (int i = 0; i < volumes.size(); i++) {
                    long remaining = Math.min(size, total);
                    total -= remaining;
                    Path staged = Files.createTempFile(outputDir, ".onezip-vol-", ".part");
                    tempVolumes.add(staged);
                    try (OutputStream out = Files.newOutputStream(staged)) {
                        while (remaining > 0) {
                            ReadSupport.check(cancel);
                            int n = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                            if (n < 0) throw new IOException("來源檔案在分卷期間改變");
                            out.write(buffer, 0, n);
                            remaining -= n;
                        }
                    }
                }
            }
            for (int i = 0; i < volumes.size(); i++) {
                ReadSupport.check(cancel);
                publishNoOverwrite(tempVolumes.get(i), volumes.get(i));
                published.add(volumes.get(i));
            }
            ReadSupport.check(cancel);
            Files.delete(archive);
            done = true;
        } catch (IOException ex) {
            primaryFailure = ex;
            throw ex;
        } finally {
            try {
                if (!done) {
                    for (Path staged : tempVolumes) {
                        try {
                            Files.deleteIfExists(staged);
                        } catch (IOException cleanup) {
                            if (primaryFailure != null) primaryFailure.addSuppressed(cleanup);
                        }
                    }
                    for (Path volume : published) {
                        try {
                            Files.deleteIfExists(volume);
                        } catch (IOException cleanup) {
                            if (primaryFailure != null) primaryFailure.addSuppressed(cleanup);
                        }
                    }
                }
            } finally {
                try {
                    if (lock != null && lock.isValid()) lock.release();
                } catch (IOException ignored) {
                }
                try {
                    if (lockChannel != null) lockChannel.close();
                } catch (IOException ignored) {
                }
                // Keep the reusable lock file in place; unlinking it could let another process
                // create a second inode and bypass mutual exclusion while a waiter is acquiring it.
                ACTIVE_SPLIT_LOCKS.remove(namespaceLock);
            }
        }
        return List.copyOf(volumes);
    }

    /** Atomically publishes {@code staged} to {@code target} without ever overwriting an existing file. */
    private static void publishNoOverwrite(Path staged, Path target) throws IOException {
        try {
            Files.createLink(target, staged);
            Files.deleteIfExists(staged);
        } catch (UnsupportedOperationException noHardLinks) {
            Files.move(staged, target);
        }
    }
}
