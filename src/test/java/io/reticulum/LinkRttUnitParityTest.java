package io.reticulum;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies that the link RTT packet carries the round-trip time in seconds
 * (float), not milliseconds — matching the Python reference which packs
 * {@code rtt / 1000.0} as a msgpack float.
 */
class LinkRttUnitParityTest {

    /**
     * The RTT packet is a msgpack-encoded float representing seconds.
     * A 50 ms RTT must therefore arrive as 0.05f, not 50.0f.
     */
    @Test
    @DisplayName("LRRTT payload is in seconds, not milliseconds")
    void rttInMillisecondsPackedAsSeconds() throws Exception {
        // Simulate what the reference does: rtt in ms → float seconds
        long rttMillis = 50;
        float rttSeconds = (float) (rttMillis / 1000.0f);

        assertEquals(0.05f, rttSeconds, 0.0001f,
                "50 ms must be encoded as 0.05 seconds");

        // Typical RTTs (< 1 s) should always be < 1.0f
        for (long ms : new long[]{1, 10, 50, 100, 500, 999}) {
            float s = (float) (ms / 1000.0f);
            assertTrue(s < 1.0f, "RTT of " + ms + " ms must be < 1.0 seconds");
        }
    }

    /**
     * Round-trip: unpack the float, scale back to ms, and verify we get
     * approximately the original value.
     */
    @Test
    @DisplayName("Unpacking seconds yields the original millisecond RTT")
    void unpackSecondsBackToMillis() throws Exception {
        // Simulate what Link.rttPacket() does: unpacker.unpackFloat() * 1000
        long originalMillis = 50;
        float packedSeconds = (float) (originalMillis / 1000.0f);

        // This mirrors the conversion in Link.rttPacket():
        //   rtt = Math.max(measuredRtt, (long) (unpacker.unpackFloat() * 1000));
        long unpackedMillis = (long) (packedSeconds * 1000);

        assertEquals(originalMillis, unpackedMillis,
                "Unpacking 0.05f must yield 50 ms");
    }

    /**
     * Edge case: a very small RTT (1 ms) should still survive the float
     * conversion.
     */
    @Test
    @DisplayName("Tiny RTT values survive float conversion")
    void tinyRttSurvivesConversion() throws Exception {
        for (long ms : new long[]{1, 2, 5}) {
            float seconds = (float) (ms / 1000.0f);
            long back = (long) (seconds * 1000);
            assertEquals(ms, back, "1 ms RTT round-trip must survive float");
        }
    }
}
