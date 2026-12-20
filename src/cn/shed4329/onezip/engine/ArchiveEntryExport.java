package cn.shed4329.onezip.engine;

import java.io.*;
import java.nio.charset.Charset;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Locale;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/** Exports one verified archive file into a new private directory for an external viewer. */
public final class ArchiveEntryExport {
    /** Default maximum extracted file size for interactive opening. */
    public static final long MAX_BYTES = 128L * 1024 * 1024;

    private ArchiveEntryExport() {}

    /**
     * Resolves a volume set once so a batch of {@link #export} calls shares one verified joined
     * snapshot instead of re-fingerprinting all volumes on every entry.
     *
     * @param archive archive path (single file or any member of a volume set)
     * @param cancelled optional cooperative cancellation predicate
     * @return {@code archive} itself or the joined single-file view for a volume set
     * @throws IOException if resolving or joining volumes fails or is cancelled
     */
    public static Path resolveArchive(Path archive, BooleanSupplier cancelled) throws IOException {
        Objects.requireNonNull(archive);
        return VolumeSet.resolve(archive, cancelled);
    }

    /**
     * Returns all filesystem members belonging to {@code archive} (a singleton for ordinary
     * archives, or every volume in order for a multi-volume set) without reading file payloads.
     *
     * @param archive archive path (single file or any volume of a set)
     * @param cancelled optional cooperative cancellation predicate
     * @return immutable list of member paths
     * @throws IOException if discovering volume members fails or is cancelled
     */
    public static java.util.List<Path> archiveMembers(Path archive, BooleanSupplier cancelled)
            throws IOException {
        Objects.requireNonNull(archive);
        return java.util.List.copyOf(VolumeSet.members(archive, cancelled));
    }

    /**
     * Computes a full content stamp across {@code archive} and all of its volume members. Intended
     * for background verification when filesystem watching is unavailable.
     *
     * @param archive archive path (single file or any volume of a set)
     * @param cancelled optional cooperative cancellation predicate
     * @return opaque content stamp, or empty if the archive is missing
     * @throws IOException if reading metadata or volume contents fails or is cancelled
     */
    public static String contentStamp(Path archive, BooleanSupplier cancelled) throws IOException {
        Objects.requireNonNull(archive);
        return VolumeSet.contentStamp(archive, cancelled);
    }

    /** Uses the default interactive size limit; see the explicit-limit overload. */
    public static Path export(
            Path archive,
            ArchiveEngine.ArchiveItem selected,
            Path freshDirectory,
            Charset charset,
            char[] password,
            BooleanSupplier cancelled)
            throws IOException {
        return export(archive, selected, freshDirectory, charset, password, cancelled, MAX_BYTES);
    }

