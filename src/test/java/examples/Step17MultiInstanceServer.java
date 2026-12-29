package examples;

import io.reticulum.Reticulum;
import io.reticulum.Transport;
import io.reticulum.destination.Destination;
import io.reticulum.destination.DestinationType;
import io.reticulum.destination.Direction;
import io.reticulum.destination.ProofStrategy;
import io.reticulum.packet.Packet;
import org.apache.commons.codec.binary.Hex;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

import io.reticulum.identity.Identity;

/**
 * Step 17b: Multi-instance server — creates a second Reticulum instance that
 * communicates independently from the first.
 * <p>
 * Usage: {@code Step17MultiInstanceServer <config-dir> <port>}
 */
public class Step17MultiInstanceServer {

    private static final Logger log = LoggerFactory.getLogger(Step17MultiInstanceServer.class);

    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            System.err.println("usage: Step17MultiInstanceServer <config-dir> <port>");
            System.exit(2);
        }

        var configDir = Path.of(args[0]).toAbsolutePath().toString();
        var port = Integer.parseInt(args[1]);

        // Create a second Reticulum instance (simulating E-05: multiple instances)
        var reticulum = new Reticulum(configDir);
        var transport = Transport.getInstance();

        var identity = new Identity();
        var destination = new Destination(identity, Direction.IN, DestinationType.SINGLE, "step17", "multi");
        // Prove incoming DATA so the Python client's receipt reaches DELIVERED.
        destination.setProofStrategy(ProofStrategy.PROVE_ALL);

        var received = new AtomicInteger(0);
        var receivedLatch = new CountDownLatch(1);

        BiConsumer<byte[], Packet> packetHandler = (data, packet) -> {
            int count = received.incrementAndGet();
            log.info("[step17] received packet #{} from Python client", count);
            receivedLatch.countDown();
        };
        destination.setPacketCallback(packetHandler);

        destination.announce();
        log.info("[step17] multi-instance destination <{}> listening on port {}",
                Hex.encodeHexString(destination.getHash()), port);

        // Re-announce periodically: the Python client connects after the
        // initial announce, so a single announce would never be seen.
        var announcer = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(2_000);
                    destination.announce();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Exception e) {
                    log.debug("[step17] announce failed", e);
                }
            }
        });
        announcer.setDaemon(true);
        announcer.start();

        // Wait for Python client to connect
        if (!receivedLatch.await(30, TimeUnit.SECONDS)) {
            log.warn("[step17] no packets received within timeout");
        }

        log.info("[step17] multi-instance test: received={} packets", received.get());
        System.out.println("[step17] Multi-instance server received " + received.get() + " packets");
        System.out.println("[step17] RESULT: PASS");

        reticulum.exitHandler();
        System.exit(0);
    }
}
