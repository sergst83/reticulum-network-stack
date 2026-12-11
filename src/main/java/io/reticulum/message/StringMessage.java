package io.reticulum.message;

import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import org.msgpack.core.MessagePack;
import org.msgpack.value.Value;
import org.msgpack.value.ValueFactory;

import java.io.IOException;
import java.time.Instant;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Objects.isNull;

/**
 *      The MSGTYPE class variable needs to be assigned a
 *      2 byte integer value. This identifier allows the
 *      channel to look up your message's constructor when a
 *      message arrives over the channel.<br>
 *      MSGTYPE must be unique across all message types we
 *      register with the channel. MSGTYPEs ;gt= 0xf000 are
 *      reserved for the system.
 * <p>
 * Wire format is a two-element array of the string payload and a msgpack
 * timestamp, matching {@code Examples/Channel.py}'s {@code StringMessage}, which
 * packs {@code (self.data, self.timestamp)} where {@code data} is a Python
 * {@code str}.
 */
@Data
@EqualsAndHashCode(callSuper = false)
@NoArgsConstructor
public class StringMessage extends MessageBase {

    private byte[] data;
    private Instant timestamp;

    public StringMessage(byte[] data) {
        this.data = data;
        this.timestamp = Instant.now();
    }

    @Override
    public Integer msgType() {
        return 0x0101;
        //MessageType stringType = MessageType.STRING;
        //return stringType.getMsgType();
    }

    /**
     * {@inheritDoc}
     * <p>
     * The payload goes on the wire as a msgpack <em>str</em>, not <em>bin</em>.
     * The reference packs a Python {@code str}, so emitting bin gave a Python
     * peer {@code bytes} where it expected a string. Nil is used for an absent
     * payload or timestamp: {@code newBinary(null)} throws, and the no-argument
     * constructor exists precisely so the channel can build an empty instance.
     */
    @Override
    public byte[] pack() {
        try (var packer = MessagePack.newDefaultBufferPacker()) {
            packer.packValue(
                    ValueFactory.newArray(
                            isNull(data) ? ValueFactory.newNil() : ValueFactory.newString(new String(data, UTF_8)),
                            isNull(timestamp) ? ValueFactory.newNil() : ValueFactory.newTimestamp(timestamp)
                    )
            );

            return packer.toByteArray();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * {@inheritDoc}
     * <p>
     * Accepts the payload as either msgpack str or bin. {@code asBinaryValue()}
     * throws on a str, so every message from a reference peer failed here.
     */
    @Override
    public void unpack(byte[] raw) {
        try (var unpacker = MessagePack.newDefaultUnpacker(raw)) {
            var arr = unpacker.unpackValue().asArrayValue();
            this.data = payloadBytes(arr.get(0));
            var tsVal = arr.get(1);
            if (tsVal.isNilValue()) {
                this.timestamp = null;
            } else if (tsVal.isTimestampValue()) {
                this.timestamp = tsVal.asTimestampValue().toInstant();
            } else if (tsVal.isIntegerValue()) {
                // Python msgpack may encode timestamps as int (epoch seconds)
                this.timestamp = Instant.ofEpochSecond(tsVal.asIntegerValue().asLong());
            } else if (tsVal.isFloatValue()) {
                // Python time.time() encodes as float (epoch seconds with ms)
                double secs = tsVal.asFloatValue().toDouble();
                this.timestamp = Instant.ofEpochSecond((long) secs, (long) ((secs - (long) secs) * 1_000_000_000));
            } else {
                // Fallback: try to parse as string
                this.timestamp = null;
            }
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static byte[] payloadBytes(Value value) {
        if (isNull(value) || value.isNilValue()) {
            return null;
        }

        // Python msgpack encodes strings as str type; older Java peers may
        // send bin type. Accept both.
        if (value.isStringValue()) {
            return value.asStringValue().asString().getBytes(UTF_8);
        }
        return value.asBinaryValue().asByteArray();
    }
}
