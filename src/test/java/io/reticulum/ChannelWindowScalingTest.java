package io.reticulum;

import io.reticulum.constant.ChannelConstant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests channel RTT-based window scaling thresholds and constants.
 * <p>
 * The reference implementation ({@code RNS/Channel.py}) selects the maximum
 * window size based on the measured RTT:
 * <ul>
 *   <li>RTT &lt; 0.18 s → WINDOW_MAX_FAST = 48</li>
 *   <li>0.18 s ≤ RTT &lt; 0.75 s → WINDOW_MAX_MEDIUM = 12</li>
 *   <li>RTT ≥ 0.75 s → WINDOW_MAX_SLOW = 5</li>
 * </ul>
 */
class ChannelWindowScalingTest {

    @Test
    @DisplayName("RTT < 0.18s selects WINDOW_MAX_FAST = 48")
    void rttBelowFastThreshold() {
        assertEquals(48, ChannelConstant.WINDOW_MAX_FAST,
                "WINDOW_MAX_FAST must be 48 for RTT < 0.18s");
    }

    @Test
    @DisplayName("0.18s ≤ RTT < 0.75s selects WINDOW_MAX_MEDIUM = 12")
    void rttMediumRange() {
        assertEquals(12, ChannelConstant.WINDOW_MAX_MEDIUM,
                "WINDOW_MAX_MEDIUM must be 12 for 0.18s ≤ RTT < 0.75s");
    }

    @Test
    @DisplayName("RTT ≥ 0.75s selects WINDOW_MAX_SLOW = 5")
    void rttAboveSlowThreshold() {
        assertEquals(5, ChannelConstant.WINDOW_MAX_SLOW,
                "WINDOW_MAX_SLOW must be 5 for RTT ≥ 0.75s");
    }

    @Test
    @DisplayName("WINDOW_MIN_LIMIT_SLOW = 2 exists")
    void windowMinLimitSlowExists() {
        assertEquals(2, ChannelConstant.WINDOW_MIN_LIMIT_SLOW,
                "WINDOW_MIN_LIMIT_SLOW must be 2");
    }

    @Test
    @DisplayName("RTT thresholds match reference values")
    void rttThresholdsMatchReference() {
        assertEquals(0.18, ChannelConstant.RTT_FAST,
                "RTT_FAST threshold must be 0.18 seconds");
        assertEquals(0.75, ChannelConstant.RTT_MEDIUM,
                "RTT_MEDIUM threshold must be 0.75 seconds");
    }

    @Test
    @DisplayName("Window hierarchy: FAST > MEDIUM > SLOW")
    void windowHierarchy() {
        assertTrue(ChannelConstant.WINDOW_MAX_FAST > ChannelConstant.WINDOW_MAX_MEDIUM,
                "FAST window must be larger than MEDIUM");
        assertTrue(ChannelConstant.WINDOW_MAX_MEDIUM > ChannelConstant.WINDOW_MAX_SLOW,
                "MEDIUM window must be larger than SLOW");
    }

    @Test
    @DisplayName("WINDOW_MAX equals WINDOW_MAX_FAST (global max)")
    void windowMaxEqualsFast() {
        assertEquals(ChannelConstant.WINDOW_MAX_FAST, ChannelConstant.WINDOW_MAX,
                "WINDOW_MAX must equal WINDOW_MAX_FAST for maps and guard segments");
    }

    @Test
    @DisplayName("WINDOW_MIN_LIMIT values are ordered correctly")
    void windowMinLimitsOrdered() {
        // For slow links: minimum is 2
        // For medium links: minimum is 5
        // For fast links: minimum is 16
        assertTrue(ChannelConstant.WINDOW_MIN_LIMIT_SLOW < ChannelConstant.WINDOW_MIN_LIMIT_MEDIUM,
                "SLOW min limit must be less than MEDIUM");
        assertTrue(ChannelConstant.WINDOW_MIN_LIMIT_MEDIUM < ChannelConstant.WINDOW_MIN_LIMIT_FAST,
                "MEDIUM min limit must be less than FAST");
    }

    @Test
    @DisplayName("WINDOW constant equals 2")
    void windowConstant() {
        assertEquals(2, ChannelConstant.WINDOW,
                "Initial window size must be 2");
    }

    @Test
    @DisplayName("WINDOW_MIN equals 2")
    void windowMin() {
        assertEquals(2, ChannelConstant.WINDOW_MIN,
                "Absolute minimum window size must be 2");
    }

    @Test
    @DisplayName("WINDOW_FLEXIBILITY equals 4")
    void windowFlexibility() {
        assertEquals(4, ChannelConstant.WINDOW_FLEXIBILITY,
                "Window flexibility must be 4");
    }

    @Test
    @DisplayName("FAST_RATE_THRESHOLD equals 10")
    void fastRateThreshold() {
        assertEquals(10, ChannelConstant.FAST_RATE_THRESHOLD,
                "FAST_RATE_THRESHOLD must be 10 rounds");
    }

    @Test
    @DisplayName("RTT_SLOW threshold equals 1.45 seconds")
    void rttSlowThreshold() {
        assertEquals(1.45, ChannelConstant.RTT_SLOW,
                "RTT_SLOW threshold must be 1.45 seconds");
    }

    @Test
    @DisplayName("SEQ_MAX equals 0xFFFF (full unsigned short)")
    void seqMax() {
        assertEquals(0xFFFF, ChannelConstant.SEQ_MAX,
                "SEQ_MAX must be 0xFFFF");
        assertEquals(0x10000, ChannelConstant.SEQ_MODULUS,
                "SEQ_MODULUS must be SEQ_MAX + 1 = 0x10000");
    }
}
