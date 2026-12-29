package io.reticulum.destination;

import lombok.Getter;

import java.io.File;

import static java.util.Objects.isNull;
import static java.util.Objects.requireNonNull;

/**
 * The value a request handler returns.
 * <p>
 * Mirrors the two shapes the reference implementation accepts from a response
 * generator ({@code RNS/Link.py:836-851}):
 * <ul>
 *   <li>a plain value, packed together with the request ID and sent as a packet
 *       or, if oversized, as a resource; or</li>
 *   <li>a file plus optional metadata, sent as a resource whose metadata
 *       describes the file.</li>
 * </ul>
 * Metadata is only meaningful on a file response — that is the only case in
 * which the reference transmits it.
 */
@Getter
public final class Response {

    private final Object data;
    private final File file;
    private final Object metadata;

    private Response(final Object data, final File file, final Object metadata) {
        this.data = data;
        this.file = file;
        this.metadata = metadata;
    }

    /**
     * A response carrying a byte payload.
     *
     * @param data the payload bytes
     * @return a response wrapping {@code data}
     */
    public static Response of(final byte[] data) {
        return new Response(requireNonNull(data, "Response data cannot be null"), null, null);
    }

    /**
     * A response of any msgpack-serialisable value, packed unwrapped together with the
     * request id, exactly like the Python reference packs the handler's return value
     * (RNS/Link.py:961) — a list, boolean or integer, not a byte string.
     *
     * @param value the value to return
     * @return a response wrapping {@code value}
     */
    public static Response ofValue(final Object value) {
        return new Response(requireNonNull(value, "Response value cannot be null"), null, null);
    }

    /**
     * A file response with no metadata.
     *
     * @param file the file to stream to the requester
     * @return a file response for {@code file}, with null metadata
     */
    public static Response ofFile(final File file) {
        return ofFile(file, null);
    }

    /**
     * A file response carrying metadata describing it. The metadata is
     * msgpack-encoded and delivered to the requester via
     * {@code RequestReceipt.getMetadata()}.
     *
     * @param file     the file to stream to the requester
     * @param metadata an optional object describing the file, or null
     * @return a file response for {@code file}, carrying {@code metadata}
     */
    public static Response ofFile(final File file, final Object metadata) {
        return new Response(null, requireNonNull(file, "Response file cannot be null"), metadata);
    }

    /**
     * @return true if this response streams a file rather than a byte payload
     */
    public boolean isFileResponse() {
        return !isNull(file);
    }
}
