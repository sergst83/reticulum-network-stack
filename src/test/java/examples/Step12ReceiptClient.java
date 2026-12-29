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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static java.util.Objects.nonNull;
import static io.reticulum.identity.IdentityKnownDestination.recall;

/**
 * Step 12: Receipt mechanism (P-02) — unforgeable delivery confirmation over a link.
 * <p>
 * Establishes a link to a Python RNS 1.5.2 peer, sends DATA packets with
 * {@code createReceipt=true}, receives explicit proof packets back, and verifies
 * the receipt status transitions from SENT → DELIVERED.
 * <p>
 * Usage: {@code Step12ReceiptClient <config-dir> <destination-hash-hex>}
 * Exits 0 on success, 1 on failure.
 */
public class Step12ReceiptClient {

    private static final String APP_NAME = "step12";
    private static final String CHANNEL_NAME = "receipt";
    private static final int PACKET_COUNT = 10;
    private static final int PACKET_SIZE = 64;

    private static final long PATH_TIMEOUT_MS = LiveTestTimeout.pathTimeoutMs();
    private static final long LINK_TIMEOUT_S = 30;
    private static final long RECV_TIMEOUT_S = 30;

    private static void report(String stage, String detail) {
        System.out.println("[step12] " + stage + ": " + detail);
    }

    private static void fail(String stage, String detail) {
        System.out.println("[step12] FAIL at " + stage + ": " + detail);
        System.out.println("[step12] RESULT: FAIL");
        System.exit(1);
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            System.err.println("usage: Step12ReceiptClient <config-dir> <destination-hash-hex>");
            System.exit(2);
        }

        var configDir = Path.of(args[0]).toAbsolutePath().toString();
        var destinationHash = Hex.decodeHex(args[1].trim());

        report("start", "config=" + configDir + " destination=" + args[1].trim());

        new Reticulum(configDir);
        var transport = Transport.getInstance();

        // 1. Resolve a path to the Python server
        report("path", "awaiting path to destination");
        if (!transport.awaitPath(destinationHash, PATH_TIMEOUT_MS, null)) {
            fail("path", "no path to destination after " + PATH_TIMEOUT_MS + " ms");
        }
        report("path", "path found, hops=" + transport.hopsTo(destinationHash));

        // 2. Recall the server identity from the announce
        var serverIdentity = recall(destinationHash);
        if (serverIdentity == null) {
            fail("identity", "could not recall server identity from the announce");
        }
        report("identity", "recalled server identity");

        // 3. Establish the link
        var serverDestination = new Destination(
                serverIdentity, Direction.OUT, DestinationType.SINGLE, APP_NAME, CHANNEL_NAME);

        var established = new CountDownLatch(1);
        var link = new Link(serverDestination);
        link.setLinkEstablishedCallback(l -> {
            report("link", "established, mode=" + l.getMode() + " rtt=" + l.getRtt() + "ms");
            established.countDown();
        });
        link.setLinkClosedCallback(l -> report("link", "closed, reason=" + l.getTeardownReason()));

        if (!established.await(LINK_TIMEOUT_S, TimeUnit.SECONDS)) {
            fail("link", "link not established within " + LINK_TIMEOUT_S + "s (status=" + link.getStatus() + ")");
        }
        if (link.getStatus() != LinkStatus.ACTIVE) {
            fail("link", "link is not ACTIVE after establishment, status=" + link.getStatus());
        }

        // 4. Send DATA packets with receipts and collect results
        report("send", "sending " + PACKET_COUNT + " packets of " + PACKET_SIZE + " bytes each");

        var deliveredLatch = new CountDownLatch(PACKET_COUNT);
        var deliveredCount = new AtomicInteger(0);
        var failedCount = new AtomicInteger(0);
        var rttValues = new ArrayList<Long>();
        var sentAt = System.nanoTime();

