package io.reticulum;

import io.reticulum.destination.Destination;
import io.reticulum.destination.DestinationType;
import io.reticulum.destination.Direction;
import io.reticulum.identity.Identity;
import io.reticulum.identity.IdentityKnownDestination;
import io.reticulum.interfaces.ConnectionInterface;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static io.reticulum.constant.TransportConstant.PATH_REQUEST_GATE_TIMEOUT;
import static org.apache.commons.codec.binary.Hex.encodeHexString;
import static org.apache.commons.lang3.SystemUtils.getJavaIoTmpDir;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * An announce answering our own path request must get through while the interface is
 * ingress limiting ({@code RNS/Transport.py}, "Skipping ingress limit check"). Without the
 * exemption a node on a busy network never learns the paths it asks for: the answers are
 * held behind, or dropped after, 256 unrelated announces.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class IngressLimitPathResponseTest {

    @Mock
    Reticulum reticulumMock;

    @Mock
    ConnectionInterface busyInterface;

    private final List<String> remoteHashes = new ArrayList<>();
    private Path configPath;
    private Transport transport;

    @BeforeEach
    void init() {
        configPath = getJavaIoTmpDir().toPath();
        when(reticulumMock.getStoragePath()).thenReturn(configPath);
        when(reticulumMock.isConnectedToSharedInstance()).thenReturn(false);
        when(reticulumMock.isUseImplicitProof()).thenReturn(true);
        when(busyInterface.getHash()).thenReturn(new byte[16]);
        when(busyInterface.getInterfaceName()).thenReturn("busy");
        when(busyInterface.shouldIngressLimit()).thenReturn(true);
        when(busyInterface.getAnnounceRateTarget()).thenReturn(null);
        when(busyInterface.getHwMtu()).thenReturn(null);
        when(busyInterface.getIdentity()).thenReturn(null);
        when(busyInterface.getTunnelId()).thenReturn(null);

        transport = Transport.start(reticulumMock);
        transport.getInterfaces().add(busyInterface);
    }

    @AfterEach
    void destroy() throws Exception {
        transport.getInterfaces().remove(busyInterface);
        // Announced identities are remembered in static state that other tests compare
        var known = IdentityKnownDestination.class.getDeclaredField("KNOWN_DESTINATIONS");
        known.setAccessible(true);
        remoteHashes.forEach(((Map<?, ?>) known.get(null))::remove);
        Files.deleteIfExists(configPath.resolve("jreticulum.db"));
        Files.deleteIfExists(configPath.resolve("jreticulum.db.mv.db"));
    }

    @Test
    @DisplayName("An unsolicited announce is held while the interface is limiting")
    void unsolicitedAnnounceIsHeld() {
        var remote = remote("unsolicited");

        transport.inbound(remote.raw, busyInterface);

        verify(busyInterface).holdAnnounce(any());
        assertFalse(transport.hasPath(remote.hash));
    }

    @Test
    @DisplayName("The answer to a pending path request is processed despite limiting")
    void requestedPathGetsThrough() throws Exception {
        var remote = remote("requested");
        pathRequests().put(encodeHexString(remote.hash), Instant.now());

        transport.inbound(remote.raw, busyInterface);

        verify(busyInterface, never()).holdAnnounce(any());
        assertTrue(transport.hasPath(remote.hash));
    }

    @Test
    @DisplayName("A path request older than the gate timeout no longer exempts announces")
    void staleRequestDoesNotExempt() throws Exception {
        var remote = remote("stale");
        pathRequests().put(encodeHexString(remote.hash),
                Instant.now().minusSeconds(PATH_REQUEST_GATE_TIMEOUT + 5));

        transport.inbound(remote.raw, busyInterface);

        verify(busyInterface).holdAnnounce(any());
        assertFalse(transport.hasPath(remote.hash));
    }

    @Test
    @DisplayName("requestPath() registers the request the exemption looks for")
    void requestPathRegistersTheRequest() throws Exception {
        var remote = remote("api");

        transport.requestPath(remote.hash);

        assertTrue(pathRequests().containsKey(encodeHexString(remote.hash)));
    }

    /** A validly signed announce of a destination this node does not own. */
    private Remote remote(String aspect) {
        var destination = new Destination(new Identity(), Direction.IN, DestinationType.SINGLE, "ingresstest", aspect);
        var packet = destination.announce(null, true, null, null, false);
        packet.pack();
        transport.getDestinations().remove(destination);
        remoteHashes.add(encodeHexString(destination.getHash()));

        return new Remote(destination.getHash(), packet.getRaw());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Instant> pathRequests() throws ReflectiveOperationException {
        var field = Transport.class.getDeclaredField("pathRequests");
        field.setAccessible(true);
        return (Map<String, Instant>) field.get(transport);
    }

    private static final class Remote {
        final byte[] hash;
        final byte[] raw;

        Remote(byte[] hash, byte[] raw) {
            this.hash = hash;
            this.raw = raw;
        }
    }
}
