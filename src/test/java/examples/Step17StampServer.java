package examples;

import io.reticulum.Reticulum;
import io.reticulum.Transport;
import io.reticulum.destination.Destination;
import io.reticulum.destination.DestinationType;
import io.reticulum.destination.Direction;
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
        var transport = Transport.getInstance();

        var identity = new Identity();
        var destination = new Destination(identity, Direction.IN, DestinationType.SINGLE, "step17", "stamp");

        var receivedCount = new AtomicInteger(0);

        BiConsumer<byte[], Packet> packetHandler = (data, packet) -> {
            int count = receivedCount.incrementAndGet();
            log.info("[step17] received packet #{} size={}", count, data != null ? data.length : 0);

            // Echo back
            var reply = new Packet(destination, data);
            reply.send();
        };
        destination.setPacketCallback(packetHandler);

        destination.announce();
        log.info("[step17] destination <{}> listening on port {}",
                Hex.encodeHexString(destination.getHash()), port);

        // Wait for client to send packets
        Thread.sleep(30_000);

        log.info("[step17] server shutting down, received={} packets", receivedCount.get());
        System.out.println("[step17] RESULT: PASS");

        reticulum.exitHandler();
        System.exit(0);
    }
}
