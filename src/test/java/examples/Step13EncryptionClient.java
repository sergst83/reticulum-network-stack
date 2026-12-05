package examples;

import io.reticulum.Reticulum;
import io.reticulum.Transport;
import io.reticulum.destination.Destination;
import io.reticulum.destination.DestinationType;
import io.reticulum.destination.Direction;
import io.reticulum.link.Link;
import io.reticulum.link.LinkStatus;
import io.reticulum.packet.Packet;
import io.reticulum.packet.PacketReceipt;
import io.reticulum.packet.PacketReceiptStatus;
import org.apache.commons.codec.binary.Hex;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static java.util.Objects.nonNull;
import static io.reticulum.identity.IdentityKnownDestination.recall;

/**
 * Step 13: Destination encryption types — PLAIN, SINGLE, GROUP (P-04/05/06, D-01/02/03).
 * <p>
 * Tests that each destination type correctly encrypts/decrypts packets against
 * a Python RNS 1.5.2 peer.
 * <p>
 * Usage: {@code Step13EncryptionClient <config-dir> <plain-hash> <single-hash> <group-hash>}
 * Exits 0 on success, 1 on failure.
 */
public class Step13EncryptionClient {

    private static final String APP_NAME = "step13";
    private static final String PROBE_TEXT = "encryption-type-probe";

    private static final long PATH_TIMEOUT_MS = 30_000;
    private static final long LINK_TIMEOUT_S = 30;
    private static final long RECV_TIMEOUT_S = 30;

    private static void report(String type, String stage, String detail) {
        System.out.println("[step13-" + type + "] " + stage + ": " + detail);
    }

    private static void fail(String type, String stage, String detail) {
        System.out.println("[step13-" + type + "] FAIL at " + stage + ": " + detail);
        System.out.println("[step13-" + type + "] RESULT: FAIL");
        System.exit(1);
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 4) {
            System.err.println("usage: Step13EncryptionClient <config-dir> <plain> <single> <group>");
            System.exit(2);
        }

        var configDir = Path.of(args[0]).toAbsolutePath().toString();
        var hashPlain = Hex.decodeHex(args[1].trim());
        var hashSingle = Hex.decodeHex(args[2].trim());
        var hashGroup = Hex.decodeHex(args[3].trim());

        new Reticulum(configDir);
        var transport = Transport.getInstance();

        // Test each destination type
        testDestination("plain", hashPlain, DestinationType.PLAIN, transport, configDir);
        testDestination("single", hashSingle, DestinationType.SINGLE, transport, configDir);
        testDestination("group", hashGroup, DestinationType.GROUP, transport, configDir);

        System.out.println();
        System.out.println("[step13] All encryption types verified against Python RNS 1.5.2.");
        System.out.println("[step13] RESULT: PASS");
        System.exit(0);
    }

    private static void testDestination(String type, byte[] hash, DestinationType destType,
                                         Transport transport, String configDir) throws Exception {
        report(type, "start", "hash=" + Hex.encodeHexString(hash) + " type=" + destType);

        // Resolve path
        report(type, "path", "awaiting path");
        if (!transport.awaitPath(hash, PATH_TIMEOUT_MS, null)) {
            fail(type, "path", "no path to destination");
        }
        report(type, "path", "hops=" + transport.hopsTo(hash));

        // Recall identity
        var identity = recall(hash);
        if (identity == null) {
            fail(type, "identity", "could not recall identity");
        }
        report(type, "identity", "recalled");

        // Create destination with correct type
        var destination = new Destination(identity, Direction.OUT, destType, APP_NAME, type);

        // Establish link
        var established = new CountDownLatch(1);
        var link = new Link(destination);
        link.setLinkEstablishedCallback(l -> {
            report(type, "link", "established mode=" + l.getMode() + " rtt=" + l.getRtt() + "ms");
            established.countDown();
        });

        if (!established.await(LINK_TIMEOUT_S, TimeUnit.SECONDS)) {
            fail(type, "link", "not established within " + LINK_TIMEOUT_S + "s");
        }
        if (link.getStatus() != LinkStatus.ACTIVE) {
            fail(type, "link", "status=" + link.getStatus());
        }

        // Send packet with receipt and wait for echo
        var probe = PROBE_TEXT.getBytes();
        report(type, "send", "sending " + probe.length + " bytes");

        var received = new AtomicReference<byte[]>();
        var latch = new CountDownLatch(1);

        // Register a packet callback on the link to catch the echo
        link.setPacketCallback((data, p) -> {
            if (p != null && p.getData() != null) {
                report(type, "recv", "echo received " + p.getData().length + " bytes");
                received.set(p.getData());
                latch.countDown();
            }
        });

        var packet = new Packet(link, probe);
        var receipt = packet.send();
        if (receipt == null) {
            fail(type, "send", "null receipt");
        }

        // Wait for echo
        if (!latch.await(RECV_TIMEOUT_S, TimeUnit.SECONDS)) {
            fail(type, "recv", "no echo within " + RECV_TIMEOUT_S + "s");
        }

        var echo = received.get();
        if (echo == null) {
            fail(type, "recv", "null echo");
        }

        // Verify echo matches original
        if (!java.util.Arrays.equals(probe, echo)) {
            fail(type, "verify", "echo mismatch");
        }

        // Verify receipt eventually resolves to DELIVERED
        var delivered = false;
        var deadline = System.nanoTime() + (int) TimeUnit.SECONDS.toNanos(RECV_TIMEOUT_S);
        while (System.nanoTime() < deadline) {
            var status = receipt.getStatus();
            if (status == PacketReceiptStatus.DELIVERED) {
                delivered = true;
                report(type, "receipt", "DELIVERED rtt=" + receipt.getRtt() + "ms");
                break;
            }
            Thread.sleep(50);
        }

        if (!delivered) {
            fail(type, "receipt", "not DELIVERED after timeout, status=" + receipt.getStatus());
        }

        report(type, "done", "PASS");
        System.out.println("[step13-" + type + "] RESULT: PASS");

        link.teardown();
        Thread.sleep(200);
    }
}