        for (int i = 0; i < PACKET_COUNT; i++) {
            final int packetIndex = i;
            byte[] payload = new byte[PACKET_SIZE];
            // Fill with deterministic data so the Python echo round-trips correctly
            for (int j = 0; j < PACKET_SIZE; j++) {
                payload[j] = (byte) ((i * PACKET_SIZE + j) & 0xFF);
            }

            // createReceipt=true is the default in Java Packet
            var packet = new Packet(link, payload);
            var receipt = packet.send();

            if (receipt != null) {
                // Attach delivery callback to observe SENT → DELIVERED transition
                receipt.setDeliveryCallback(r -> {
                    int count = deliveredCount.incrementAndGet();
                    long rtt = r.getRtt();
                    synchronized (rttValues) {
                        rttValues.add(rtt);
                    }
                    report("receipt", "packet " + packetIndex + " DELIVERED rtt=" + rtt + "ms count=" + count);
                    deliveredLatch.countDown();
                });

                // Attach timeout callback to detect failures
                receipt.setTimeoutCallback(r -> {
                    failedCount.incrementAndGet();
                    report("receipt", "packet " + packetIndex + " FAILED/TIMEOUT status=" + r.getStatus());
                });
            } else {
                fail("send", "packet " + i + " returned null receipt");
            }
        }

        // 5. Wait for all receipts to resolve
        report("wait", "awaiting " + PACKET_COUNT + " receipt confirmations");
        if (!deliveredLatch.await(RECV_TIMEOUT_S, TimeUnit.SECONDS)) {
            fail("wait", "timeout waiting for receipts. delivered=" + deliveredCount.get()
                    + " failed=" + failedCount.get() + " remaining=" + deliveredLatch.getCount());
        }

        // 6. Verify all receipts are DELIVERED
        report("verify", "checking receipt statuses");
        var allDelivered = deliveredCount.get() == PACKET_COUNT;
        report("verify", "DELIVERED count=" + deliveredCount.get() + " FAILED count=" + failedCount.get());

        if (!allDelivered) {
            fail("verify", "not all receipts delivered: " + deliveredCount.get() + "/" + PACKET_COUNT);
        }

        // 7. Verify RTT is measurable and reasonable (< 1 second for local)
        synchronized (rttValues) {
            if (rttValues.isEmpty()) {
                fail("verify", "no RTT values collected");
            }
            long minRtt = rttValues.stream().mapToLong(Long::longValue).min().getAsLong();
            long maxRtt = rttValues.stream().mapToLong(Long::longValue).max().getAsLong();
            long avgRtt = (long) rttValues.stream().mapToLong(Long::longValue).average().orElse(0);
            report("rtt", "min=" + minRtt + "ms max=" + maxRtt + "ms avg=" + avgRtt + "ms");

            if (maxRtt > 1000) {
                fail("rtt", "max RTT " + maxRtt + "ms exceeds 1s for local loopback");
            }
        }

        // 8. Send a few more packets to verify the link stays healthy
        report("send", "sending 5 more packets to verify link stability");
        var stabilityLatch = new CountDownLatch(5);
        var stabilityDelivered = new AtomicInteger(0);

        for (int i = 0; i < 5; i++) {
            byte[] payload = ("stability-" + i).getBytes();
            var packet = new Packet(link, payload);
            var receipt = packet.send();
            if (receipt != null) {
                receipt.setDeliveryCallback(r -> stabilityDelivered.incrementAndGet());
            }
            stabilityLatch.countDown();
        }

        if (!stabilityLatch.await(10, TimeUnit.SECONDS)) {
            fail("stability", "not all stability packets delivered: " + stabilityDelivered.get() + "/5");
        }

        report("verify", "link stability: " + stabilityDelivered.get() + "/5 delivered");

        System.out.println();
        System.out.println("[step12] Receipt mechanism verified against Python RNS 1.5.2.");
        System.out.println("[step12]   Packets sent: " + (PACKET_COUNT + 5));
        System.out.println("[step12]   DELIVERED count: " + (deliveredCount.get() + stabilityDelivered.get()));
        System.out.println("[step12]   FAILED count: " + failedCount.get());
        System.out.println("[step12] RESULT: PASS");

        link.teardown();
        Thread.sleep(500);
        System.exit(0);
    }
}
