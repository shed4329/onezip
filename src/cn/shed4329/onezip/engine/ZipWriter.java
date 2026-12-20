package cn.shed4329.onezip.engine;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** ZIP/ZIP64 container writer with our DEFLATE, CRC32 and AE-2 framing. */
final class ZipWriter implements AutoCloseable {
    private record Entry(
            byte[] name,
            byte[] extra,
            boolean directory,
            int flags,
            int method,
            long crc,
            long size,
            long packed,
            long offset,
            int time,
            int date,
            boolean zip64) {}

    /**
     * Entries at least this large (4 GiB - 1 MiB) get a ZIP64 local header and 8-byte data
     * descriptor. Because the compressed size is not known when writing the local header,
     * incompressible data close to 4 GiB (DEFLATE stored-block worst-case expansion is ~330 KiB
     * plus 28 bytes for AES) would otherwise overflow the 32-bit descriptor. JDK 21's {@code
     * ZipInputStream} only expects an 8-byte descriptor when actual uncompressed or compressed
     * bytes exceed 4 GiB, so entries in {@code [0xFFF00000, 0xFFFFFFFF]} whose packed size stays
     * under 4 GiB require a central-directory reader such as {@code ZipFile}.
     */
    static final long ZIP64_ENTRY = 0xFFF00000L;

    private static final long U32 = 0xffffffffL;

    private long zip64Threshold = ZIP64_ENTRY;

    /** Test hook: lowers the size from which entries use ZIP64 headers. */
    ZipWriter zip64Threshold(long threshold) {
        zip64Threshold = threshold;
        return this;
    }

    private final OutputStream out;
    private final List<Entry> entries = new ArrayList<>();
    private final int level;
    private final char[] password;
    private final DeflateEncoder.Workspace workspace;
    private final ZipCompressionPool pool;
    private long position;
    private boolean finished;

    ZipWriter(Path path, int level, char[] password) throws IOException {
        this(path, level, password, (ZipCompressionPool) null);
    }

    ZipWriter(Path path, int level, char[] password, ZipCompressionPool pool) throws IOException {
        this(ArchiveIo.output(path, true), level, password, new DeflateEncoder.Workspace(), pool);
    }

    ZipWriter(Path path, int level, char[] password, DeflateEncoder.Workspace workspace)
            throws IOException {
        this(ArchiveIo.output(path, true), level, password, workspace, null);
    }

    ZipWriter(OutputStream raw, int level, char[] password, DeflateEncoder.Workspace workspace) {
        this(raw, level, password, workspace, null);
    }

    private ZipWriter(
            OutputStream raw,
            int level,
            char[] password,
            DeflateEncoder.Workspace workspace,
            ZipCompressionPool pool) {
        this.workspace = workspace;
        this.pool = pool;
        out =
                new OutputStream() {
                    public void write(int b) throws IOException {
                        raw.write(b);
                        ++position;
                    }

                    public void write(byte[] b, int o, int n) throws IOException {
                        raw.write(b, o, n);
                        position += n;
                    }

                    public void flush() throws IOException {
                        raw.flush();
                    }

                    public void close() throws IOException {
                        raw.close();
                    }
                };
        this.level = level;
        this.password = password == null ? new char[0] : password.clone();
    }

    private void emit(BinaryWriter b) throws IOException {
        b.to(out);
    }

    /** A closed one-entry local record + payload + descriptor, without a central directory. */
    record Fragment(ChunkedOutputStream bytes, Entry entry) {}

    Fragment fragment(ChunkedOutputStream bytes) throws IOException {
        if (entries.size() != 1 || finished)
            throw new IOException("Expected one completed ZIP entry");
        bytes.close();
        return new Fragment(bytes, entries.getFirst());
    }

    void append(Fragment fragment) throws IOException {
        if (finished) throw new IOException("ZIP writer already finished");
        Entry e = fragment.entry;
        long offset = position;
        fragment.bytes.writeTo(out);
        entries.add(
                new Entry(
                        e.name,
                        e.extra,
                        e.directory,
                        e.flags,
                        e.method,
                        e.crc,
                        e.size,
                        e.packed,
                        offset,
                        e.time,
                        e.date,
                        e.zip64));
    }

    OutputStream begin(String name, boolean directory, long size) throws IOException {
        return begin(name, directory, size, null);
    }

