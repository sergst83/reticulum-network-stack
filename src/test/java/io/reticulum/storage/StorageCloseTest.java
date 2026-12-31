package io.reticulum.storage;

import io.reticulum.identity.IdentityKnownDestination.DestinationData;
import io.reticulum.storage.entity.PacketCache;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The store is closed on exit, while interfaces may still be delivering packets. */
class StorageCloseTest {

    @TempDir
    Path dir;

    @Test
    @DisplayName("A closed store releases its file and keeps the data")
    void closeKeepsDataAndReleasesTheFile() {
        var storage = Storage.open(dir);
        storage.saveKnownDestinations(List.of(destination(1)));

        storage.close();

        // Opening again fails on the file lock if the first store is still open
        var reopened = Storage.open(dir);
        try {
            assertEquals(1, reopened.loadKnownDestinations().size());
            assertFalse(Files.exists(dir.resolve("jreticulum.db.corrupt")));
        } finally {
            reopened.close();
        }
    }

    @Test
    @DisplayName("Late writes are dropped and the packet cache reads as empty")
    void useAfterCloseIsHarmless() {
        var storage = Storage.open(dir);
        storage.close();

        assertDoesNotThrow(() -> storage.saveKnownDestinations(List.of(destination(1))));
        assertDoesNotThrow(() -> storage.savePacketCache(PacketCache.builder().packetHash("00").build()));
        assertDoesNotThrow(storage::cleanPacketCache);
        assertNull(storage.getPacketCache("00"));
        assertDoesNotThrow(storage::close, "closing twice");
    }

    @Test
    @Timeout(60)
    @DisplayName("Closing while other threads write leaves a readable store")
    void closeDuringWrites() throws Exception {
        var storage = Storage.open(dir);
        var writers = Executors.newFixedThreadPool(4);
        var started = new CountDownLatch(4);
        var results = new ArrayList<java.util.concurrent.Future<?>>();
        for (int w = 0; w < 4; w++) {
            final int base = w * 1000;
            results.add(writers.submit(() -> {
                for (int i = 0; i < 200; i++) {
                    storage.saveKnownDestinations(List.of(destination(base + i)));
                    if (i == 5) {
                        started.countDown();
                    }
                }
            }));
        }
        assertTrue(started.await(30, TimeUnit.SECONDS));

        storage.close();

        for (var result : results) {
            result.get(30, TimeUnit.SECONDS);   // no writer may fail
        }
        writers.shutdown();
        var reopened = Storage.open(dir);
        try {
            assertTrue(reopened.loadKnownDestinations().size() >= 20);
            assertFalse(Files.exists(dir.resolve("jreticulum.db.corrupt")));
        } finally {
            reopened.close();
        }
    }

    private static DestinationData destination(int i) {
        return new DestinationData(String.format("%032x", i), System.currentTimeMillis(),
                new byte[]{1}, new byte[]{2}, new byte[]{3});
    }
}
