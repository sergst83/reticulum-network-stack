package io.reticulum.interfaces;

import io.netty.channel.Channel;
import lombok.extern.slf4j.Slf4j;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Replaces TCP connections that died while the machine was suspended.
 *
 * <p>After a long suspend the remote end is gone, but the local socket still looks connected and
 * keeps accepting data until the kernel gives up retransmitting, about 15 minutes later. Observed
 * on a laptop running Qortal: no mesh link for 16 minutes after every wake-up.
 *
 * <p>A suspend shows as a wall clock gap between two ticks. This is not measured against
 * {@code System.nanoTime()}, which keeps counting during a suspend on Windows. A clock correction
 * or a long stall of the process looks the same, and the connections may then be fine. So a
 * connection is only closed when it delivers nothing during {@link #GRACE_TICKS}; closing an
 * initiator's channel starts its normal reconnect cycle.
 */
@Slf4j
public class ResumeWatch {

    static final long TICK_MS = 2_000;
    /** Longer than the reference's 24 s TCP_USER_TIMEOUT: a shorter pause leaves connections intact. */
    static final long SUSPEND_GAP_MS = 30_000;
    /** Lets data that was already in the socket buffer be read before the count starts. */
    static final int SETTLE_TICKS = 1;
    /** 10 seconds. */
    static final int GRACE_TICKS = 5;

    private final Supplier<? extends Collection<?>> interfaces;
    private final LongSupplier wallClock;

    private long lastTick;
    /** Ticks since the last gap, or -1 when there is nothing to check. */
    private int ticksSinceGap = -1;
    private List<Suspect> suspects = List.of();

    private Thread thread;

    public ResumeWatch(Supplier<? extends Collection<?>> interfaces) {
        this(interfaces, System::currentTimeMillis);
    }

    ResumeWatch(Supplier<? extends Collection<?>> interfaces, LongSupplier wallClock) {
        this.interfaces = interfaces;
        this.wallClock = wallClock;
        this.lastTick = wallClock.getAsLong();
    }

    /**
     * Uses a thread of its own: a busy shared scheduler would delay the ticks, which would look
     * like a suspend.
     */
    public synchronized void start() {
        if (thread != null) {
            return;
        }
        lastTick = wallClock.getAsLong();
        thread = new Thread(this::run, "rns-resume-watch");
        thread.setDaemon(true);
        thread.start();
    }

    public synchronized void stop() {
        if (thread != null) {
            thread.interrupt();
            thread = null;
        }
    }

    private void run() {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                Thread.sleep(TICK_MS);
                tick();
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                log.error("Error while checking connections after a suspend", e);
            }
        }
    }

    void tick() {
        long now = wallClock.getAsLong();
        long gap = now - lastTick - TICK_MS;
        lastTick = now;

        if (gap >= SUSPEND_GAP_MS) {
            log.info("System was suspended or its clock jumped by {} s, checking TCP connections", gap / 1_000);
            suspects = List.of();
            ticksSinceGap = 0;
            return;
        }
        if (ticksSinceGap < 0) {
            return;
        }

        ticksSinceGap++;
        if (ticksSinceGap == SETTLE_TICKS) {
            suspects = openConnections();
        } else if (ticksSinceGap >= SETTLE_TICKS + GRACE_TICKS) {
            var silent = suspects;
            suspects = List.of();
            ticksSinceGap = -1;
            silent.forEach(Suspect::closeIfSilent);
        }
    }

    private List<Suspect> openConnections() {
        var open = new ArrayList<Suspect>();
        for (Object candidate : interfaces.get()) {
            if (candidate instanceof StreamConnection) {
                var connection = (StreamConnection) candidate;
                var channel = connection.currentChannel();
                if (channel != null) {
                    open.add(new Suspect(connection, channel, connection.getRxb().get()));
                }
            }
        }
        return open;
    }

    private static final class Suspect {
        private final StreamConnection connection;
        private final Channel channel;
        private final BigInteger received;

        private Suspect(StreamConnection connection, Channel channel, BigInteger received) {
            this.connection = connection;
            this.channel = channel;
            this.received = received;
        }

        private void closeIfSilent() {
            // Only the channel that was open at the start: a newer one is a fresh connection.
            if (channel.isActive() && received.equals(connection.getRxb().get())) {
                log.info("Nothing received on {} since the system resumed, closing its connection", connection);
                channel.close();
            }
        }
    }
}
