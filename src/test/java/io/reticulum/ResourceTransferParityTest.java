package io.reticulum;

import io.reticulum.constant.ResourceConstant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests resource transfer rate constants and window sizes against the
 * Python RNS 1.5.2 reference ({@code RNS/Resource.py}).
 * <p>
 * Key constants:
 * <ul>
 *   <li>RATE_FAST = 6250 bytes/sec (50 Kbps / 8)</li>
 *   <li>RATE_VERY_SLOW = 250 bytes/sec (2 Kbps / 8)</li>
 *   <li>WINDOW_MAX_FAST = 75, WINDOW_MAX_SLOW = 10</li>
 *   <li>WINDOW = 4 (initial window)</li>
 *   <li>FAST_RATE_THRESHOLD = WINDOW_MAX_SLOW - WINDOW - 2 = 4</li>
 * </ul>
 */
class ResourceTransferParityTest {

    @Test
    @DisplayName("RATE_FAST = 6250 bytes/sec (50 Kbps / 8)")
    void rateFast() {
        int expected = (50 * 1000) / 8; // 6250
        assertEquals(expected, ResourceConstant.RATE_FAST,
                "RATE_FAST must be 6250 bytes/sec (50 Kbps / 8)");
    }

    @Test
    @DisplayName("RATE_VERY_SLOW = 250 bytes/sec (2 Kbps / 8)")
    void rateVerySlow() {
        int expected = (2 * 1000) / 8; // 250
        assertEquals(expected, ResourceConstant.RATE_VERY_SLOW,
                "RATE_VERY_SLOW must be 250 bytes/sec (2 Kbps / 8)");
    }

    @Test
    @DisplayName("WINDOW_MAX_FAST = 75 for fast links")
    void windowMaxFast() {
        assertEquals(75, ResourceConstant.WINDOW_MAX_FAST,
                "WINDOW_MAX_FAST must be 75 for fast links");
    }

    @Test
    @DisplayName("WINDOW_MAX_SLOW = 10 for slow links")
    void windowMaxSlow() {
        assertEquals(10, ResourceConstant.WINDOW_MAX_SLOW,
                "WINDOW_MAX_SLOW must be 10 for slow links");
    }

    @Test
    @DisplayName("WINDOW_MAX_VERY_SLOW = 4 for very slow links")
    void windowMaxVerySlow() {
        assertEquals(4, ResourceConstant.WINDOW_MAX_VERY_SLOW,
                "WINDOW_MAX_VERY_SLOW must be 4 for very slow links");
    }

    @Test
    @DisplayName("WINDOW = 4 initial window size")
    void window() {
        assertEquals(4, ResourceConstant.WINDOW,
                "Initial window size must be 4");
    }

    @Test
    @DisplayName("WINDOW_MIN = 2 absolute minimum")
    void windowMin() {
        assertEquals(2, ResourceConstant.WINDOW_MIN,
                "Absolute minimum window must be 2");
    }

    @Test
    @DisplayName("WINDOW_MAX equals WINDOW_MAX_FAST (global max)")
    void windowMax() {
        assertEquals(ResourceConstant.WINDOW_MAX_FAST, ResourceConstant.WINDOW_MAX,
                "WINDOW_MAX must equal WINDOW_MAX_FAST");
    }

    @Test
    @DisplayName("FAST_RATE_THRESHOLD = WINDOW_MAX_SLOW - WINDOW - 2 = 4")
    void fastRateThreshold() {
        int expected = ResourceConstant.WINDOW_MAX_SLOW - ResourceConstant.WINDOW - 2;
        assertEquals(expected, ResourceConstant.FAST_RATE_THRESHOLD,
                "FAST_RATE_THRESHOLD must be WINDOW_MAX_SLOW - WINDOW - 2 = 4");
        assertEquals(4, ResourceConstant.FAST_RATE_THRESHOLD,
                "FAST_RATE_THRESHOLD must be exactly 4");
    }

    @Test
    @DisplayName("VERY_SLOW_RATE_THRESHOLD = 2")
    void verySlowRateThreshold() {
        assertEquals(2, ResourceConstant.VERY_SLOW_RATE_THRESHOLD,
                "VERY_SLOW_RATE_THRESHOLD must be 2");
    }

