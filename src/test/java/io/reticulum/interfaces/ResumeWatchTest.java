package io.reticulum.interfaces;

import io.netty.channel.Channel;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static io.reticulum.interfaces.ResumeWatch.GRACE_TICKS;
import static io.reticulum.interfaces.ResumeWatch.SETTLE_TICKS;
import static io.reticulum.interfaces.ResumeWatch.SUSPEND_GAP_MS;
import static io.reticulum.interfaces.ResumeWatch.TICK_MS;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResumeWatchTest {

    private static final int FULL_CHECK = SETTLE_TICKS + GRACE_TICKS;

    private long now = 1_000_000;
    private final List<Object> interfaces = new ArrayList<>();
    private final ResumeWatch watch = new ResumeWatch(() -> interfaces, () -> now);

    private static class FakeConnection implements StreamConnection {
        Channel channel = new EmbeddedChannel();
        final AtomicReference<BigInteger> rxb = new AtomicReference<>(BigInteger.TEN);

        @Override
        public Channel currentChannel() {
            return channel;
        }

        @Override
        public AtomicReference<BigInteger> getRxb() {
            return rxb;
        }

        void receive() {
            rxb.accumulateAndGet(BigInteger.ONE, BigInteger::add);
        }
    }

    private FakeConnection connection() {
        var connection = new FakeConnection();
        interfaces.add(connection);
        return connection;
    }

    private void tick(int count) {
        for (int i = 0; i < count; i++) {
            now += TICK_MS;
            watch.tick();
        }
    }

    private void suspend(long ms) {
        now += ms;
        tick(1);
    }

    @Test
    void silentConnectionIsClosedAfterSuspendButNotBeforeTheGracePeriodEnds() {
        var dead = connection();
        suspend(SUSPEND_GAP_MS);
        tick(FULL_CHECK - 1);
        assertTrue(dead.channel.isActive());
        tick(1);
        assertFalse(dead.channel.isActive());
    }

    @Test
    void connectionThatStillDeliversIsKept() {
        var alive = connection();
        var dead = connection();
        suspend(3_600_000);
        tick(SETTLE_TICKS + 1);
        alive.receive();
        tick(FULL_CHECK);
        assertTrue(alive.channel.isActive());
        assertFalse(dead.channel.isActive());
    }

    @Test
    void dataLeftInTheSocketBufferDoesNotCountAsAlive() {
        var dead = connection();
        suspend(3_600_000);
        dead.receive();
        tick(FULL_CHECK);
        assertFalse(dead.channel.isActive());
    }

    @Test
    void quietConnectionIsKeptWithoutSuspend() {
        var quiet = connection();
        tick(1_000);
        suspend(SUSPEND_GAP_MS - 1);
        tick(FULL_CHECK * 2);
        now -= 3_600_000; // clock set back
        tick(FULL_CHECK * 2);
        assertTrue(quiet.channel.isActive());
    }

    @Test
    void connectionReplacedDuringTheCheckIsKept() {
        var connection = connection();
        var old = connection.channel;
        suspend(3_600_000);
        tick(SETTLE_TICKS);
        old.close();
        connection.channel = new EmbeddedChannel();
        tick(FULL_CHECK);
        assertTrue(connection.channel.isActive());
    }

    @Test
    void secondSuspendRestartsTheCheck() {
        var connection = connection();
        suspend(3_600_000);
        tick(SETTLE_TICKS);
        connection.receive();
        suspend(3_600_000);
        tick(FULL_CHECK - 1);
        assertTrue(connection.channel.isActive());
        tick(1);
        assertFalse(connection.channel.isActive());
    }

    @Test
    void checkRunsOncePerSuspendAndIgnoresInterfacesWithoutChannel() {
        connection().channel = null;
        interfaces.add(new Object());
        suspend(3_600_000);
        tick(FULL_CHECK);
        var later = connection();
        tick(FULL_CHECK * 2);
        assertTrue(later.channel.isActive());
    }
}
