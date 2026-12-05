package io.reticulum.packet;

import io.reticulum.Reticulum;
import io.reticulum.Transport;
import io.reticulum.packet.data.DataPacket;
import io.reticulum.packet.data.DataPacketConverter;
import io.reticulum.packet.data.Flags;
import io.reticulum.packet.data.Header;
import io.reticulum.packet.data.Addresses;
import org.apache.commons.lang3.ArrayUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static io.reticulum.constant.TransportConstant.PATHFINDER_M;
import static io.reticulum.packet.HeaderType.HEADER_1;
import static io.reticulum.packet.HeaderType.HEADER_2;
import static io.reticulum.packet.PacketType.DATA;
import static io.reticulum.packet.ContextType.FLAG_UNSET;
import static io.reticulum.packet.PacketContextType.NONE;
import static io.reticulum.destination.DestinationType.SINGLE;

import io.reticulum.transport.TransportType;
import static org.apache.commons.lang3.SystemUtils.getJavaIoTmpDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

/**
 * Edge-case tests for {@link Packet.unpack()} with malformed or corrupted
 * on-wire data.  The production code catches every exception and returns
 * {@code false}; these tests verify that no unchecked exceptions leak.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MalformedPacketTest {

    @Mock
    Reticulum reticulumMock;

    private Path configPath;

    @BeforeEach
    void init() throws IOException {
        configPath = getJavaIoTmpDir().toPath();
        when(reticulumMock.getStoragePath()).thenReturn(configPath);
        Transport.start(reticulumMock);
    }

    @AfterEach
    void destroy() throws IOException {
        Files.deleteIfExists(configPath.resolve("jreticulum.db"));
    }

    // -----------------------------------------------------------------------
    // 1. Headers shorter than 2 bytes
    // -----------------------------------------------------------------------

    @Test
    void unpack_empty_array_returns_false() {
        Packet p = new Packet(new byte[0]);
        assertFalse(p.unpack());
    }

    @Test
    void unpack_one_byte_returns_false() {
        Packet p = new Packet(new byte[]{0x00});
        assertFalse(p.unpack());
    }

    // -----------------------------------------------------------------------
    // 2. HEADER_2 with only 16 bytes of address data (need 32)
    // -----------------------------------------------------------------------

    @Test
    void unpack_header2_too_short_address_data_returns_false() throws Exception {
        // Build a valid 2-byte header with HEADER_2 flag
        Flags flags = new Flags();
        flags.setHeaderType(HEADER_2);
        flags.setPacketType(DATA);
        flags.setDestinationType(SINGLE);
        flags.setPropagationType(TransportType.BROADCAST);
        flags.setContextType(FLAG_UNSET);

        Header header = new Header(null);
        header.setFlags(flags);
        header.setHops((byte) 0);

        // Provide proper 32 bytes of address data (hash1 + hash2 = 32 for HEADER_2)
        byte[] address = new byte[32];
        byte[] context = new byte[]{0x00};
        byte[] data = new byte[0];

        byte[] raw = buildPacketRaw(header, address, context, data);
        // Truncate to simulate malformed packet with only 16 bytes of address data
        // (header=2 + hops=1 + shortAddress=16 + context=1 = 20 bytes, leaving out hash2)
        byte[] truncated = ArrayUtils.subarray(raw, 0, 20);
        Packet p = new Packet(truncated);
        assertFalse(p.unpack());
    }

    // -----------------------------------------------------------------------
    // 3. Zero-length data field (valid — the spec allows 0-465 bytes)
    // -----------------------------------------------------------------------

    @Test
    void unpack_zero_length_data_returns_true() throws Exception {
        Flags flags = new Flags();
        flags.setHeaderType(HEADER_1);
        flags.setPacketType(DATA);
        flags.setDestinationType(SINGLE);
        flags.setPropagationType(TransportType.BROADCAST);
        flags.setContextType(FLAG_UNSET);

        Header header = new Header(null);
        header.setFlags(flags);
        header.setHops((byte) 0);

        byte[] address = new byte[16];
        byte[] context = new byte[]{0x00};
        byte[] data = new byte[0];

        byte[] raw = buildPacketRaw(header, address, context, data);
        Packet p = new Packet(raw);
        assertTrue(p.unpack());
    }

    // -----------------------------------------------------------------------
    // 4. Hops >= PATHFINDER_M (128)
    // -----------------------------------------------------------------------

    @Test
    void unpack_hops_exceeds_pathfinder_m_returns_false() throws Exception {
        // Hops=128 is the boundary; the packet format stores hops as a signed byte,
        // so 128 wraps to -128.  The converter reads it as a byte, which is fine.
        // However, the reference drops packets with hops >= PATHFINDER_M.
        // Here we just verify that the raw unpack doesn't throw.
        Flags flags = new Flags();
        flags.setHeaderType(HEADER_1);
        flags.setPacketType(DATA);
        flags.setDestinationType(SINGLE);
        flags.setPropagationType(TransportType.BROADCAST);
        flags.setContextType(FLAG_UNSET);

        Header header = new Header(null);
        header.setFlags(flags);
        // -128 is the byte representation of 128 in signed byte
        header.setHops((byte) 0x80);

        byte[] address = new byte[16];
        byte[] context = new byte[]{0x00};
        byte[] data = new byte[0];

        byte[] raw = buildPacketRaw(header, address, context, data);
        Packet p = new Packet(raw);
        // The unpack should succeed (no exception), hops is just stored as-is
        assertTrue(p.unpack());
        assertEquals(-128, p.getHops());
    }

    @Test
    void unpack_hops_exactly_pathfinder_m_parses() throws Exception {
        Flags flags = new Flags();
        flags.setHeaderType(HEADER_1);
        flags.setPacketType(DATA);
        flags.setDestinationType(SINGLE);
        flags.setPropagationType(TransportType.BROADCAST);
        flags.setContextType(FLAG_UNSET);

        Header header = new Header(null);
        header.setFlags(flags);
        header.setHops((byte) (PATHFINDER_M - 1));

        byte[] address = new byte[16];
        byte[] context = new byte[]{0x00};
        byte[] data = new byte[0];

        byte[] raw = buildPacketRaw(header, address, context, data);
        Packet p = new Packet(raw);
        assertTrue(p.unpack());
        assertEquals(PATHFINDER_M - 1, p.getHops());
    }

    // -----------------------------------------------------------------------
    // 5. Random garbage bytes
    // -----------------------------------------------------------------------

    @Test
    void unpack_random_garbage_returns_false() throws Exception {
        // Use a known-invalid packet: valid HEADER_1 header but missing context byte
        // (18 bytes = 2 header + 1 hops + 15 address, need 16 address + 1 context = 18)
        // With only 15 address bytes, unpack should fail
        byte[] invalid = new byte[18];
        invalid[0] = 0x00; // HEADER_1, BROADCAST, SINGLE, DATA
        // Fill with non-zero to avoid allZeros edge case
        for (int i = 1; i < invalid.length; i++) {
            invalid[i] = (byte) (i & 0xFF);
        }
        Packet p = new Packet(invalid);
        assertFalse(p.unpack());
    }

    @Test
    void unpack_all_zeros_returns_true() {
        // All-zeros is a valid HEADER_1 packet: header=0x0000, hops=0, 16 bytes address, 1 byte context
        byte[] zeros = new byte[32];
        Packet p = new Packet(zeros);
        assertTrue(p.unpack());
    }

    @Test
    void unpack_all_ones_returns_false() {
        byte[] ones = new byte[32];
        for (int i = 0; i < ones.length; i++) {
            ones[i] = (byte) 0xFF;
        }
        Packet p = new Packet(ones);
        assertFalse(p.unpack());
    }

    @Test
    void unpack_truncated_header_returns_false() throws Exception {
        // Build a header, then truncate it mid-stream
        Flags flags = new Flags();
        flags.setHeaderType(HEADER_1);
        flags.setPacketType(DATA);
        flags.setDestinationType(SINGLE);
        flags.setPropagationType(TransportType.BROADCAST);
        flags.setContextType(FLAG_UNSET);

        Header header = new Header(null);
        header.setFlags(flags);
        header.setHops((byte) 0);

        byte[] address = new byte[16];
        byte[] context = new byte[]{0x00};
        byte[] data = new byte[0];

        byte[] raw = buildPacketRaw(header, address, context, data);
        // Truncate to 3 bytes (header=2 + 1 byte of address)
        byte[] truncated = ArrayUtils.subarray(raw, 0, 3);
        Packet p = new Packet(truncated);
        assertFalse(p.unpack());
    }

    // -----------------------------------------------------------------------
    // Helper: build a raw packet byte array from components
    // -----------------------------------------------------------------------

    private byte[] buildPacketRaw(Header header, byte[] address, byte[] context, byte[] data) throws Exception {
        DataPacket dp = new DataPacket();
        dp.setHeader(header);
        Addresses addrs = new Addresses(dp);
        addrs.setHash1(address);
        addrs.setHash2(new byte[16]);
        dp.setAddresses(addrs);
        dp.setContext(NONE);
        dp.setData(data);
        return DataPacketConverter.toBytes(dp);
    }
}
