package io.reticulum.link;

import static io.reticulum.constant.LinkConstant.RTT_MAX_MS;
import static io.reticulum.link.Link.guardRttMillis;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * Unit parity checks for the wire-RTT guard on {@link Link#rttPacket}.
 *
 * Python sends RTT in seconds; Java nodes older than the 1.7.x compat
 * release sent the value already in milliseconds. {@code guardRttMillis}
 * must disambiguate the two on the wire without letting a corrupt value
 * inflate timeouts, the stale grace or the watchdog sleep.
 */
class LinkRttUnitParityTest {

    @Test
    void guardRttMillisCompat() {
        // Old-Java wire value (already milliseconds) passes through unscaled.
        assertEquals(80, guardRttMillis(80.0f, 50L));

        // Python wire value in seconds is scaled to milliseconds.
        assertEquals(80, guardRttMillis(0.08f, 50L));

        // Boundary: 60 is still treated as seconds.
        assertEquals(60_000, guardRttMillis(60.0f, 0L));

        // Just above the seconds ceiling: taken as milliseconds.
        assertEquals(61, guardRttMillis(61.0f, 0L));

        // Below the hard ceiling a milliseconds value passes through.
        assertEquals(120_000, guardRttMillis(120_000.0f, 0L));

        // Hard ceiling: a corrupt wire value above 10 minutes is clamped.
        assertEquals(RTT_MAX_MS, guardRttMillis(1_200_000.0f, 0L));

        // Measured floor wins over a negative wire value.
        assertEquals(40, guardRttMillis(-5.0f, 40L));

        // Zero wire value falls back to the measured floor.
        assertEquals(30, guardRttMillis(0.0f, 30L));
    }
}
