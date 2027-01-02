package io.reticulum.interfaces;

import io.netty.channel.Channel;
import io.netty.channel.epoll.EpollChannelOption;
import io.netty.channel.epoll.EpollSocketChannel;
import io.netty.channel.socket.nio.NioChannelOption;
import io.reticulum.interfaces.backbone.BackboneClientInterface;
import io.reticulum.interfaces.tcp.TCPClientInterface;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.channels.SocketChannel;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import static io.reticulum.interfaces.ResumeWatch.GRACE_TICKS;
import static io.reticulum.interfaces.ResumeWatch.SETTLE_TICKS;
import static io.reticulum.interfaces.ResumeWatch.TICK_MS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The client interfaces against a real socket that accepts connections and never answers. */
@Timeout(30)
class StreamConnectionSocketTest {

    private static BackboneClientInterface backbone(int port) {
        var client = new BackboneClientInterface();
        client.setInterfaceName("backbone");
        client.setTargetHost("127.0.0.1");
        client.setTargetPort(port);
        return client;
    }

    private static TCPClientInterface tcp(int port) {
        var client = new TCPClientInterface();
        client.setInterfaceName("tcp");
        client.setTargetHost("127.0.0.1");
        client.setTargetPort(port);
        return client;
    }

    private static Channel awaitChannel(StreamConnection client) throws InterruptedException {
        Channel channel;
        while ((channel = client.currentChannel()) == null) {
            Thread.sleep(10);
        }
        return channel;
    }

    private static void assertReconnectsAfterSuspend(
            AbstractConnectionInterface client, ServerSocket server) throws Exception {
        var connection = (StreamConnection) client;
        assertNull(connection.currentChannel());
        client.launch();
        try (var first = server.accept()) {
            var before = awaitChannel(connection);
            first.setSoTimeout(5_000);

            var now = new AtomicLong();
            var watch = new ResumeWatch(() -> List.of(client), now::get);
            now.addAndGet(3_600_000);
            watch.tick();
            for (int i = 0; i < SETTLE_TICKS + GRACE_TICKS; i++) {
                now.addAndGet(TICK_MS);
                watch.tick();
            }

            while (first.getInputStream().read() != -1) {
                // the tunnel request may arrive first
            }
            try (var second = server.accept()) {
                assertNotNull(second);
                assertNotSame(before, awaitChannel(connection));
            }
        } finally {
            client.detach();
        }
    }

    @Test
    void backboneClientReconnectsAfterSuspend() throws Exception {
        try (var server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            assertReconnectsAfterSuspend(backbone(server.getLocalPort()), server);
        }
    }

    @Test
    void tcpClientReconnectsAfterSuspend() throws Exception {
        try (var server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            assertReconnectsAfterSuspend(tcp(server.getLocalPort()), server);
        }
    }

    @Test
    void clientSocketsCarryTheReferenceTimeouts() throws Exception {
        try (var server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            var i2p = tcp(server.getLocalPort());
            i2p.setI2pTunneled(true);
            assertTimeouts(backbone(server.getLocalPort()), 24_000, 5, 2, 12);
            assertTimeouts(tcp(server.getLocalPort()), 24_000, 5, 2, 12);
            assertTimeouts(i2p, 45_000, 10, 9, 5);
        }
    }

    private static void assertTimeouts(
            AbstractConnectionInterface client, int userTimeout, int idle, int interval, int count) throws Exception {
        client.launch();
        try {
            var channel = awaitChannel((StreamConnection) client);
            if (channel instanceof EpollSocketChannel) {
                var config = channel.config();
                assertEquals(userTimeout, config.getOption(EpollChannelOption.TCP_USER_TIMEOUT));
                assertEquals(idle, config.getOption(EpollChannelOption.TCP_KEEPIDLE));
                assertEquals(interval, config.getOption(EpollChannelOption.TCP_KEEPINTVL));
                assertEquals(count, config.getOption(EpollChannelOption.TCP_KEEPCNT));
            } else {
                assertNioOption(channel, "TCP_KEEPIDLE", idle);
                assertNioOption(channel, "TCP_KEEPINTERVAL", interval);
                assertNioOption(channel, "TCP_KEEPCOUNT", count);
            }
        } finally {
            client.detach();
        }
    }

    private static void assertNioOption(Channel channel, String name, int expected) throws Exception {
        try (var probe = SocketChannel.open()) {
            for (var option : probe.supportedOptions().stream()
                    .filter(o -> o.name().equals(name)).collect(Collectors.toList())) {
                assertEquals(expected, channel.config().getOption(NioChannelOption.of(option)), name);
            }
        }
    }
}
