package io.reticulum.cryptography;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The shared stamp pool must never make a deadline-bounded caller mine on its
 * own thread when the queue is saturated. Transport forwards path-request
 * stamps on the inbound I/O path with a 250 ms budget; with caller-runs
 * saturation a saturated pool would block that thread in mining past the
 * deadline.
 */
class StampExecutorSaturationTest {

    private CountDownLatch release;

    @BeforeEach
    void resetPool() {
        Stamp.resetForTest();
    }

    @AfterEach
    void tearDown() {
        if (release != null) {
            release.countDown();
        }
        Stamp.resetForTest();
    }

    @Test
    void saturatedPoolDoesNotMineOnCallerPastDeadline() throws Exception {
        ExecutorService pool = Stamp.stampExecutor();
        int workers = Math.max(1, Math.min(Runtime.getRuntime().availableProcessors(), 8));
        int queueCapacity = 128;
        release = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(workers);
        for (int i = 0; i < workers + queueCapacity; i++) {
            pool.submit(() -> {
                started.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        }
        assertTrue(started.await(5, TimeUnit.SECONDS), "all pool workers must start");

        long start = System.currentTimeMillis();
        var result = Stamp.generateStamp("saturated-material".getBytes(), 20.0, 0, 14, start + 250L);
        long elapsed = System.currentTimeMillis() - start;

        assertNull(result.stamp, "no stamp should be returned when the pool is saturated past the deadline");
        assertTrue(elapsed < 1000L,
                "caller must wait for a slot instead of mining on its own thread (took " + elapsed + " ms)");
    }
}
