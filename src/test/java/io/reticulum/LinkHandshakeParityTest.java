package io.reticulum;

import io.reticulum.constant.LinkConstant;
import io.reticulum.link.Link;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static io.reticulum.constant.LinkConstant.ENABLED_MODES;
import static io.reticulum.constant.LinkConstant.ECPUBSIZE;
import static io.reticulum.constant.LinkConstant.LINK_MTU_SIZE;
import static io.reticulum.constant.LinkConstant.MODE_AES128_CBC;
import static io.reticulum.constant.LinkConstant.MODE_AES256_CBC;
import static io.reticulum.constant.LinkConstant.MODE_BYTEMASK;
import static io.reticulum.constant.LinkConstant.MODE_DEFAULT;
import static io.reticulum.constant.LinkConstant.MTU_BYTEMASK;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests link handshake signalling bytes and MTU/mode extraction roundtrips.
 * <p>
 * The signalling field is 3 big-endian bytes:
 * <pre>
 *   [byte0: MTU bits 16-20 | mode bits 0-2] [byte1: MTU bits 8-15] [byte2: MTU bits 0-7]
 * </pre>
 * MTU occupies the low 21 bits; mode occupies the high 3 bits of the first byte.
 */
class LinkHandshakeParityTest {

    @Test
    @DisplayName("signallingBytes(500, 0x01) produces 3 big-endian bytes")
    void signallingBytesProduces3Bytes() {
        byte[] sb = Link.signallingBytes(500, MODE_AES256_CBC);
        assertEquals(3, sb.length, "signallingBytes must return exactly 3 bytes");
    }

    @Test
    @DisplayName("signallingBytes encodes MTU in low 21 bits, mode in high 3 bits")
    void signallingBytesBitLayout() {
        int mtu = 500;
        int mode = MODE_AES256_CBC; // 0x01

        byte[] sb = Link.signallingBytes(mtu, mode);

        // Reconstruct the value from bytes
        int value = ((sb[0] & 0xFF) << 16) | ((sb[1] & 0xFF) << 8) | (sb[2] & 0xFF);

        // MTU bits 0-20 should be in low 21 bits
        int extractedMtu = value & MTU_BYTEMASK;
        assertEquals(mtu, extractedMtu, "MTU must be in low 21 bits");

        // Mode bits must be extracted with MODE_BYTEMASK >> 5 (Python-compatible)
        int extractedMode = (sb[0] & MODE_BYTEMASK) >> 5;
        assertEquals(mode, extractedMode, "Mode must be in high 3 bits");
    }

    @Test
    @DisplayName("MTU bits 0-20 in low 21 bits, mode bits 0-2 in high 3 bits")
    void mtuModeBitPositions() {
        // Test with a value that has bits set in both MTU and mode fields
        int mtu = 0x1FFFFF; // Max 21-bit MTU
        int mode = MODE_AES256_CBC; // Enabled mode (0x01)

        byte[] sb = Link.signallingBytes(mtu, mode);

        int value = ((sb[0] & 0xFF) << 16) | ((sb[1] & 0xFF) << 8) | (sb[2] & 0xFF);

        assertEquals(mtu, value & MTU_BYTEMASK, "Max MTU fits in 21 bits");
        // Mode must be extracted with MODE_BYTEMASK >> 5 (Python-compatible)
        assertEquals(mode, (sb[0] & MODE_BYTEMASK) >> 5, "Max mode fits in 3 bits");
    }

    @Test
    @DisplayName("mtuFromLrPacket / modeFromLrPacket roundtrip")
    void lrPacketRoundtrip() {
        int mtu = 1064;
        int mode = MODE_AES256_CBC;

        byte[] sb = Link.signallingBytes(mtu, mode);

        // Simulate a link-request packet data: ECPUBSIZE bytes + signalling bytes
        byte[] lrData = new byte[ECPUBSIZE + LINK_MTU_SIZE];
        // Fill with zeros (would normally be pub/sig bytes)
        System.arraycopy(sb, 0, lrData, ECPUBSIZE, LINK_MTU_SIZE);

        Integer extractedMtu = Link.mtuFromLrPacket(lrData);
        int extractedMode = Link.modeFromLrPacket(lrData);

        assertEquals(mtu, extractedMtu, "MTU roundtrip via lrPacket");
        assertEquals(mode, extractedMode, "Mode roundtrip via lrPacket");
    }

