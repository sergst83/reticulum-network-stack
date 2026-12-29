package io.reticulum.storage;

import io.reticulum.storage.entity.TransportIdentity;
import org.dizitart.no2.Nitrite;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR 0001: the node store may be encrypted with a key held by the host (Android
 * Keystore). The same key reopens it; a lost key must not keep the node off the mesh —
 * the file is quarantined and an empty store is created, as for corruption.
 */
class StorageOptionsTest {

    @TempDir
    Path dir;

    @Test
    void defaultsArePlaintextWithCompressionAndNoRecovery() {
        var defaults = StorageOptions.defaults();

        assertFalse(defaults.hasEncryption());
        assertFalse(defaults.isRecoveryMode());
        assertTrue(defaults.isCompress());
    }

    @Test
    void keyIsCopiedInAndOut() {
        var key = "secret-key".toCharArray();
        var options = new StorageOptions(key, true, true);

        key[0] = 'X';
        assertArrayEquals("secret-key".toCharArray(), options.getEncryptionKey(),
                "the record must keep its own copy of the caller's key");

        options.getEncryptionKey()[0] = 'Y';
        assertArrayEquals("secret-key".toCharArray(), options.getEncryptionKey(),
                "the accessor must not expose the internal buffer");
        assertFalse(options.toString().contains("secret-key"), "keys must never be logged");
    }

    @Test
    void encryptedStoreIsReadableWithTheSameKey() {
        Path dbFile = dir.resolve("jreticulum.db");
        var options = new StorageOptions("correct horse".toCharArray(), true, true);
        Nitrite db = Storage.openOrRecover(dbFile, options);
        db.getRepository(TransportIdentity.class).update(TransportIdentity.builder()
                .identityHash("id").privateKey(new byte[64]).build(), true);
        db.close();

        Nitrite reopened = Storage.openOrRecover(dbFile, options);
        try {
            assertEquals(1, reopened.getRepository(TransportIdentity.class).find().size());
            assertFalse(Files.exists(dir.resolve("jreticulum.db.corrupt")));
        } finally {
            reopened.close();
        }
    }

    @Test
    void lostKeyQuarantinesTheStoreAndStartsEmpty() {
        Path dbFile = dir.resolve("jreticulum.db");
        Nitrite db = Storage.openOrRecover(dbFile, new StorageOptions("old-key".toCharArray(), true, true));
        db.getRepository(TransportIdentity.class).update(TransportIdentity.builder()
                .identityHash("id").privateKey(new byte[64]).build(), true);
        db.close();

        Nitrite reopened = Storage.openOrRecover(dbFile, new StorageOptions("new-key".toCharArray(), true, true));
        try {
            assertTrue(Files.exists(dir.resolve("jreticulum.db.corrupt")),
                    "an undecryptable store must be moved aside");
            assertEquals(0, reopened.getRepository(TransportIdentity.class).find().size(),
                    "the node starts with an empty store");
        } finally {
            reopened.close();
        }
    }
}
