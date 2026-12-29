package io.reticulum.link;

import io.reticulum.utils.MsgPackUtils;
import lombok.Value;
import org.msgpack.value.ImmutableArrayValue;
import org.msgpack.value.ValueFactory;

@Value
public class PackedResponse {
    byte[] requestId;
    Object response;

    public ImmutableArrayValue toValue() {
        return ValueFactory.newArray(
                ValueFactory.newBinary(requestId),
                MsgPackUtils.toValue(response)
        );
    }
}
