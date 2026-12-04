package io.reticulum.buffer;

import io.reticulum.channel.Channel;
import io.reticulum.message.StreamDataMessage;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.util.Arrays;

@Slf4j
public class RawChannelWriter extends OutputStream {
    private static final int MAX_CHUNK_LEN = 1024 * 16;
    private static final int COMPRESSION_TRIES = 4;

    /**
     * Block size passed to {@link BZip2CompressorOutputStream}. The value is
     * multiplied by 100 KB internally, so block size 1 = 100 KB block and about
     * 600 KB of transient allocation per compressor instance; block size 9
     * (Apache Commons Compress default) = 900 KB block and about 5–6 MB per
     * instance. Since MAX_CHUNK_LEN is only 16 KB, block size 1 gives us
     * plenty of compression room while cutting the per-write transient heap
     * cost by ~9×. Block size is stored in the bzip2 header, so decompressors
     * auto-adapt — this does not affect wire compatibility.
     */
    private static final int BZIP2_BLOCK_SIZE = 1;

    /**
     * How long one segment may wait for window space before the write fails. Override via
     * {@code -Dio.reticulum.buffer.writeStallTimeoutMs=<ms>}.
     */
    static final long WRITE_STALL_TIMEOUT_MS =
            Long.getLong("io.reticulum.buffer.writeStallTimeoutMs", 15_000L);
    private static final long WRITE_POLL_INTERVAL_MS = 5L;

    private final int streamId;
    private final Channel channel;
    private boolean eof = false;

    public RawChannelWriter(int streamId, Channel channel) {
        this.streamId = streamId;
        this.channel = channel;
    }

    // TODO: how to satisfy implement this in a meaningful way
    @Override
    public void write(int b) {
    //    byte[] bytes = {b};
    //    write(bytes, 0, bytes.length);
    }

    public void write(byte[] b) throws IOException {
        //log.info("TRACE-1 - writing buffer: {}", b);
        write(b, 0, b.length);
        //try {
        //    write(b, 0, b.length);
        //} catch (IOException e) {
        //    log.error("Channel: Error writing buffer.", e);
        //}
    }

    /**
     * Writes all {@code len} bytes, split into as many {@link StreamDataMessage}s as needed.
     * <p>
     * The previous version sent exactly one message per call and dropped everything that did
     * not fit in it (the first {@code MAX_DATA_LEN} bytes of incompressible data, or the first
     * {@code len/compTry} bytes when compression only succeeded on a later try). The reference
     * {@code write()} returns the number of bytes it consumed and its caller loops; this port had
     * no such loop, so every message larger than one link packet arrived truncated.
     * <p>
     * Between segments this waits for {@link Channel#isReadyToSend()} (window space), and fails
     * with an {@link IOException} if the link closes or no segment could be sent for
     * {@link #WRITE_STALL_TIMEOUT_MS}. Synchronized so concurrent writers on one stream cannot
     * interleave their segments.
     */
    @Override
    public synchronized void write(byte[] b, int off, int len) throws IOException {
        if (len == 0) {
            // Still send one (empty) segment: close() relies on this to deliver the EOF flag.
            sendSegment(new byte[0], false);
            return;
        }

        int pos = off;
        final int end = off + len;
        // Once compression has failed for a full segment of this write, the payload is most
        // likely incompressible (encrypted QDN chunks, signatures): stop paying bzip2 for it.
        boolean tryCompression = true;
        while (pos < end) {
            int remaining = end - pos;
            int chunkLen = Math.min(remaining, MAX_CHUNK_LEN);

            byte[] payload = null;
            int consumed = 0;
            boolean compressed = false;
            if (tryCompression && chunkLen > 32) {
                for (int compTry = 1; compTry < COMPRESSION_TRIES; compTry++) {
                    int segmentLen = chunkLen / compTry;
                    byte[] candidate = bzip2(b, pos, segmentLen);
                    if (candidate.length < StreamDataMessage.MAX_DATA_LEN && candidate.length < segmentLen) {
                        payload = candidate;
                        consumed = segmentLen;
                        compressed = true;
                        break;
                    }
                }
                if (!compressed && chunkLen >= StreamDataMessage.MAX_DATA_LEN) {
                    tryCompression = false;
                }
            }
            if (!compressed) {
                consumed = Math.min(remaining, StreamDataMessage.MAX_DATA_LEN);
                payload = Arrays.copyOfRange(b, pos, pos + consumed);
            }

            sendSegment(payload, compressed);
            pos += consumed;
        }
    }

    private static byte[] bzip2(byte[] b, int off, int len) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (BZip2CompressorOutputStream bzip2 = new BZip2CompressorOutputStream(out, BZIP2_BLOCK_SIZE)) {
            bzip2.write(b, off, len);
        }
        return out.toByteArray();
    }

    private void sendSegment(byte[] payload, boolean compressed) throws IOException {
        StreamDataMessage message = new StreamDataMessage(streamId, payload, eof, compressed);
        long deadline = System.currentTimeMillis() + WRITE_STALL_TIMEOUT_MS;
        while (true) {
            if (channel.isClosed()) {
                throw new IOException("Channel: link closed while writing");
            }
            if (channel.isReadyToSend()) {
                try {
                    channel.send(message);
                    return;
                } catch (IllegalStateException e) {
                    String reason = String.valueOf(e.getMessage());
                    if (!reason.contains("not ready")) {
                        // e.g. "Packed message too big": retrying cannot help
                        throw new IOException("Channel: send failed: " + reason, e);
                    }
                    // Lost the race for the last window slot to another sender on this
                    // channel: re-check and retry until the deadline.
                    log.trace("Channel: send not accepted ({}), retrying", reason);
                }
            }
            if (System.currentTimeMillis() >= deadline) {
                throw new IOException("Channel: no window space for " + WRITE_STALL_TIMEOUT_MS + " ms, giving up write");
            }
            try {
                Thread.sleep(WRITE_POLL_INTERVAL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("Channel: interrupted while waiting to write");
            }
        }
    }

    public void flush() throws IOException {
        log.debug("writer - flushing buffer (currenty doesn't do anything)");
        //write(new byte[0], 0, 0);
    }

    public Boolean seekable() {
        return false;
    }

    public Boolean readable() { 
        return false;
    }

    public Boolean writable() {
        return true;
    }

    public void close() throws IOException {
        eof = true;
        write(new byte[0], 0, 0);
    }
}
