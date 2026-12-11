package examples;

import io.reticulum.Reticulum;
import io.reticulum.Transport;
import io.reticulum.destination.Destination;
import io.reticulum.destination.DestinationType;
import io.reticulum.destination.Direction;
import io.reticulum.identity.Identity;
import io.reticulum.link.Link;
import io.reticulum.link.LinkStatus;
import io.reticulum.packet.Packet;
import io.reticulum.packet.PacketReceiptStatus;
import org.apache.commons.codec.binary.Hex;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static io.reticulum.identity.IdentityKnownDestination.recall;

/**
 * Step 13: Destination encryption types — PLAIN, SINGLE, GROUP (P-04/05/06, D-01/02/03).
 * <p>
 * Tests that each destination type correctly encrypts/decrypts packets against
 * a Python RNS peer.
 * <p>
 * PLAIN and GROUP destinations cannot be announced (RNS only announces SINGLE
 * destinations) and cannot carry links (a link needs the destination identity
 * key material). They are exercised with directly addressed packets instead:
 * the Python server logs the two destination hashes and the GROUP key, and the
 * client builds matching outbound destinations plus pre-agreed inbound echo
 * destinations from the same material.
 * <p>
 * Usage: {@code Step13EncryptionClient <config-dir> <plain-hash> <single-hash>
 * <group-hash> <group-public-key> <group-key>}
 * Exits 0 on success, 1 on failure.
 */
public class Step13EncryptionClient {

    private static final String APP_NAME = "step13";
    private static final String PROBE_TEXT = "encryption-type-probe";

    private static final long PATH_TIMEOUT_MS = LiveTestTimeout.pathTimeoutMs();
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
        if (args.length != 6) {
            System.err.println("usage: Step13EncryptionClient <config-dir> <plain> <single> <group> <group-pub> <group-key>");
            System.exit(2);
        }

        var configDir = Path.of(args[0]).toAbsolutePath().toString();
        var hashPlain = Hex.decodeHex(args[1].trim());
        var hashSingle = Hex.decodeHex(args[2].trim());
        var hashGroup = Hex.decodeHex(args[3].trim());
        var groupPubKey = Hex.decodeHex(args[4].trim());
        var groupKey = Hex.decodeHex(args[5].trim());

        new Reticulum(configDir);
        var transport = Transport.getInstance();

        // SINGLE first: awaiting its announce guarantees the interface is
        // connected before the unannounced PLAIN/GROUP packets are sent.
        testSingle(hashSingle, transport);
        testPlain(hashPlain);
        testGroup(hashGroup, groupPubKey, groupKey);

