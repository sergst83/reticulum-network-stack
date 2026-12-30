package io.reticulum.interfaces.local;

import io.reticulum.utils.CommonUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression for the shared-instance listener bug: accepting a plain TCP
 * client connection and then losing it must not end the process, the listener
 * must bind to loopback only, and the shared-instance state must actually
 * reach {@code Transport} through the interface methods.
 */
class LocalSharedInstanceTest {

    private final AtomicInteger terminationCode = new AtomicInteger(-1);
    private boolean terminationWasEnabled;

    @BeforeEach
    void captureTermination() {
        terminationWasEnabled = CommonUtils.isProcessTerminationEnabled();
        CommonUtils.setProcessTerminationEnabled(false);
        CommonUtils.setTerminationCallback(code -> terminationCode.set(code));
    }

    @AfterEach
    void restoreTermination() {
        CommonUtils.setProcessTerminationEnabled(terminationWasEnabled);
        CommonUtils.setTerminationCallback(null);
    }

    private static int freePort() throws IOException {
        try (var probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return probe.getLocalPort();
        }
    }

    @Test
    @DisplayName("shared-instance listener binds to loopback only")
    void listenerBindsLoopbackOnly() throws IOException {
        var server = new LocalServerInterface(freePort());
        try {
            assertTrue(server.getListenAddress().isLoopbackAddress(),
                    "shared-instance port must not be reachable from other hosts");
        } finally {
            server.closeListener();
        }
    }

    @Test
    @DisplayName("the listener reports itself as a local shared instance")
    void listenerIsLocalSharedInstance() throws IOException {
        var server = new LocalServerInterface(freePort());
        try {
            assertTrue(server.isLocalSharedInstance());
        } finally {
            server.closeListener();
        }
    }

    @Test
    @DisplayName("a connection accepted by the server is not a connection to a shared instance")
    void acceptedConnectionIsNotConnectedToSharedInstance() throws IOException, InterruptedException {
        try (var serverSocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
             var client = new Socket(InetAddress.getLoopbackAddress(), serverSocket.getLocalPort())) {
            var accepted = serverSocket.accept();
            var acceptedInterface = new LocalClientInterface("accepted client", accepted);
            try {
                assertEquals(false, acceptedInterface.isConnectedToSharedInstance(),
                        "a server-accepted connection must not be treated as a connection to a shared instance");
                acceptedInterface.start();
                // Closing the client end must tear the accepted interface down,
                // not end the process. See teardownAcceptedConnectionDoesNotExit.
                client.close();
                acceptedInterface.join(TimeUnit.SECONDS.toMillis(10));
                assertTrue(!acceptedInterface.isAlive(),
                        "accepted client interface thread did not finish after socket close");
            } finally {
                accepted.close();
            }
        }
    }

    @Test
    @DisplayName("teardown of a server-accepted connection does not end the process")
    void teardownAcceptedConnectionDoesNotExit() throws IOException {
        try (var serverSocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
             var client = new Socket(InetAddress.getLoopbackAddress(), serverSocket.getLocalPort())) {
            var accepted = serverSocket.accept();
            var acceptedInterface = new LocalClientInterface("accepted client", accepted);
            assertEquals(false, acceptedInterface.isConnectedToSharedInstance());
            acceptedInterface.teardown(false);
            assertEquals(-1, terminationCode.get(),
                    "tearing down a server-accepted client must not request process termination");
        }
    }

    @Test
    @DisplayName("an initiator connection to a shared instance reports the shared state")
    void initiatorConnectionIsConnectedToSharedInstance() throws IOException, InterruptedException {
        try (var serverSocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            var acceptedHolder = new java.util.concurrent.atomic.AtomicReference<Socket>();
            var acceptThread = new Thread(() -> {
                try {
                    acceptedHolder.set(serverSocket.accept());
                } catch (IOException e) {
                    // listener closed to end the test
                }
            }, "accept");
            acceptThread.start();

            var initiator = new LocalClientInterface("initiator", serverSocket.getLocalPort());
            acceptThread.join(TimeUnit.SECONDS.toMillis(5));
            try {
                assertTrue(initiator.isConnectedToSharedInstance(),
                        "an initiator connecting to a shared instance must report the shared state");
            } finally {
                var accepted = acceptedHolder.get();
                if (accepted != null) {
                    accepted.close();
                }
                initiator.detach();
            }
        }
    }
}