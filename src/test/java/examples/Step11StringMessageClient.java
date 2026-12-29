package examples;

import io.reticulum.Reticulum;
import io.reticulum.Transport;
import io.reticulum.channel.Channel;
import io.reticulum.destination.Destination;
import io.reticulum.destination.DestinationType;
import io.reticulum.destination.Direction;
import io.reticulum.link.Link;
import io.reticulum.link.LinkStatus;
import io.reticulum.message.StringMessage;
import org.apache.commons.codec.binary.Hex;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Objects.nonNull;
import static io.reticulum.identity.IdentityKnownDestination.recall;

/**
 * Step 11: StringMessage interop over a direct link to a Python RNS 1.5.2 peer.
 * <p>
 * Exercises the {@link Channel}-based StringMessage path — register the message
 * type, send a StringMessage, receive the echo reply, and verify the payload.
 * <p>
 * Run against a Python server that registers the same 'channeldemo/stringexample'
 * destination and echoes back any StringMessage it receives.
 * <p>
 * Usage: {@code Step11StringMessageClient <config-dir> <destination-hash-hex>}
 * Exits 0 on success, 1 on failure.
 */
public class Step11StringMessageClient {

    private static final String APP_NAME = "channeldemo";
    private static final String CHANNEL_NAME = "stringexample";
    private static final String PROBE_TEXT = "interop string message probe";

    private static final long PATH_TIMEOUT_MS = LiveTestTimeout.pathTimeoutMs();
    private static final long LINK_TIMEOUT_S = 30;
    private static final long REPLY_TIMEOUT_S = 30;

    private static void report(String stage, String detail) {
        System.out.println("[step11] " + stage + ": " + detail);
    }

    private static void fail(String stage, String detail) {
        System.out.println("[step11] FAIL at " + stage + ": " + detail);
        System.out.println("[step11] RESULT: FAIL");
        System.exit(1);
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            System.err.println("usage: Step11StringMessageClient <config-dir> <destination-hash-hex>");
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
            fail("path", "no path to destination after " + PATH_TIMEOUT_MS + " ms. "
                    + "Is the Python server announcing, and are both sides on the same interface?");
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
        var reply = new AtomicReference<StringMessage>();
        var replyReceived = new CountDownLatch(1);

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

        // 4. Get the channel and register StringMessage
        var channel = link.getChannel();
        channel.registerMessageType(new StringMessage(), false);
        channel.addMessageHandler(message -> {
            if (message instanceof StringMessage) {
                report("receive", "StringMessage received, data=" + new String(((StringMessage) message).getData(), UTF_8));
                reply.set((StringMessage) message);
                replyReceived.countDown();
            }
            return false;
        });

        // 5. Send a StringMessage over the channel
        report("send", "sending StringMessage with text \"" + PROBE_TEXT + "\"");
        var sentMessage = new StringMessage(PROBE_TEXT.getBytes(UTF_8));
        channel.send(sentMessage);

        if (!replyReceived.await(REPLY_TIMEOUT_S, TimeUnit.SECONDS)) {
            fail("reply", "no StringMessage reply within " + REPLY_TIMEOUT_S + "s");
        }

        var received = reply.get();
        if (received == null) {
            fail("verify", "reply callback was not invoked");
        }

        var receivedText = new String(received.getData(), UTF_8);
        report("reply", "received \"" + receivedText + "\"");

        // Python server echoes back with "echo: " prefix
        var expectedPrefix = "echo: ";
        if (!receivedText.startsWith(expectedPrefix)) {
            fail("verify", "reply missing echo prefix.\n  actual:   " + receivedText);
        }
        var echoedText = receivedText.substring(expectedPrefix.length());
        if (!PROBE_TEXT.equals(echoedText)) {
            fail("verify", "echoed text did not match.\n  expected: " + PROBE_TEXT + "\n  actual:   " + echoedText);
        }

        System.out.println();
        System.out.println("[step11] StringMessage interop verified against Python RNS 1.5.2.");
        System.out.println("[step11] RESULT: PASS");

        link.teardown();
        Thread.sleep(500);
        System.exit(0);
    }
}
