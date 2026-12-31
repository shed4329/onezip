package cn.shed4329.onezip.engine;

import java.io.IOException;

/**
 * Password required or rejected while reading an encrypted archive. Callers can retry without
 * treating the failure as archive corruption.
 */
public final class ArchivePasswordException extends IOException {
    private static final long serialVersionUID = 1L;

    private final boolean wrongPassword;

    /**
     * @param wrongPassword {@code true} when a password was supplied but rejected; {@code false}
     *     when the archive needs a password that was not provided
     */
    public ArchivePasswordException(boolean wrongPassword) {
        super(wrongPassword ? "密碼錯誤" : "此壓縮檔需要密碼");
        this.wrongPassword = wrongPassword;
    }

    /**
     * @param wrongPassword {@code true} when a password was supplied but rejected
     * @param cause original reader failure
     */
    public ArchivePasswordException(boolean wrongPassword, Throwable cause) {
        this(wrongPassword);
        if (cause != null) initCause(cause);
    }

    /** Returns whether a password was supplied and rejected. */
    public boolean wrongPassword() {
        return wrongPassword;
    }

    /** Finds a password failure in {@code error} or its causes. */
    public static ArchivePasswordException find(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause())
            if (current instanceof ArchivePasswordException password) return password;
        return null;
    }
}
