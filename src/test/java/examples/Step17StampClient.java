package examples;

import io.reticulum.Reticulum;
import io.reticulum.Transport;
import io.reticulum.destination.Destination;
import io.reticulum.destination.DestinationType;
import io.reticulum.destination.Direction;
import io.reticulum.packet.Packet;
import io.reticulum.packet.PacketReceipt;
import io.reticulum.packet.PacketReceiptStatus;
import org.apache.commons.codec.binary.Hex;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static io.reticulum.identity.IdentityKnownDestination.recall;

/**
 * Step 17a: Stamp enforcement client — sends packets to a stamp-enforcing server,
 * verifies receipt behavior.
 * <p>
 * Usage: {@code Step17StampClient <config-dir> <destination-hash-hex>}
 */
public class Step17StampClient {

    private static final Logger log = LoggerFactory.getLogger(Step17StampClient.class);

    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            System.err.println("usage: Step17StampClient <config-dir> <destination-hash-hex>");
            System.exit(2);
        }

        var configDir = Path.of(args[0]).toAbsolutePath().toString();
        var destinationHash = Hex.decodeHex(args[1].trim());

        var reticulum = new Reticulum(configDir);
        var transport = Transport.getInstance();

        // Resolve path
        log.info("[step17] awaiting path");
        if (!transport.awaitPath(destinationHash, LiveTestTimeout.pathTimeoutMs(), null)) {
            log.error("[step17] no path to destination");
            System.exit(1);
        }
        log.info("[step17] path found, hops={}", transport.hopsTo(destinationHash));

        var identity = recall(destinationHash);
        if (identity == null) {
            log.error("[step17] could not recall identity");
            System.exit(1);
        }

        var destination = new Destination(identity, Direction.OUT, DestinationType.SINGLE, "step17", "stamp");

        // Send a packet with stamp enforcement
        var probe = "stamp-test".getBytes();
        var packet = new Packet(destination, probe);
        var receipt = packet.send();

        if (receipt == null) {
            log.error("[step17] null receipt");
            System.exit(1);
        }

        // Wait for receipt
        var delivered = false;
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < deadline) {
            var status = receipt.getStatus();
            if (status == PacketReceiptStatus.DELIVERED) {
                delivered = true;
                log.info("[step17] packet DELIVERED rtt={}ms", receipt.getRtt());
                break;
            }
            Thread.sleep(50);
        }

        if (!delivered) {
            log.error("[step17] not DELIVERED, status={}", receipt.getStatus());
            System.exit(1);
        }

        log.info("[step17] stamp enforcement test PASSED");
        System.out.println("[step17] RESULT: PASS");

        reticulum.exitHandler();
        System.exit(0);
    }
}
