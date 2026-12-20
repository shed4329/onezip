package cn.shed4329.onezip.engine;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 7z AES-256 encoder: SHA-256 iterative KDF over salt, UTF-16LE password and a 64-bit counter,
 * then AES-CBC with a zero-padded final block. It is the exact inverse of {@link
 * SevenZAesInputStream}. The underlying stream is never closed here.
 */
final class SevenZAesOutputStream extends OutputStream {
    /** 2^19 rounds is the 7-Zip default. */
    static final int CYCLES = 19;

    static final int SALT_SIZE = 16, IV_SIZE = 16;

    private final OutputStream out;
    private final Cipher aes;
    private final byte[] buffer = new byte[65536];
    private int used;
    private long plain;
    private boolean finished;

    SevenZAesOutputStream(OutputStream out, byte[] key, byte[] iv) throws IOException {
        this.out = out;
        try {
            aes = Cipher.getInstance("AES/CBC/NoPadding");
            aes.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        } catch (GeneralSecurityException e) {
            throw new IOException("無法初始化 7z AES", e);
        }
    }

    /** Derives the 32-byte key; the caller wipes it when the archive is complete. */
    static byte[] deriveKey(byte[] salt, char[] password, int cycles, java.util.function.BooleanSupplier cancel)
            throws IOException {
        ByteBuffer encoded = StandardCharsets.UTF_16LE.encode(CharBuffer.wrap(password));
        byte[] passwordBytes = new byte[encoded.remaining()];
        encoded.get(passwordBytes);
        if (encoded.hasArray()) Arrays.fill(encoded.array(), (byte) 0);
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            byte[] counter = new byte[8];
            for (long i = 0, n = 1L << cycles; i < n; i++) {
                if ((i & 4095) == 0) ReadSupport.check(cancel);
                hash.update(salt);
                hash.update(passwordBytes);
                hash.update(counter);
                for (int j = 0; j < 8; j++) if (++counter[j] != 0) break;
            }
            return hash.digest();
        } catch (GeneralSecurityException e) {
            throw new IOException("無法初始化 7z AES", e);
        } finally {
            Arrays.fill(passwordBytes, (byte) 0);
        }
    }

    /** Coder properties: cycles byte, size nibbles, salt, IV (the layout parsed by the reader). */
    static byte[] properties(byte[] salt, byte[] iv) {
        byte[] p = new byte[2 + salt.length + iv.length];
        p[0] = (byte) (0xC0 | CYCLES);
        p[1] = (byte) (((salt.length - 1) << 4) | (iv.length - 1));
        System.arraycopy(salt, 0, p, 2, salt.length);
        System.arraycopy(iv, 0, p, 2 + salt.length, iv.length);
        return p;
    }

    @Override
    public void write(int b) throws IOException {
        write(new byte[] {(byte) b}, 0, 1);
    }

    @Override
    public void write(byte[] b, int o, int n) throws IOException {
        java.util.Objects.checkFromIndexSize(o, n, b.length);
        if (finished) throw new IOException("7z AES stream finished");
        while (n > 0) {
            int k = Math.min(n, buffer.length - used);
            System.arraycopy(b, o, buffer, used, k);
            used += k;
            o += k;
            n -= k;
            plain += k;
            if (used == buffer.length) flushBlocks();
        }
    }

    private void flushBlocks() throws IOException {
        if (used == 0) return;
        out.write(aes.update(buffer, 0, used));
        used = 0;
    }

    /** Pads the last block with zeros and returns the plaintext length (before padding). */
    long finish() throws IOException {
        if (!finished) {
            if (used % 16 != 0) {
                int pad = 16 - used % 16;
                Arrays.fill(buffer, used, used + pad, (byte) 0);
                used += pad;
            }
            flushBlocks();
            Arrays.fill(buffer, (byte) 0);
            finished = true;
        }
        return plain;
    }

    long plainLength() {
        return plain;
    }

    @Override
    public void close() throws IOException {
        finish();
    }
}
