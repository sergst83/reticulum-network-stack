package io.reticulum.interfaces;

import io.netty.channel.ChannelOption;
import io.netty.channel.epoll.EpollChannelOption;
import io.netty.channel.socket.nio.NioChannelOption;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;

import java.net.SocketOption;
import java.nio.channels.SocketChannel;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Socket options that make a dead TCP connection fail within seconds, as
 * {@code set_timeouts_linux()} in RNS/Interfaces/TCPInterface.py and BackboneInterface.py.
 *
 * <p>Without them the operating system decides: an idle dead connection is noticed after two
 * hours, one with unacknowledged data after about 15 minutes (Linux {@code tcp_retries2}).
 *
 * <p>The keepalive options cover idle connections. {@code TCP_USER_TIMEOUT} covers connections
 * with unacknowledged data, but Java offers it only through Netty's epoll transport; on NIO that
 * case is left to the operating system, except after a suspend (see {@link ResumeWatch}).
 * Options the platform does not have are left out.
 */
@Slf4j
@UtilityClass
public class SocketTimeouts {

    static final int TCP_USER_TIMEOUT_MS = 24_000;
    static final int TCP_PROBE_AFTER     = 5;  // seconds
    static final int TCP_PROBE_INTERVAL  = 2;  // seconds
    static final int TCP_PROBES          = 12;

    static final int I2P_USER_TIMEOUT_MS = 45_000;
    static final int I2P_PROBE_AFTER     = 10; // seconds
    static final int I2P_PROBE_INTERVAL  = 9;  // seconds
    static final int I2P_PROBES          = 5;

    /** The platform's Integer TCP options by name; empty where it has none. */
    private static final Map<String, SocketOption<Integer>> NIO_OPTIONS = findNioOptions();

    /**
     * @param epoll       whether the channel uses Netty's epoll transport, otherwise NIO
     * @param i2pTunneled whether the connection runs through an I2P tunnel, which is slower
     */
    public static Map<ChannelOption<Integer>, Integer> options(boolean epoll, boolean i2pTunneled) {
        int userTimeout = i2pTunneled ? I2P_USER_TIMEOUT_MS : TCP_USER_TIMEOUT_MS;
        int probeAfter  = i2pTunneled ? I2P_PROBE_AFTER : TCP_PROBE_AFTER;
        int interval    = i2pTunneled ? I2P_PROBE_INTERVAL : TCP_PROBE_INTERVAL;
        int probes      = i2pTunneled ? I2P_PROBES : TCP_PROBES;

        var options = new LinkedHashMap<ChannelOption<Integer>, Integer>();
        if (epoll) {
            options.put(EpollChannelOption.TCP_USER_TIMEOUT, userTimeout);
            options.put(EpollChannelOption.TCP_KEEPIDLE, probeAfter);
            options.put(EpollChannelOption.TCP_KEEPINTVL, interval);
            options.put(EpollChannelOption.TCP_KEEPCNT, probes);
        } else {
            putNio(options, "TCP_KEEPIDLE", probeAfter);
            putNio(options, "TCP_KEEPINTERVAL", interval);
            putNio(options, "TCP_KEEPCOUNT", probes);
        }
        return options;
    }

    private static void putNio(Map<ChannelOption<Integer>, Integer> options, String name, int value) {
        var option = NIO_OPTIONS.get(name);
        if (option != null) {
            options.put(NioChannelOption.of(option), value);
        }
    }

    /**
     * Looks the options up by name instead of through {@code jdk.net.ExtendedSocketOptions}: that
     * class is missing on Android and in runtimes without the jdk.net module.
     */
    @SuppressWarnings("unchecked")
    private static Map<String, SocketOption<Integer>> findNioOptions() {
        var found = new HashMap<String, SocketOption<Integer>>();
        try (var probe = SocketChannel.open()) {
            for (SocketOption<?> option : probe.supportedOptions()) {
                if (option.type() == Integer.class) {
                    found.put(option.name(), (SocketOption<Integer>) option);
                }
            }
        } catch (Exception | LinkageError e) {
            log.debug("Cannot list the TCP options of this platform, using its keepalive defaults", e);
        }
        return found;
    }
}
