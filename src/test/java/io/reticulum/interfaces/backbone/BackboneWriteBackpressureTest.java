package io.reticulum.interfaces.backbone;

import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * When a Backbone channel's event loop is stuck (musiqo, test-25b: deadlocked in
 * Channel.receive), packets sent from other threads must be dropped once the write water mark
 * is reached, not queued on the loop without limit until the heap is full.
 */
class BackboneWriteBackpressureTest {

    @Test
    void writesToStuckEventLoopAreDroppedNotQueued() throws Exception {
        EventLoopGroup serverGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        EventLoopGroup clientGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        var release = new CountDownLatch(1);
        try {
            Channel server = new ServerBootstrap()
                    .group(serverGroup)
                    .channel(NioServerSocketChannel.class)
                    .childHandler(new ChannelInitializer<SocketChannel>() {
                        @Override
                        protected void initChannel(SocketChannel ch) { }
                    })
                    .bind(new InetSocketAddress("127.0.0.1", 0)).sync().channel();
            Channel client = new Bootstrap()
                    .group(clientGroup)
                    .channel(NioSocketChannel.class)
                    .option(ChannelOption.WRITE_BUFFER_WATER_MARK, BackboneClientInterface.WRITE_WATER_MARK)
                    .handler(new ChannelInitializer<SocketChannel>() {
                        @Override
                        protected void initChannel(SocketChannel ch) { }
                    })
                    .connect(server.localAddress()).sync().channel();

            var iface = new BackboneClientInterface("test", client, false);
            iface.getOnline().set(true);

            // Freeze the client's event loop, as the deadlock did.
            var stuck = new CountDownLatch(1);
            client.eventLoop().execute(() -> {
                stuck.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            stuck.await();

            byte[] packet = new byte[500];
            int sends = 3 * BackboneClientInterface.WRITE_WATER_MARK.high() / packet.length;
            for (int i = 0; i < sends; i++) {
                iface.processOutgoing(packet);
            }

            assertFalse(client.isWritable(), "high water mark reached");
            long dropped = iface.getDroppedWrites().get();
            assertTrue(dropped > sends / 2, "most packets dropped, got " + dropped + " of " + sends);
        } finally {
            release.countDown();
            clientGroup.shutdownGracefully().sync();
            serverGroup.shutdownGracefully().sync();
        }
    }
}
