package com.neon.notes.vault;

/** Typed failures reported by {@link VaultStore}. */
public final class VaultStorageException extends Exception {
    public enum Kind {
        NOT_INITIALIZED,
        ALREADY_INITIALIZED,
        LOCKED,
        HEADER_CORRUPT,
        NOTE_NOT_FOUND,
        RECORD_CORRUPT,
        AUTHENTICATION_FAILED,
        STORAGE_IO,
        INVALID_INPUT,
        UNSUPPORTED_VERSION,
        RECOVERY_REQUIRED,
        CRYPTO_FAILURE
    }

    private final Kind kind;

    VaultStorageException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    VaultStorageException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