        System.out.println();
        System.out.println("[step13] All encryption types verified against Python RNS.");
        System.out.println("[step13] RESULT: PASS");
        System.exit(0);
    }

    /**
     * PLAIN destinations carry no key material and are not announced, so the
     * probe is sent as a directly addressed packet and the server echoes it to
     * a pre-agreed PLAIN destination hash that both sides can derive.
     */
    private static void testPlain(byte[] hash) throws Exception {
        report("plain", "start", "hash=" + Hex.encodeHexString(hash) + " type=PLAIN");

        var destination = new Destination(null, Direction.OUT, DestinationType.PLAIN, APP_NAME, "plain");
        if (!Arrays.equals(destination.getHash(), hash)) {
            fail("plain", "hash", "derived=" + Hex.encodeHexString(destination.getHash()));
        }

        var echoDestination = new Destination(null, Direction.IN, DestinationType.PLAIN, APP_NAME, "plain-echo");
        var received = new AtomicReference<byte[]>();
        var latch = new CountDownLatch(1);
        echoDestination.setPacketCallback((data, packet) -> {
            received.set(data);
            latch.countDown();
        });

        var probe = PROBE_TEXT.getBytes();
        new Packet(destination, probe).send();
        report("plain", "send", "sent " + probe.length + " bytes unencrypted");

        if (!latch.await(RECV_TIMEOUT_S, TimeUnit.SECONDS)) {
            fail("plain", "recv", "no echo within " + RECV_TIMEOUT_S + "s");
        }
        if (!Arrays.equals(probe, received.get())) {
            fail("plain", "verify", "echo mismatch");
        }

        report("plain", "done", "PASS");
        System.out.println("[step13-plain] RESULT: PASS");
    }

    private static void testSingle(byte[] hash, Transport transport) throws Exception {
        report("single", "start", "hash=" + Hex.encodeHexString(hash) + " type=SINGLE");

        report("single", "path", "awaiting path");
        if (!transport.awaitPath(hash, PATH_TIMEOUT_MS, null)) {
            fail("single", "path", "no path to destination");
        }
        report("single", "path", "hops=" + transport.hopsTo(hash));

        var identity = recall(hash);
        if (identity == null) {
            fail("single", "identity", "could not recall identity");
        }
        report("single", "identity", "recalled");

        var destination = new Destination(identity, Direction.OUT, DestinationType.SINGLE, APP_NAME, "single");

        var established = new CountDownLatch(1);
        var link = new Link(destination);
        link.setLinkEstablishedCallback(l -> {
            report("single", "link", "established mode=" + l.getMode() + " rtt=" + l.getRtt() + "ms");
            established.countDown();
        });

        if (!established.await(LINK_TIMEOUT_S, TimeUnit.SECONDS)) {
            fail("single", "link", "not established within " + LINK_TIMEOUT_S + "s");
        }
        if (link.getStatus() != LinkStatus.ACTIVE) {
            fail("single", "link", "status=" + link.getStatus());
        }

        var probe = PROBE_TEXT.getBytes();
        report("single", "send", "sending " + probe.length + " bytes");

        var received = new AtomicReference<byte[]>();
        var latch = new CountDownLatch(1);

        link.setPacketCallback((data, p) -> {
            if (data != null) {
                report("single", "recv", "echo received " + data.length + " bytes");
                received.set(data);
                latch.countDown();
            }
        });

        var packet = new Packet(link, probe);
        var receipt = packet.send();
        if (receipt == null) {
            fail("single", "send", "null receipt");
        }

        if (!latch.await(RECV_TIMEOUT_S, TimeUnit.SECONDS)) {
            fail("single", "recv", "no echo within " + RECV_TIMEOUT_S + "s");
        }

        var echo = received.get();
        if (echo == null) {
            fail("single", "recv", "null echo");
        }
        if (!Arrays.equals(probe, echo)) {
            fail("single", "verify", "echo mismatch");
        }

        var delivered = false;
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(RECV_TIMEOUT_S);
        while (System.nanoTime() < deadline) {
            var status = receipt.getStatus();
            if (status == PacketReceiptStatus.DELIVERED) {
                delivered = true;
                report("single", "receipt", "DELIVERED rtt=" + receipt.getRtt() + "ms");
                break;
            }
            Thread.sleep(50);
        }

        if (!delivered) {
            fail("single", "receipt", "not DELIVERED after timeout, status=" + receipt.getStatus());
        }

        report("single", "done", "PASS");
        System.out.println("[step13-single] RESULT: PASS");

        link.teardown();
        Thread.sleep(200);
    }

    /**
     * GROUP destinations are symmetric: both peers must hold the same token
     * key, and neither can announce. The Python server hands over its public
     * identity (which is part of the destination hash) and the group key; the
     * probe is then a directly addressed packet encrypted with that token.
     */
    private static void testGroup(byte[] hash, byte[] groupPubKey, byte[] groupKey) throws Exception {
        report("group", "start", "hash=" + Hex.encodeHexString(hash) + " type=GROUP");

        var groupIdentity = new Identity(false);
        groupIdentity.loadPublicKey(groupPubKey);

        var destination = new Destination(groupIdentity, Direction.OUT, DestinationType.GROUP, APP_NAME, "group");
        destination.loadPrivateKey(groupKey);
        if (!Arrays.equals(destination.getHash(), hash)) {
            fail("group", "hash", "derived=" + Hex.encodeHexString(destination.getHash()));
        }

        var echoDestination = new Destination(groupIdentity, Direction.IN, DestinationType.GROUP, APP_NAME, "group-echo");
        echoDestination.loadPrivateKey(groupKey);

        var received = new AtomicReference<byte[]>();
        var latch = new CountDownLatch(1);
        echoDestination.setPacketCallback((data, packet) -> {
            received.set(data);
            latch.countDown();
        });

        var probe = PROBE_TEXT.getBytes();
        new Packet(destination, probe).send();
        report("group", "send", "sent " + probe.length + " bytes with the group token");

        if (!latch.await(RECV_TIMEOUT_S, TimeUnit.SECONDS)) {
            fail("group", "recv", "no echo within " + RECV_TIMEOUT_S + "s");
        }
        if (!Arrays.equals(probe, received.get())) {
            fail("group", "verify", "echo mismatch");
        }

        report("group", "done", "PASS");
        System.out.println("[step13-group] RESULT: PASS");
    }
}
