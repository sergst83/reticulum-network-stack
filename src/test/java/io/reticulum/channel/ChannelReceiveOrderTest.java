package io.reticulum.channel;

import io.reticulum.message.StreamDataMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import static io.reticulum.constant.ChannelConstant.SEQ_MODULUS;
import static io.reticulum.constant.ChannelConstant.WINDOW_MAX;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

/**
 * {@link Channel#receive(byte[])} must hand messages to its handlers exactly once and in
 * sequence order, as {@code RNS/Channel.py} does. The port differed in ways that lost or
 * misordered segments of a stream (seen as "Message checksum incorrect" on Qortal BLOCK
 * replies): out-of-order arrivals overwrote an envelope already waiting, and late resends of
 * delivered envelopes were queued instead of dropped, so after the sequence wrapped (every
 * {@code SEQ_MODULUS} envelopes) the stale copy was delivered in place of the new data.
 */
class ChannelReceiveOrderTest {

    private LinkChannelOutlet outlet;
    private Channel channel;
    /** Payload of each delivered message, i.e. the "message number" the test encoded. */
    private List<Integer> delivered;

    @BeforeEach
    void setUp() throws Exception {
        outlet = mock(LinkChannelOutlet.class);
        channel = new Channel(outlet);
        channel.registerMessageType(new StreamDataMessage(), true);
        delivered = new ArrayList<>();
        channel.addMessageHandler(message -> {
            delivered.add(ByteBuffer.wrap(((StreamDataMessage) message).getData()).getInt());
            return true;
        });
    }

    /** Raw envelope with sequence {@code seq} carrying {@code payload} as its data. */
    private byte[] envelope(int seq, int payload) throws Exception {
        byte[] data = ByteBuffer.allocate(4).putInt(payload).array();
        return new Envelope(outlet, new StreamDataMessage(0, data, false, false), seq % SEQ_MODULUS).pack();
    }

    /** Receives messages {@code from..to-1} in order, message n using sequence n. */
    private void receiveInOrder(int from, int to) throws Exception {
        for (int n = from; n < to; n++) {
            channel.receive(envelope(n, n));
        }
    }

    @Test
    @DisplayName("in-order stream keeps flowing across the sequence wrap")
    void inOrderAcrossWrap() throws Exception {
        int total = SEQ_MODULUS + 10;
        receiveInOrder(0, total);

        assertEquals(total, delivered.size());
        for (int n = 0; n < total; n++) {
            assertEquals(n, delivered.get(n));
        }
    }

    @Test
    @DisplayName("out-of-order arrivals are all delivered, in sequence order")
    void outOfOrderDeliversAll() throws Exception {
        channel.receive(envelope(0, 0));
        channel.receive(envelope(3, 3));
        channel.receive(envelope(2, 2));
        channel.receive(envelope(1, 1));
        channel.receive(envelope(4, 4));

        assertEquals(List.of(0, 1, 2, 3, 4), delivered);
    }

    @Test
    @DisplayName("a late resend of an already delivered envelope is dropped")
    void lateResendDropped() throws Exception {
        receiveInOrder(0, 3);
        channel.receive(envelope(1, 1)); // proof was slow, sender retried
        channel.receive(envelope(3, 3));

        assertEquals(List.of(0, 1, 2, 3), delivered);
    }

    @Test
    @DisplayName("a duplicate of an envelope still waiting is delivered once")
    void duplicateWhileWaiting() throws Exception {
        channel.receive(envelope(1, 1));
        channel.receive(envelope(1, 1));
        channel.receive(envelope(0, 0));

        assertEquals(List.of(0, 1), delivered);
    }

    @Test
    @DisplayName("out-of-order arrivals across the wrap are delivered in sequence order")
    void outOfOrderAcrossWrap() throws Exception {
        int start = SEQ_MODULUS - 2; // next expected: SEQ_MAX - 1
        receiveInOrder(0, start);
        delivered.clear();

        channel.receive(envelope(start + 2, start + 2)); // wraps to 0
        channel.receive(envelope(start + 1, start + 1)); // SEQ_MAX
        channel.receive(envelope(start + 3, start + 3)); // 1
        channel.receive(envelope(start, start));         // SEQ_MAX - 1

        assertEquals(List.of(start, start + 1, start + 2, start + 3), delivered);
    }

    @Test
    @DisplayName("late resends from before the wrap do not replace new data after it")
    void staleResendAcrossWrap() throws Exception {
        receiveInOrder(0, 5);
        channel.receive(envelope(2, 2)); // late resend, must not be kept
        receiveInOrder(5, SEQ_MODULUS + 5);

        assertEquals(SEQ_MODULUS + 5, delivered.size());
        assertEquals(SEQ_MODULUS + 2, delivered.get(SEQ_MODULUS + 2));
    }

    @Test
    @DisplayName("a sequence more than WINDOW_MAX ahead is dropped")
    void beyondWindowDropped() throws Exception {
        channel.receive(envelope(WINDOW_MAX + 1, 99));
        channel.receive(envelope(0, 0));

        assertEquals(List.of(0), delivered);
    }

    @Test
    @DisplayName("sequence numbers use the reference's full 16-bit range")
    void fullSixteenBitSequence() throws Exception {
        assertEquals(0x10000, SEQ_MODULUS, "must match RNS/Channel.py SEQ_MODULUS");

        // A sequence above 32767 must survive pack/unpack as the same (unsigned) value.
        byte[] raw = new Envelope(outlet, new StreamDataMessage(0, new byte[]{1}, false, false), 0xFFFE).pack();
        Envelope received = new Envelope(outlet, raw);
        received.unpack(java.util.Map.of(new StreamDataMessage().msgType(), new StreamDataMessage()));
        assertEquals(0xFFFE, received.getSequence());
    }
}