    /**
     * Exports only the selected file, preserving its basename without recreating archive parents.
     *
     * <p>The destination directory must not exist and its parent must exist without symbolic links.
     * Duplicate entry names and changed entry sizes are rejected. Decoders verify the selected
     * payload before success; failure removes only this operation's file and directory. The caller
     * owns the supplied password and the successful temporary output's lifetime.
     *
     * <p>Solid archives may decode other entries without writing them; 7z consumes the selected
     * file's complete solid group to validate its folder checksum. Framed streams require a private
     * decoded spool; that spool is bounded to the file limit plus 16 MiB of container overhead. No
     * existing destination is overwritten. This does not provide a filesystem snapshot against a
     * concurrent process changing the archive or destination parents.
     *
     * @param maxBytes maximum uncompressed size of the selected file, including zero for empty
     *     files
     * @return the complete verified file in the newly created directory
     * @throws IOException if selection, path, format, size, integrity or cancellation checks fail
     */
    public static Path export(
            Path archive,
            ArchiveEngine.ArchiveItem selected,
            Path freshDirectory,
            Charset charset,
            char[] password,
            BooleanSupplier cancelled,
            long maxBytes)
            throws IOException {
        Objects.requireNonNull(archive);
        Objects.requireNonNull(selected);
        Objects.requireNonNull(charset);
        if (maxBytes < 0) throw new IllegalArgumentException("Negative export size limit");
        ReadSupport.check(cancelled);
        if (selected.directory()) throw new IOException("Select a file to open");
        if (selected.size() < 0 || selected.size() > maxBytes)
            throw new IOException("Selected file exceeds the opening size limit");
        String basename = basename(selected.name());
        Path directory = freshDirectory.toAbsolutePath().normalize();
        Path output;
        try {
            output = directory.resolve(basename);
        } catch (InvalidPathException invalid) {
            throw new IOException("Invalid archive filename", invalid);
        }
        boolean created = false;
        boolean fileCreated = false;
        try {
            try (ArchiveReader reader =
                    openReader(archive, charset, password, cancelled, maxBytes)) {
                ArchiveReader.Entry found = null;
                for (var entry : reader.entries()) {
                    ReadSupport.check(cancelled);
                    if (entry.name().equals(selected.name())) {
                        if (found != null)
                            throw new IOException("Ambiguous duplicate archive filename");
                        found = entry;
                    }
                }
                if (found == null || found.directory())
                    throw new IOException("Archive file no longer exists");
                if (found.size() != selected.size())
                    throw new IOException("Archive changed; reopen its file list");
                prepareSolidEntry(reader, found, cancelled);
                verifyParents(directory.getParent());
                Files.createDirectory(directory);
                created = true;
                long written = 0;
                try (InputStream in = reader.open(found)) {
                    OutputStream opened =
                            Files.newOutputStream(
                                    output,
                                    StandardOpenOption.CREATE_NEW,
                                    StandardOpenOption.WRITE);
                    fileCreated = true;
                    try (OutputStream out = opened) {
                        byte[] buffer = new byte[65536];
                        int count;
                        while ((count = in.read(buffer)) != -1) {
                            ReadSupport.check(cancelled);
                            if (count > maxBytes - written || count > found.size() - written)
                                throw new IOException(
                                        "Decoded file exceeds its declared size or opening limit");
                            out.write(buffer, 0, count);
                            written += count;
                        }
                    }
                }
                if (written != found.size()) throw new EOFException("Decoded file is truncated");
                finishSolidEntry(reader, found, cancelled);
                ReadSupport.check(cancelled);
            }
            return output;
        } catch (IOException | RuntimeException | Error failure) {
            if (created) {
                if (fileCreated)
                    try {
                        Files.deleteIfExists(output);
                    } catch (IOException cleanup) {
                        failure.addSuppressed(cleanup);
                    }
                try {
                    Files.deleteIfExists(directory);
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
            throw failure;
        }
    }

    private static void prepareSolidEntry(
            ArchiveReader reader, ArchiveReader.Entry selected, BooleanSupplier cancelled)
            throws IOException {
        // RAR performs this replay inside open(); 7z exposes its solid cursor explicitly.
        if (!(reader instanceof SevenZArchiveReader)) return;
        for (var group : reader.groups()) {
            if (!group.contains(selected)) continue;
            byte[] discard = new byte[65536];
            for (var entry : group) {
                if (entry == selected) return;
                try (InputStream previous = reader.open(entry)) {
                    while (previous.read(discard) != -1) ReadSupport.check(cancelled);
                }
            }
        }
    }

    private static void finishSolidEntry(
            ArchiveReader reader, ArchiveReader.Entry selected, BooleanSupplier cancelled)
            throws IOException {
        if (!(reader instanceof SevenZArchiveReader)) return;
        for (var group : reader.groups()) {
            boolean afterSelected = false;
            byte[] discard = null;
            for (var entry : group) {
                if (entry == selected) {
                    afterSelected = true;
                } else if (afterSelected) {
                    if (discard == null) discard = new byte[65536];
                    try (InputStream remaining = reader.open(entry)) {
                        while (remaining.read(discard) != -1) ReadSupport.check(cancelled);
                    }
                }
            }
            if (afterSelected) return;
        }
    }

    private static String basename(String name) throws IOException {
        if (name == null || name.isBlank() || name.indexOf('\0') >= 0 || name.indexOf(':') >= 0)
            throw new IOException("Unsafe archive filename");
        String path = name.replace('\\', '/');
        if (path.startsWith("/") || path.endsWith("/"))
            throw new IOException("Unsafe archive filename");
        for (String part : path.split("/"))
            if (part.equals("..")) throw new IOException("Unsafe archive filename");
        String leaf = path.substring(path.lastIndexOf('/') + 1);
        if (leaf.isBlank() || leaf.equals(".")) throw new IOException("Unsafe archive filename");
        return leaf;
    }

    private static void verifyParents(Path parent) throws IOException {
        for (Path path = parent; path != null; path = path.getParent()) {
            var attributes =
                    Files.readAttributes(
                            path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isDirectory() || attributes.isSymbolicLink() || attributes.isOther())
                throw new IOException("Unsafe temporary directory parent: " + path);
        }
    }

    private static ArchiveReader openReader(
            Path archive, Charset charset, char[] password, BooleanSupplier cancelled, long limit)
            throws IOException {
        archive = VolumeSet.resolve(archive, cancelled);
        if (archive.getFileName() == null) throw new IOException("Select an archive file");
        String name = archive.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".zip"))
            return new ZipArchiveReader(archive, password, cancelled, charset);
        if (name.endsWith(".7z")) return new SevenZArchiveReader(archive, password, cancelled);
        if (name.endsWith(".rar") || name.endsWith(".rar5"))
            return new RarArchiveReader(archive, password, cancelled);
        var format = ArchiveEngine.outputFormat(name);
        if (format == ArchiveEngine.Format.TAR) return new TarArchiveReader(archive, cancelled);
        if (ArchiveEngine.tarFormat(format) || ArchiveEngine.singleStreamFormat(format)) {
            long allowance = 16L * 1024 * 1024;
            long spoolLimit =
                    limit > Long.MAX_VALUE - allowance ? Long.MAX_VALUE : limit + allowance;
            return new FramedArchiveReader(
                    archive, ArchiveEngine.tarFormat(format), format, cancelled, spoolLimit);
        }
        throw new IOException("Unsupported archive format");
    }
}
