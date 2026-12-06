package io.reticulum.storage;

import io.reticulum.storage.entity.TransportIdentity;
import org.dizitart.no2.Nitrite;
import org.h2.mvstore.DataUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A jreticulum.db damaged by a crash mid-write ("Chunk N not found", musiqo, test-25b) must
 * not keep the node off the mesh: the file is moved aside and an empty store is used.
 */
class StorageCorruptionTest {

    @TempDir
    Path dir;

    @Test
    void corruptStoreIsMovedAsideAndReplaced() throws Exception {
        Path dbFile = dir.resolve("jreticulum.db");
        Nitrite db = Storage.openOrRecover(dbFile);
        var repo = db.getRepository(TransportIdentity.class);
        for (int i = 0; i < 2000; i++) {
            repo.update(TransportIdentity.builder()
                    .identityHash("id" + i)
                    .privateKey(new byte[64])
                    .build(), true);
        }
        db.close();

        // Damage the older chunks but keep the newest one (at the end of the file), so the
        // store opens and then hits the damage while reading, as after a crash mid-write.
        try (var f = new RandomAccessFile(dbFile.toFile(), "rw")) {
            byte[] junk = new byte[(int) (f.length() / 2) - 8192];
            new Random(1).nextBytes(junk);
            f.seek(8192);
            f.write(junk);
        }

        Nitrite recovered = Storage.openOrRecover(dbFile);
        try {
            assertTrue(Files.exists(dir.resolve("jreticulum.db.corrupt")), "corrupt copy kept");
            assertEquals(0, recovered.getRepository(TransportIdentity.class).find().size(), "fresh store");
        } finally {
            recovered.close();
        }
    }

    @Test
    void healthyStoreIsKept() {
        Path dbFile = dir.resolve("jreticulum.db");
        Nitrite db = Storage.openOrRecover(dbFile);
        db.getRepository(TransportIdentity.class).update(TransportIdentity.builder()
                .identityHash("id").privateKey(new byte[64]).build(), true);
        db.close();

        Nitrite reopened = Storage.openOrRecover(dbFile);
        try {
            assertEquals(1, reopened.getRepository(TransportIdentity.class).find().size());
            assertFalse(Files.exists(dir.resolve("jreticulum.db.corrupt")));
        } finally {
            reopened.close();
        }
    }

    @Test
    void onlyDamageCountsAsCorruption() {
        var chunkMissing = DataUtils.newMVStoreException(DataUtils.ERROR_CHUNK_NOT_FOUND, "Chunk {0} not found", 8725);
        assertTrue(Storage.isStoreCorruption(new RuntimeException("wrapped", chunkMissing)));

        var repairFailed = new org.dizitart.no2.exceptions.NitriteIOException(
                "Failed to repair database with log: Trying latest version");
        assertTrue(Storage.isStoreCorruption(repairFailed), "Nitrite gave up repairing the file");

        var locked = DataUtils.newMVStoreException(DataUtils.ERROR_FILE_LOCKED, "locked");
        assertFalse(Storage.isStoreCorruption(locked), "a locked file belongs to another process");
        assertFalse(Storage.isStoreCorruption(new IllegalStateException("bug")));
    }
}
