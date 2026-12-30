package examples;

import io.reticulum.interfaces.local.LocalClientInterface;
import io.reticulum.utils.CommonUtils;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Live regression for the shared-instance listener bug ({@code share_instance:
 * true}).
 *
 * <p>The node's {@code LocalServerInterface} accepts connections; a slot the
 * server accepted is a connection *from* a client, not a connection *to* a
 * shared instance. With the old code the server-accepted
 * {@code LocalClientInterface} reported {@code isConnectedToSharedInstance ==
 * true}, so the next write failure on that socket (a plain connect+close from
 * {@code nc <node> 37428} is enough — the node's next announce does the write)
 * ran {@code teardown(false)} and ended the process with "Permanently lost
 * connection to local shared RNS instance. Exiting now."
 *
 * <p>This harness builds a server-accepted {@code LocalClientInterface} over a
 * closed socket and drives {@code processOutgoing} on it — exactly the write
 * failure teardown path — and verifies that no process termination is
 * requested. Post-fix the slot reports not-shared and teardown does not exit;
 * if the flag regresses to {@code true}, the exit path fires and the harness
 * fails.
 *
 * <p>Exits 0 on success, 1 on failure. No Python reference peer is required.
 */
public class StepSharedInstanceRegression {

    private static final AtomicInteger terminationCode = new AtomicInteger(-1);

    private static void fail(String detail) {
        System.out.println("[step_shared_instance] FAIL: " + detail);
        System.out.println("[step_shared_instance] RESULT: FAIL");
        System.exit(1);
    }

    public static void main(String[] args) throws Exception {
        CommonUtils.setProcessTerminationEnabled(false);
        CommonUtils.setTerminationCallback(code -> terminationCode.set(code));

        // A server-accepted socket. Close it immediately to simulate the
        // client going away right after connect (a plain nc connect+close).
        int port;
        try (var probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = probe.getLocalPort();
        }
        ServerSocket serverSocket = new ServerSocket(port, 50, InetAddress.getLoopbackAddress());
        try (var client = new Socket(InetAddress.getLoopbackAddress(), port)) {
            Socket accepted = serverSocket.accept();
            try {
                var acceptedInterface = new LocalClientInterface("accepted client", accepted);
                if (acceptedInterface.isConnectedToSharedInstance()) {
                    fail("a server-accepted connection reports shared-instance state — the regression is present");
                }

                accepted.close();
                // Drives the write-failure teardown path, where the old code
                // called exit() and ended the node.
                acceptedInterface.processOutgoing(new byte[]{0x01, 0x02, 0x03});
            } finally {
                accepted.close();
            }
        } finally {
            serverSocket.close();
        }

        // Give the teardown thread a moment to run.
        Thread.sleep(1000);

        if (terminationCode.get() != -1) {
            fail("process termination was requested (code " + terminationCode.get()
                    + "); the accepted-client write failure still ends the node");
        }

        System.out.println("[step_shared_instance] accepted-client write failure did not request process termination.");
        System.out.println("[step_shared_instance] RESULT: PASS");
        System.exit(0);
    }
}