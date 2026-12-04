package io.reticulum.buffer;

import io.reticulum.channel.Channel;
import io.reticulum.message.MessageBase;
import io.reticulum.message.StreamDataMessage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link RawChannelWriter#write(byte[], int, int)} must deliver every byte. It used to send a
 * single {@link StreamDataMessage} per call and drop the rest, so any Qortal message larger
 * than one link packet (e.g. the chain-tip BLOCK_SUMMARIES_V2 broadcast) arrived truncated and
 * Reticulum peers could never be used for chain sync.
 */
class RawChannelWriterTest {

    private static final int STREAM_ID = 0;

    /** Channel mock that records sent messages; ready unless {@code notReadyFor} says otherwise. */
    private static Channel recordingChannel(List<StreamDataMessage> sent, AtomicInteger notReadyFor) {
        Channel channel = mock(Channel.class);
        when(channel.isClosed()).thenReturn(false);
        when(channel.isReadyToSend()).thenAnswer(inv -> notReadyFor.getAndUpdate(n -> Math.max(0, n - 1)) == 0);
        when(channel.send(any(MessageBase.class))).thenAnswer(inv -> {
            sent.add(inv.getArgument(0));
            return null;
        });
        return channel;
    }

    /** What the receiving side sees: each message packed, unpacked (decompressing) and concatenated. */
    private static byte[] received(List<StreamDataMessage> sent) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (StreamDataMessage m : sent) {
            StreamDataMessage copy = new StreamDataMessage();
            copy.unpack(m.pack());
            out.writeBytes(copy.getData());
        }
        return out.toByteArray();
    }

    @Test
    @DisplayName("incompressible data larger than one packet is sent in full, over several segments")
    void incompressibleMultiSegment() throws IOException {
        byte[] data = new byte[1_500];
        new Random(42).nextBytes(data);
        List<StreamDataMessage> sent = new ArrayList<>();

        new RawChannelWriter(STREAM_ID, recordingChannel(sent, new AtomicInteger())).write(data, 0, data.length);

        assertTrue(sent.size() > 1, "expected several segments, got " + sent.size());
        assertArrayEquals(data, received(sent));
        for (StreamDataMessage m : sent) {
            assertTrue(m.pack().length - 2 <= StreamDataMessage.MAX_DATA_LEN, "segment exceeds MAX_DATA_LEN");
        }
    }

    @Test
    @DisplayName("compressible data larger than MAX_CHUNK_LEN round-trips exactly")
    void compressibleLarge() throws IOException {
        StringBuilder sb = new StringBuilder();
        while (sb.length() < 40_000) {
            sb.append("qortal block summary ").append(sb.length() % 97).append(' ');
        }
        byte[] data = sb.toString().getBytes(StandardCharsets.UTF_8);
        List<StreamDataMessage> sent = new ArrayList<>();

        new RawChannelWriter(STREAM_ID, recordingChannel(sent, new AtomicInteger())).write(data, 0, data.length);

        assertArrayEquals(data, received(sent));
    }

    @Test
    @DisplayName("a short incompressible write is not padded to MAX_DATA_LEN")
    void shortWriteNotPadded() throws IOException {
        byte[] data = new byte[50];
        new Random(7).nextBytes(data);
        byte[] backing = new byte[1_000];
        new Random(8).nextBytes(backing);
        System.arraycopy(data, 0, backing, 100, data.length);
        List<StreamDataMessage> sent = new ArrayList<>();

        new RawChannelWriter(STREAM_ID, recordingChannel(sent, new AtomicInteger())).write(backing, 100, data.length);

        assertEquals(1, sent.size());
        assertArrayEquals(data, received(sent));
    }

    @Test
    @DisplayName("waits for window space instead of failing")
    void waitsForWindow() throws IOException {
        byte[] data = new byte[1_000];
        new Random(1).nextBytes(data);
        List<StreamDataMessage> sent = new ArrayList<>();

        new RawChannelWriter(STREAM_ID, recordingChannel(sent, new AtomicInteger(5))).write(data, 0, data.length);

        assertArrayEquals(data, received(sent));
    }

    @Test
    @DisplayName("fails with IOException when the link is closed")
    void closedLinkFails() {
        Channel channel = mock(Channel.class);
        when(channel.isClosed()).thenReturn(true);

        RawChannelWriter writer = new RawChannelWriter(STREAM_ID, channel);
        assertThrows(IOException.class, () -> writer.write(new byte[10], 0, 10));
        assertFalse(new BufferedRWPair(null, writer).write(new byte[10]));
    }
}
