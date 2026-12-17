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
 * into a private temporary file that lives until the JVM exits and is reused while the volumes are
 * unchanged.
 */
final class VolumeSet {
    private static final Pattern NUMBERED = Pattern.compile("(?i)^(.+)\\.(\\d{3,})$");
    private static final Pattern RAR_PART = Pattern.compile("(?i)^(.+)\\.part(\\d+)\\.rar$");
    private static final Pattern RAR_OLD = Pattern.compile("(?i)^(.+)\\.([rs])(\\d{2})$");

    private record Joined(Path file, List<String> signature) {}

    private static final Map<Path, Joined> CACHE = new HashMap<>();

    private VolumeSet() {}

    /** True for names that denote a volume of a set (not an ordinary single file). */
    static boolean isVolumeName(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        Matcher numbered = NUMBERED.matcher(lower);
        if (numbered.matches()) return ArchiveEngine.readableName(numbered.group(1));
        return RAR_PART.matcher(lower).matches() || RAR_OLD.matcher(lower).matches();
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
                    directory,
                    volumes(directory, m.group(1), "", width, 1),
                    m.group(1),
                    cancel);
        }
        m = RAR_PART.matcher(name);
        if (m.matches()) {
            int width = m.group(2).length();
            return join(
                    directory,
                    volumes(directory, m.group(1) + ".part", ".rar", width, 1),
                    m.group(1) + ".rar",
                    cancel);
        }
        m = RAR_OLD.matcher(name);
        if (m.matches()) return join(directory, oldRar(directory, m.group(1)), m.group(1) + ".rar", cancel);
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".rar")
                && Files.isRegularFile(
                        directory.resolve(name.substring(0, name.length() - 4) + ".r00"))) {
            String base = name.substring(0, name.length() - 4);
            return join(directory, oldRar(directory, base), name, cancel);
        }
        return source;
    }

    /** Old RAR naming: base.rar, base.r00 ... base.r99, base.s00 ... */
    private static List<Path> oldRar(Path directory, String base) throws IOException {
        Path first = find(directory, base + ".rar");
        if (first == null) throw new IOException("缺少第一分卷：" + base + ".rar");
        List<Path> result = new ArrayList<>(List.of(first));
        for (int i = 0; ; i++) {
            char letter = i < 100 ? 'r' : 's';
            Path next = find(directory, String.format("%s.%c%02d", base, letter, i % 100));
            if (next == null) {
                if (i + 1 < 400
                        && find(directory, String.format("%s.%c%02d", base, (i + 1) < 100 ? 'r' : 's', (i + 1) % 100))
                                != null)
                    throw new IOException("缺少分卷：" + String.format("%s.%c%02d", base, letter, i % 100));
                return result;
            }
            result.add(next);
        }
    }

    /** Case-insensitive lookup of one sibling file name. */
    private static Path find(Path directory, String name) throws IOException {
        Path direct = directory.resolve(name);
        if (Files.isRegularFile(direct)) return direct;
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory)) {
            for (Path candidate : entries)
                if (candidate.getFileName().toString().equalsIgnoreCase(name)
                        && Files.isRegularFile(candidate)) return candidate;
        }
        return null;
    }

    private static List<Path> volumes(
            Path directory, String prefix, String suffix, int width, int start)
            throws IOException {
        String dot = suffix.isEmpty() ? "." : "";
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
                            + Files.getLastModifiedTime(volume).toMillis());
        Path key = volumes.getFirst().toAbsolutePath().normalize();
        Joined cached = CACHE.get(key);
        if (cached != null && cached.signature.equals(signature) && Files.isRegularFile(cached.file))
            return cached.file;
        if (cached != null) {
            Files.deleteIfExists(cached.file);
            Files.deleteIfExists(cached.file.getParent());
        }
        Path folder = Files.createTempDirectory("onezip-volumes-");
        Path target = folder.resolve(joinedName);
        folder.toFile().deleteOnExit();
        target.toFile().deleteOnExit();
        boolean done = false;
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
     * Splits a finished archive into {@code archive.001, archive.002, ...} of at most {@code size}
     * bytes and removes the single file. Existing volumes are never overwritten.
     */
    static List<Path> split(Path archive, long size, BooleanSupplier cancel) throws IOException {
        if (size < 64 * 1024) throw new IllegalArgumentException("分卷大小至少為 64 KiB");
        long total = Files.size(archive);
        long count = Math.max(1, Math.ceilDiv(total, size));
        if (count > 999_999) throw new IOException("分卷數量過多");
        int width = Math.max(3, Long.toString(count).length());
        List<Path> volumes = new ArrayList<>();
        for (long i = 1; i <= count; i++)
            volumes.add(
                    archive.resolveSibling(
                            archive.getFileName() + "." + String.format(Locale.ROOT, "%0" + width + "d", i)));
        for (Path volume : volumes)
            if (Files.exists(volume, LinkOption.NOFOLLOW_LINKS))
                throw new FileAlreadyExistsException(volume.toString());
        List<Path> written = new ArrayList<>();
        boolean done = false;
        try (InputStream in = Files.newInputStream(archive)) {
            byte[] buffer = new byte[1 << 20];
            for (Path volume : volumes) {
                long remaining = Math.min(size, total);
                total -= remaining;
                try (OutputStream out = Files.newOutputStream(volume, StandardOpenOption.CREATE_NEW)) {
                    written.add(volume);
                    while (remaining > 0) {
                        ReadSupport.check(cancel);
                        int n = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                        if (n < 0) throw new IOException("來源檔案在分卷期間改變");
                        out.write(buffer, 0, n);
                        remaining -= n;
                    }
                }
            }
            done = true;
        } finally {
            if (!done) for (Path volume : written) Files.deleteIfExists(volume);
        }
        Files.delete(archive);
        return List.copyOf(volumes);
    }
}
