package cn.shed4329.onezip.engine;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.Locale;
import java.util.function.BooleanSupplier;

/** Optional archive-wide creator hints; explicit charset choices take precedence in the UI. */
public final class ZipFilenameEncoding {
    private ZipFilenameEncoding() {}

    /** Uses the fallback for mixed legacy creators, invalid Unix UTF-8, and non-ZIP formats. */
    public static Charset detect(
            Path path, Charset fallback, boolean mac, boolean unix, BooleanSupplier cancelled)
            throws IOException {
        if ((!mac && !unix)
                || !path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip"))
            return fallback;
        try (var reader = new ZipArchiveReader(path, null, cancelled, fallback)) {
            return reader.suggestedCharset(mac, unix);
        }
    }
}