    @Test
    @DisplayName("mtuFromLpPacket / modeFromLpPacket roundtrip")
    void lpPacketRoundtrip() {
        int mtu = 1196;
        int mode = MODE_AES256_CBC;

        byte[] sb = Link.signallingBytes(mtu, mode);

        // Simulate a link-proof packet data: SIGLENGTH/8 + ECPUBSIZE/2 + signalling bytes
        // SIGLENGTH = 512 bits = 64 bytes, ECPUBSIZE = 64 bytes
        // offset = 64 + 32 = 96
        int offset = 64 + 32;
        byte[] lpData = new byte[offset + LINK_MTU_SIZE];
        System.arraycopy(sb, 0, lpData, offset, LINK_MTU_SIZE);

        Integer extractedMtu = Link.mtuFromLpPacket(lpData);
        int extractedMode = Link.modeFromLpPacket(lpData);

        assertEquals(mtu, extractedMtu, "MTU roundtrip via lpPacket");
        assertEquals(mode, extractedMode, "Mode roundtrip via lpPacket");
    }

    @Test
    @DisplayName("signallingBytes rejects disabled modes")
    void signallingBytesRejectsDisabledModes() {
        // MODE_AES256_GCM is defined but not in ENABLED_MODES
        int disabledMode = 0x02; // MODE_AES256_GCM
        assertTrue(!ENABLED_MODES.contains(disabledMode),
                "MODE_AES256_GCM should not be in ENABLED_MODES");

        // Should throw for disabled modes
        try {
            Link.signallingBytes(500, disabledMode);
            assertTrue(false, "Should have thrown for disabled mode");
        } catch (IllegalArgumentException e) {
            // Expected
        }
    }

    @Test
    @DisplayName("signallingBytes accepts enabled modes")
    void signallingBytesAcceptsEnabledModes() {
        for (int mode : ENABLED_MODES) {
            byte[] sb = Link.signallingBytes(500, mode);
            assertNotNull(sb, "signallingBytes must not return null for enabled mode");
            assertEquals(3, sb.length);
        }
    }

    @Test
    @DisplayName("mtuFromLrPacket returns null for non-extended packets")
    void mtuFromLrPacketNonExtended() {
        // Packet too short (only ECPUBSIZE bytes, no signalling bytes)
        byte[] shortData = new byte[ECPUBSIZE];
        assertNull(Link.mtuFromLrPacket(shortData));
    }

    @Test
    @DisplayName("modeFromLpPacket returns MODE_DEFAULT for non-extended packets")
    void modeFromLpPacketDefault() {
        byte[] shortData = new byte[64]; // Less than offset + 1
        assertEquals(MODE_DEFAULT, Link.modeFromLpPacket(shortData));
    }

    @Test
    @DisplayName("Various MTU values roundtrip correctly")
    void variousMtuRoundtrips() {
        int[] mtus = {500, 1064, 1196, 1500, 9000};
        int mode = MODE_AES256_CBC;

        for (int mtu : mtus) {
            byte[] sb = Link.signallingBytes(mtu, mode);

            byte[] lrData = new byte[ECPUBSIZE + LINK_MTU_SIZE];
            System.arraycopy(sb, 0, lrData, ECPUBSIZE, LINK_MTU_SIZE);

            Integer extractedMtu = Link.mtuFromLrPacket(lrData);
            int extractedMode = Link.modeFromLrPacket(lrData);

            assertEquals(mtu, extractedMtu, "MTU roundtrip for " + mtu);
            assertEquals(mode, extractedMode, "Mode roundtrip for MTU " + mtu);
        }
    }
}
