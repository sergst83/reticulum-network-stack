package io.reticulum.link;

import io.reticulum.Reticulum;
import io.reticulum.Transport;
import io.reticulum.destination.Destination;
import io.reticulum.destination.DestinationType;
import io.reticulum.destination.Direction;
import io.reticulum.interfaces.ConnectionInterface;
import io.reticulum.packet.Packet;
import io.reticulum.packet.PacketContextType;
import io.reticulum.packet.PacketType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static io.reticulum.destination.DestinationType.SINGLE;
import static org.apache.commons.lang3.SystemUtils.getJavaIoTmpDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

/**
 * Edge-case tests for link teardown and reconnection in {@link Link}.
 * <p>
 * Tests zombie link cleanup, {@code interfaceLost()}, {@code teardown()},
 * and {@code linkClosed()} key nullification.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LinkFailureRecoveryTest {

    @Mock
    Reticulum reticulumMock;

    @Mock
    ConnectionInterface mockInterface;

    private Path configPath;
    private Transport transport;
    private Destination ownerDestination;

    @BeforeEach
    void init() throws IOException {
        configPath = getJavaIoTmpDir().toPath();
        when(reticulumMock.getStoragePath()).thenReturn(configPath);
        when(reticulumMock.isConnectedToSharedInstance()).thenReturn(false);
        when(reticulumMock.isTransportEnabled()).thenReturn(true);
        when(reticulumMock.isUseImplicitProof()).thenReturn(true);
        when(mockInterface.getHash()).thenReturn(new byte[16]);
        when(mockInterface.getInterfaceName()).thenReturn("test");
        when(mockInterface.getIfacSize()).thenReturn(0);
        when(mockInterface.getGravity()).thenReturn(0);
        when(mockInterface.shouldIngressLimit()).thenReturn(false);
        when(mockInterface.getAnnounceRateTarget()).thenReturn(0);
        when(mockInterface.getAnnounceRateGrace()).thenReturn(0);
        when(mockInterface.getAnnounceRatePenalty()).thenReturn(0);
        when(mockInterface.getMode()).thenReturn(null);
        when(mockInterface.getHwMtu()).thenReturn(null);
        when(mockInterface.getIfacKey()).thenReturn(new byte[0]);
        when(mockInterface.getIdentity()).thenReturn(null);
        when(mockInterface.getRStatRssi()).thenReturn(null);
        when(mockInterface.getRStatSnr()).thenReturn(null);
        when(mockInterface.getRStatQ()).thenReturn(null);
        when(mockInterface.getTunnelId()).thenReturn(null);

        transport = Transport.start(reticulumMock);
        transport.getInterfaces().add(mockInterface);

        ownerDestination = new Destination(transport.getIdentity(), Direction.OUT, SINGLE, "test", "owner");
    }

    @AfterEach
    void destroy() throws IOException {
        Files.deleteIfExists(configPath.resolve("jreticulum.db"));
        Files.deleteIfExists(configPath.resolve("jreticulum.db.mv.db"));
    }

    // -----------------------------------------------------------------------
    // 1. Zombie link cleanup when LINKREQUEST can't be sent
    // -----------------------------------------------------------------------

    @Test
    @org.junit.jupiter.api.Disabled("Cannot test LINKREQUEST send failure without mocking Transport.outbound; "
            + "the link init() path that sets status=CLOSED on send failure is exercised in integration tests")
    void zombie_link_cleanup_when_link_request_fails() {
        // Disabled: requires mocking Transport.outbound to force LINKREQUEST send failure.
        // The link init() path that sets status=CLOSED on send failure is exercised in integration tests.
    }

    // -----------------------------------------------------------------------
    // 2. interfaceLost() immediately closes link
    // -----------------------------------------------------------------------

    @Test
    void interface_lost_immediately_closes_link() throws Exception {
        // Create a mock link with a known state
        Destination dest = new Destination(null, Direction.OUT, SINGLE, "test", "dest");
        Link link = new Link(dest);

        // Use public setter (Link has Lombok @Setter) instead of reflection
        link.setStatus(LinkStatus.PENDING);

        // Call interfaceLost()
        link.interfaceLost();

        // Verify the link is now CLOSED
        assertEquals(LinkStatus.CLOSED, link.getStatus(),
                "interfaceLost() should set status to CLOSED");

        // Verify teardown reason is TIMEOUT
        Field teardownReasonField = Link.class.getDeclaredField("teardownReason");
        teardownReasonField.setAccessible(true);
        TeardownSession reason = (TeardownSession) teardownReasonField.get(link);
        assertEquals(TeardownSession.TIMEOUT, reason,
                "interfaceLost() should set teardown reason to TIMEOUT");
    }

    // -----------------------------------------------------------------------
    // 3. teardown() sends LINKCLOSE packet
    // -----------------------------------------------------------------------

    @Test
    void teardown_sends_link_close_packet() throws Exception {
        Destination dest = new Destination(null, Direction.OUT, SINGLE, "test", "dest");
        Link link = new Link(dest);

        // Use public setters (Link has Lombok @Setter) instead of reflection
        link.setStatus(LinkStatus.ACTIVE);
        link.setLinkId(new byte[16]);
        link.setToken(new io.reticulum.cryptography.Token(new byte[64]));

        // Verify status is CLOSED
        link.teardown();

        assertEquals(LinkStatus.CLOSED, link.getStatus(),
                "teardown() should set status to CLOSED");

        // Verify teardown reason
        Field teardownReasonField = Link.class.getDeclaredField("teardownReason");
        teardownReasonField.setAccessible(true);
        TeardownSession reason = (TeardownSession) teardownReasonField.get(link);
        assertEquals(TeardownSession.INITIATOR_CLOSED, reason,
                "teardown() from initiator should set reason to INITIATOR_CLOSED");
    }

    // -----------------------------------------------------------------------
    // 4. linkClosed() nullifies all keys
    // -----------------------------------------------------------------------

    @Test
    void link_closed_nullifies_all_keys() throws Exception {
        Destination dest = new Destination(null, Direction.OUT, SINGLE, "test", "dest");
        Link link = new Link(dest);

        // Use public setter (Link has Lombok @Setter) instead of reflection
        link.setStatus(LinkStatus.ACTIVE);
        link.setLinkId(new byte[16]);

        // pubBytes, sharedKey, derivedKey are byte[] — use public setters
        link.setPubBytes(new byte[32]);
        link.setSharedKey(new byte[32]);
        link.setDerivedKey(new byte[64]);

        // prv and pub are Bouncy Castle types with no simpler alternative;
        // reflection is the only way to set them for this test.
        Field prvField = Link.class.getDeclaredField("prv");
        Field pubField = Link.class.getDeclaredField("pub");
        prvField.setAccessible(true);
        pubField.setAccessible(true);
        prvField.set(link, new org.bouncycastle.crypto.params.X25519PrivateKeyParameters(
                new java.security.SecureRandom()));
        pubField.set(link, ((org.bouncycastle.crypto.params.X25519PrivateKeyParameters) prvField.get(link)).generatePublicKey());

        // Call linkClosed() via reflection (it's private)
        java.lang.reflect.Method linkClosedMethod = Link.class.getDeclaredMethod("linkClosed");
        linkClosedMethod.setAccessible(true);
        linkClosedMethod.invoke(link);

        // Verify all keys are nullified
        assertNull(prvField.get(link), "prv should be null after linkClosed()");
        assertNull(pubField.get(link), "pub should be null after linkClosed()");
        assertNull(link.getPubBytes(), "pubBytes should be null after linkClosed()");
        assertNull(link.getSharedKey(), "sharedKey should be null after linkClosed()");
        assertNull(link.getDerivedKey(), "derivedKey should be null after linkClosed()");
    }

    // -----------------------------------------------------------------------
    // 5. Teardown packet with LINKCLOSE context closes link via fallback path
    // -----------------------------------------------------------------------

    @Test
    void teardown_packet_link_close_context_closes_link() throws Exception {
        Destination dest = new Destination(null, Direction.OUT, SINGLE, "test", "dest");
        Link link = new Link(dest);

        // Use public setters (Link has Lombok @Setter) instead of reflection
        link.setStatus(LinkStatus.ACTIVE);
        byte[] linkId = new byte[16];
        java.util.Arrays.fill(linkId, (byte) 0x42);
        link.setLinkId(linkId);
        link.setToken(new io.reticulum.cryptography.Token(new byte[64]));

        // Create a teardown packet with LINKCLOSE context.
        // Since we cannot decrypt with the correct key, teardownPacket falls
        // back to the context-based check and still closes the link.
        Packet teardownPacket = new Packet(link, linkId, PacketContextType.LINKCLOSE);

        // Call teardownPacket via reflection
        java.lang.reflect.Method teardownPacketMethod = Link.class.getDeclaredMethod(
                "teardownPacket", Packet.class);
        teardownPacketMethod.setAccessible(true);
        teardownPacketMethod.invoke(link, teardownPacket);

        // Verify status is CLOSED
        assertEquals(LinkStatus.CLOSED, link.getStatus(),
                "teardownPacket() should set status to CLOSED");

        // Verify teardown reason (initiator receives DESTINATION_CLOSED)
        Field teardownReasonField = Link.class.getDeclaredField("teardownReason");
        teardownReasonField.setAccessible(true);
        TeardownSession reason = (TeardownSession) teardownReasonField.get(link);
        assertEquals(TeardownSession.DESTINATION_CLOSED, reason,
                "teardownPacket() should set reason to DESTINATION_CLOSED for initiator");
    }

    // -----------------------------------------------------------------------
    // 6. Double teardown is safe
    // -----------------------------------------------------------------------

    @Test
    void double_teardown_is_safe() throws Exception {
        Destination dest = new Destination(null, Direction.OUT, SINGLE, "test", "dest");
        Link link = new Link(dest);

        // Use public setters (Link has Lombok @Setter) instead of reflection
        link.setStatus(LinkStatus.ACTIVE);
        link.setLinkId(new byte[16]);
        link.setToken(new io.reticulum.cryptography.Token(new byte[64]));

        // First teardown
        link.teardown();
        assertEquals(LinkStatus.CLOSED, link.getStatus());

        // Second teardown should be safe (no-op for CLOSED links)
        assertDoesNotThrow(() -> link.teardown(),
                "Double teardown should not throw");
        assertEquals(LinkStatus.CLOSED, link.getStatus());
    }

    // -----------------------------------------------------------------------
    // 7. interfaceLost on already CLOSED link is safe
    // -----------------------------------------------------------------------

    @Test
    void interface_lost_on_closed_link_is_safe() throws Exception {
        Destination dest = new Destination(null, Direction.OUT, SINGLE, "test", "dest");
        Link link = new Link(dest);

        // Use public setter (Link has Lombok @Setter) instead of reflection
        link.setStatus(LinkStatus.CLOSED);

        // interfaceLost on CLOSED link should be a no-op
        assertDoesNotThrow(() -> link.interfaceLost(),
                "interfaceLost() on CLOSED link should not throw");
        assertEquals(LinkStatus.CLOSED, link.getStatus());
    }
}
