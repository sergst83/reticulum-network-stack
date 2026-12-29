package examples;

import io.reticulum.Reticulum;
import io.reticulum.destination.Destination;
import io.reticulum.destination.DestinationType;
import io.reticulum.destination.Direction;
import io.reticulum.destination.ProofStrategy;
import io.reticulum.identity.Identity;
import io.reticulum.packet.Packet;
import org.apache.commons.codec.binary.Hex;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import java.util.function.BiConsumer;

/**
 * Step 17a: Stamp enforcement server — listens for packets and echoes them back.
 * <p>
 * Usage: {@code Step17StampServer <config-dir> <port>}
 */
public class Step17StampServer {

    private static final Logger log = LoggerFactory.getLogger(Step17StampServer.class);

    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            System.err.println("usage: Step17StampServer <config-dir> <port>");
            System.exit(2);
        }

        var configDir = Path.of(args[0]).toAbsolutePath().toString();
        var port = Integer.parseInt(args[1]);

        var reticulum = new Reticulum(configDir);

        var identity = new Identity();
        var destination = new Destination(identity, Direction.IN, DestinationType.SINGLE, "step17", "stamp");
        // Prove incoming DATA so the client's receipt reaches DELIVERED.
        destination.setProofStrategy(ProofStrategy.PROVE_ALL);

        var receivedCount = new AtomicInteger(0);

        BiConsumer<byte[], Packet> packetHandler = (data, packet) -> {
            int count = receivedCount.incrementAndGet();
            log.info("[step17] received packet #{} size={}", count, data != null ? data.length : 0);
        };
        destination.setPacketCallback(packetHandler);

        destination.announce();
        log.info("[step17] destination <{}> listening on port {}",
                Hex.encodeHexString(destination.getHash()), port);

        // Re-announce periodically: the client connects after the initial
        // announce, so a single announce is never seen and no path forms.
        var announcer = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(3_000);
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

        // Stay up until the harness tears this process down.
        Thread.sleep(Long.MAX_VALUE);
    }
}
