package io.reticulum.storage;

import java.util.Arrays;

/**
 * How the node store (Nitrite over H2 MVStore) is opened.
 * <p>
 * The reference implementation keeps no encryption key: the store file is plaintext.
 * Embedding applications may pass one, for example a key held by the Android Keystore,
 * and MVStore encrypts the whole file with it. Losing the key makes the file
 * unreadable; {@link Storage} treats that like a corrupt store (quarantine and start
 * empty), so the node still comes up.
 * <p>
 * Immutable. The key is copied in and out, so callers keep ownership of their buffer
 * and the key never leaks through {@link #toString()}.
 * <p>
 * (The fork compiles with Java 11, hence a class rather than the record sketched in
 * ADR 0001.)
 */
public final class StorageOptions {

    private final char[] encryptionKey;
    private final boolean recoveryMode;
    private final boolean compress;

    /**
     * @param encryptionKey AES key for the store file, or {@code null} for plaintext.
     * @param recoveryMode  repair a store left inconsistent by a crash.
     * @param compress      compress pages (fewer writes to flash).
     */
    public StorageOptions(final char[] encryptionKey, final boolean recoveryMode, final boolean compress) {
        if (encryptionKey != null && encryptionKey.length == 0) {
            throw new IllegalArgumentException("encryptionKey must be null or non-empty");
        }
        this.encryptionKey = encryptionKey == null ? null : encryptionKey.clone();
        this.recoveryMode = recoveryMode;
        this.compress = compress;
    }

    /**
     * Defaults: plaintext and compression enabled, crash recovery disabled.
     *
     * <p>A damaged store must be quarantined (moved to {@code .corrupt}) and replaced with an
     * empty one, exactly as the reference and 1.7.1 do. MVStore's recovery mode would instead
     * replace unreadable pages with empty ones silently, so {@code openOrRecover()} never sees
     * the damage: the indexes stop matching the data and every later save fails with a
     * {@code UniqueConstraintException} — the node comes up once and never persists again.
     */
    public static StorageOptions defaults() {
        return new StorageOptions(null, false, true);
    }

    /** @return a copy of the key, or {@code null} for a plaintext store. */
    public char[] getEncryptionKey() {
        return encryptionKey == null ? null : encryptionKey.clone();
    }

    public boolean hasEncryption() {
        return encryptionKey != null;
    }

    public boolean isRecoveryMode() {
        return recoveryMode;
    }

    public boolean isCompress() {
        return compress;
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof StorageOptions)) {
            return false;
        }
        var other = (StorageOptions) o;

        return recoveryMode == other.recoveryMode
                && compress == other.compress
                && Arrays.equals(encryptionKey, other.encryptionKey);
    }

    @Override
    public int hashCode() {
        return 31 * (31 * Arrays.hashCode(encryptionKey) + Boolean.hashCode(recoveryMode))
                + Boolean.hashCode(compress);
    }

    /** Never prints the key. */
    @Override
    public String toString() {
        return "StorageOptions[encrypted=" + hasEncryption()
                + ", recoveryMode=" + recoveryMode
                + ", compress=" + compress + "]";
    }
}