    @Test
    @DisplayName("WINDOW_FLEXIBILITY = 4")
    void windowFlexibility() {
        assertEquals(4, ResourceConstant.WINDOW_FLEXIBILITY,
                "WINDOW_FLEXIBILITY must be 4");
    }

    @Test
    @DisplayName("Window hierarchy: FAST > SLOW > VERY_SLOW")
    void windowHierarchy() {
        assertTrue(ResourceConstant.WINDOW_MAX_FAST > ResourceConstant.WINDOW_MAX_SLOW,
                "FAST window must be larger than SLOW");
        assertTrue(ResourceConstant.WINDOW_MAX_SLOW > ResourceConstant.WINDOW_MAX_VERY_SLOW,
                "SLOW window must be larger than VERY_SLOW");
    }

    @Test
    @DisplayName("Rate hierarchy: FAST > VERY_SLOW")
    void rateHierarchy() {
        assertTrue(ResourceConstant.RATE_FAST > ResourceConstant.RATE_VERY_SLOW,
                "FAST rate must be greater than VERY_SLOW rate");
    }

    @Test
    @DisplayName("RATE_FAST is 25x RATE_VERY_SLOW (50 Kbps vs 2 Kbps)")
    void rateRatio() {
        double ratio = (double) ResourceConstant.RATE_FAST / ResourceConstant.RATE_VERY_SLOW;
        assertEquals(25.0, ratio, 0.001,
                "50 Kbps / 2 Kbps = 25x ratio");
    }

    @Test
    @DisplayName("All resource constants match Python RNS 1.5.2")
    void allConstantsMatchReference() {
        // Verify the exact values from the Python reference
        assertEquals(6250, ResourceConstant.RATE_FAST);
        assertEquals(250, ResourceConstant.RATE_VERY_SLOW);
        assertEquals(75, ResourceConstant.WINDOW_MAX_FAST);
        assertEquals(10, ResourceConstant.WINDOW_MAX_SLOW);
        assertEquals(4, ResourceConstant.WINDOW_MAX_VERY_SLOW);
        assertEquals(4, ResourceConstant.WINDOW);
        assertEquals(2, ResourceConstant.WINDOW_MIN);
        assertEquals(4, ResourceConstant.FAST_RATE_THRESHOLD);
        assertEquals(2, ResourceConstant.VERY_SLOW_RATE_THRESHOLD);
        assertEquals(4, ResourceConstant.WINDOW_FLEXIBILITY);
    }

    @Test
    @DisplayName("WINDOW_MAX_FAST - WINDOW - 2 = FAST_RATE_THRESHOLD")
    void windowMaxFastThreshold() {
        // The formula WINDOW_MAX_SLOW - WINDOW - 2 = 10 - 4 - 2 = 4
        assertEquals(4, ResourceConstant.WINDOW_MAX_SLOW - ResourceConstant.WINDOW - 2);
    }

    @Test
    @DisplayName("SDU equals MDU from ReticulumConstant")
    void sduEqualsMdu() {
        assertEquals(io.reticulum.constant.ReticulumConstant.MDU, ResourceConstant.SDU,
                "Resource SDU must equal the global MDU");
    }

    @Test
    @DisplayName("RANDOM_HASH_SIZE = 4 bytes")
    void randomHashSize() {
        assertEquals(4, ResourceConstant.RANDOM_HASH_SIZE,
                "RANDOM_HASH_SIZE must be 4 bytes");
    }

    @Test
    @DisplayName("MAPHASH_LEN = 4 bytes")
    void maphashLen() {
        assertEquals(4, ResourceConstant.MAPHASH_LEN,
                "MAPHASH_LEN must be 4 bytes");
    }

    @Test
    @DisplayName("HASHMAP_IS_EXHAUSTED = 0xFF")
    void hashmapIsExhausted() {
        assertEquals((byte) 0xFF, ResourceConstant.HASHMAP_IS_EXHAUSTED,
                "HASHMAP_IS_EXHAUSTED must be 0xFF");
        assertEquals(0x00, ResourceConstant.HASHMAP_IS_NOT_EXHAUSTED,
                "HASHMAP_IS_NOT_EXHAUSTED must be 0x00");
    }
}
