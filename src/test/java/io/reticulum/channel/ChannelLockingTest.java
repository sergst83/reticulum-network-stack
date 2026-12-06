package io.reticulum.channel;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Channel.lock is the Channel's only lock. receive() holds it while running the message
 * callbacks (under the Link monitor), so a second lock, the Channel's monitor, taken in the
 * other order by shutdown() deadlocked a Backbone event loop (musiqo, test-25b). The race is
 * too narrow to reproduce reliably in a test, so this checks the invariant directly.
 */
class ChannelLockingTest {

    @Test
    void noMethodSynchronizesOnTheChannel() {
        for (Method m : Channel.class.getDeclaredMethods()) {
            assertFalse(Modifier.isSynchronized(m.getModifiers()),
                    "Channel." + m.getName() + " is synchronized; use Channel.lock instead");
        }
    }
}
