package io.reticulum.buffer;

import java.io.IOException;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class BufferedRWPair {

    private RawChannelReader reader;
    private RawChannelWriter writer;

    public BufferedRWPair(RawChannelReader reader, RawChannelWriter writer) {
        this.reader = reader;
        this.writer = writer;
    }

    public Integer read() {
        Integer result = -1;

        try {
            result = reader.read();
        } catch (IOException e) {
            log.error("Failed to read from channel {}", e);
        }
        return result;
    }

    public byte[] read(Integer readyBytes) {
        byte[] result = "".getBytes();

        try {
            result = reader.read(readyBytes);
            return result;
        } catch (IOException e) {
            log.error("Failed to read from channel, {}", e);
        }
        return result;
    }

    /**
     * Writes all bytes (split over as many channel messages as needed).
     *
     * @param b   the byte array to write
     * @param off the offset in the array
     * @param len the number of bytes to write
     * @return true if every byte was handed to the channel; false if the link closed or no
     *         window space became available in time (the stream is then incomplete)
     */
    public boolean write(byte[] b, int off, int len) {
        try {
            writer.write(b, off, len);
            return true;
        } catch (IOException e) {
            log.warn("Failed to write to channel: {}", e.getMessage());
            return false;
        }
    }

    /**
     * Writes all bytes (split over as many channel messages as needed).
     *
     * @param b the byte array to write
     * @return true if every byte was handed to the channel; false if the link closed or no
     *         window space became available in time (the stream is then incomplete)
     * @see #write(byte[], int, int)
     */
    public boolean write(byte[] b) {
        return write(b, 0, b.length);
    }

    /**
     * Flushes the writer. This used to call {@code reader.flush()} too, which discards every
     * received byte not yet read: a send could then cut an inbound message in half. The
     * reference BufferedRWPair.flush() only flushes the writer.
     */
    public void flush() {
        try {
            writer.flush();
        } catch (IOException e) {
            log.error("Failed to flush and writer ", e);
        }
    }

    public void close() {
        reader.close();
        try {
            writer.close();
        } catch (IOException e) {
            log.error("Failed to close writer ", e);
        }
    }

}