    OutputStream begin(String name, boolean directory, long size, ArchiveTimes times)
            throws IOException {
        if (finished) throw new IOException("ZIP writer already finished");
        boolean zip64 = size >= zip64Threshold;
        byte[] bytes = name.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 65535) throw new IOException("ZIP entry name too long");
        boolean encrypted = !directory && password.length != 0;
        int actual = directory || level == 0 ? 0 : 8,
                method = encrypted ? 99 : actual,
                flags = 0x808 | (encrypted ? 1 : 0);
        BinaryWriter extra = new BinaryWriter();
        var localTime =
                times == null ? java.time.LocalDateTime.of(1980, 1, 1, 0, 0) : times.dosLocal();
        int dosTime =
                (localTime.getHour() << 11)
                        | (localTime.getMinute() << 5)
                        | (localTime.getSecond() / 2);
        int dosDate =
                ((localTime.getYear() - 1980) << 9)
                        | (localTime.getMonthValue() << 5)
                        | localTime.getDayOfMonth();
        if (times != null) times.appendZipExtra(extra);
        if (encrypted) {
            extra.le(0x9901, 2);
            extra.le(7, 2);
            extra.le(2, 2);
            extra.write('A');
            extra.write('E');
            extra.write(3);
            extra.le(actual, 2);
        }
        byte[] ex = extra.toByteArray();
        long offset = position;
        BinaryWriter local = new BinaryWriter();
        local.le(0x04034b50, 4);
        local.le(zip64 ? 45 : 20, 2);
        local.le(flags, 2);
        local.le(method, 2);
        local.le(dosTime, 2);
        local.le(dosDate, 2);
        if (zip64) {
            local.le(0, 4);
            local.le(U32, 4);
            local.le(U32, 4);
        } else local.le(0, 12);
        local.le(bytes.length, 2);
        local.le(ex.length + (zip64 ? 20 : 0), 2);
        local.append(bytes);
        local.append(ex);
        if (zip64) {
            local.le(1, 2);
            local.le(16, 2);
            local.le(0, 16);
        }
        emit(local);
        return new OutputStream() {
            final long start = position;
            final Crc32 crc = new Crc32();
            final ZipAesOutputStream aes = encrypted ? new ZipAesOutputStream(out, password) : null;
            final OutputStream sink = aes == null ? out : aes;
            final DeflateOutputStream encoder =
                    actual == 8
                            ? new DeflateOutputStream(sink, level, pool, size, workspace)
                            : null;
            long written;
            boolean closed;

            public void write(int b) throws IOException {
                if (closed) throw new IOException("ZIP entry closed");
                if (encoder != null) encoder.write(b);
                else sink.write(b);
                crc.update(b);
                written++;
            }

            public void write(byte[] b, int o, int n) throws IOException {
                if (closed) throw new IOException("ZIP entry closed");
                if (encoder != null) encoder.write(b, o, n);
                else sink.write(b, o, n);
                crc.update(b, o, n);
                written += n;
            }

            public void close() throws IOException {
                if (closed) return;
                if (encoder != null) encoder.finish();
                if (aes != null) aes.finish();
                long packed = position - start;
                if (written != size || (!zip64 && packed >= U32))
                    throw new IOException("來源大小已改變或壓縮後超出預期: " + name);
                long checksum = encrypted ? 0 : crc.value();
                BinaryWriter dd = new BinaryWriter();
                dd.le(0x08074b50, 4);
                dd.le(checksum, 4);
                dd.le(packed, zip64 ? 8 : 4);
                dd.le(written, zip64 ? 8 : 4);
                emit(dd);
                entries.add(
                        new Entry(
                                bytes, ex, directory, flags, method, checksum, written, packed,
                                offset, dosTime, dosDate, zip64));
                closed = true;
            }
        };
    }

    void finish() throws IOException {
        if (finished) return;
        long start = position;
        for (Entry e : entries) {
            boolean bigSize = e.size >= U32, bigPacked = e.packed >= U32, bigOffset = e.offset >= U32;
            BinaryWriter z = new BinaryWriter();
            if (bigSize) z.le(e.size, 8);
            if (bigPacked) z.le(e.packed, 8);
            if (bigOffset) z.le(e.offset, 8);
            int extraLength = e.extra.length + (z.size() == 0 ? 0 : 4 + z.size());
            int version = e.zip64 || z.size() != 0 ? 45 : 20;
            BinaryWriter c = new BinaryWriter();
            c.le(0x02014b50, 4);
            c.le(version, 2);
            c.le(version, 2);
            c.le(e.flags, 2);
            c.le(e.method, 2);
            c.le(e.time, 2);
            c.le(e.date, 2);
            c.le(e.crc, 4);
            c.le(bigPacked ? U32 : e.packed, 4);
            c.le(bigSize ? U32 : e.size, 4);
            c.le(e.name.length, 2);
            c.le(extraLength, 2);
            c.le(0, 6);
            c.le(e.directory ? 0x10 : 0, 4);
            c.le(bigOffset ? U32 : e.offset, 4);
            c.append(e.name);
            c.append(e.extra);
            if (z.size() != 0) {
                c.le(1, 2);
                c.le(z.size(), 2);
                c.append(z.toByteArray());
            }
            emit(c);
        }
        long size = position - start;
        long count = entries.size();
        if (count >= 0xffff || size >= U32 || start >= U32) {
            BinaryWriter z = new BinaryWriter();
            z.le(0x06064b50, 4);
            z.le(44, 8);
            z.le(45, 2);
            z.le(45, 2);
            z.le(0, 4);
            z.le(0, 4);
            z.le(count, 8);
            z.le(count, 8);
            z.le(size, 8);
            z.le(start, 8);
            z.le(0x07064b50, 4);
            z.le(0, 4);
            z.le(position, 8);
            z.le(1, 4);
            emit(z);
        }
        BinaryWriter end = new BinaryWriter();
        end.le(0x06054b50, 4);
        end.le(0, 4);
        end.le(count >= 0xffff ? 0xffff : count, 2);
        end.le(count >= 0xffff ? 0xffff : count, 2);
        end.le(size >= U32 ? U32 : size, 4);
        end.le(start >= U32 ? U32 : start, 4);
        end.le(0, 2);
        emit(end);
        finished = true;
    }

    public void close() throws IOException {
        Arrays.fill(password, '\0');
        out.close();
    }
}
