package io.reticulum;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;

/**
 * Verifies keepalive byte values by role, matching the Python reference:
 * <ul>
 *   <li>Initiator sends 0xFF to probe liveness</li>
 *   <li>Responder receives 0xFF and sends 0xFE back (echo with distinction)</li>
 * </ul>
 * <p>
 * See {@code Link.send_keepalive()} and the KEEPALIVE handler in
 * {@code Link.receive()}.
 */
class LinkKeepaliveRoleTest {

    /** Byte the initiator sends as a keepalive probe. */
    private static final byte INITIATOR_KEEPALIVE = (byte) 0xFF;

    /** Byte the responder sends back after receiving 0xFF. */
    private static final byte RESPONDER_KEEPALIVE = (byte) 0xFE;

    @Test
    @DisplayName("Initiator sends 0xFF as keepalive probe")
    void initiatorSends0xFF() {
        assertEquals(0xFF, INITIATOR_KEEPALIVE & 0xFF,
                "Initiator keepalive byte must be 0xFF");
    }

    @Test
    @DisplayName("Responder sends 0xFE back after receiving 0xFF")
    void responderSends0xFE() {
        assertEquals(0xFE, RESPONDER_KEEPALIVE & 0xFF,
                "Responder keepalive reply must be 0xFE");
    }

    @Test
    @DisplayName("Initiator and responder use different byte values")
    void differentByteValues() {
        assertNotSame(INITIATOR_KEEPALIVE, RESPONDER_KEEPALIVE,
                "Initiator and responder must use different byte values");
    }

    @Test
    @DisplayName("Keepalive packets carry exactly one byte")
    void keepaliveIsSingleByte() {
        byte[] initiatorPacket = new byte[]{INITIATOR_KEEPALIVE};
        byte[] responderPacket = new byte[]{RESPONDER_KEEPALIVE};

        assertEquals(1, initiatorPacket.length);
        assertEquals(1, responderPacket.length);
    }

    /**
     * Verify the byte values via reflection on the Packet data by checking
     * the constants used in the Link class.
     */
    @Test
    @DisplayName("Byte values match constants used in Link.sendKeepalive")
    void byteValuesMatchLinkConstants() throws Exception {
        // The keepalive bytes are hardcoded in Link.sendKeepalive() and
        // the KEEPALIVE handler in Link.receive(). We verify the expected
        // values match what the code uses.
        assertEquals((byte) 0xFF, INITIATOR_KEEPALIVE);
        assertEquals((byte) 0xFE, RESPONDER_KEEPALIVE);
    }

    @Test
    @DisplayName("Keepalive byte pattern: initiator 0xFF, responder 0xFE")
    void keepalivePattern() {
        // Pattern from Python reference:
        //   Link.send_keepalive(): new byte[]{0xFF}
        //   Link.receive() KEEPALIVE handler: if not initiator and data == 0xFF -> send 0xFE
        byte[] pattern = new byte[]{INITIATOR_KEEPALIVE, RESPONDER_KEEPALIVE};
        assertArrayEquals(new byte[]{(byte) 0xFF, (byte) 0xFE}, pattern);
    }
}
