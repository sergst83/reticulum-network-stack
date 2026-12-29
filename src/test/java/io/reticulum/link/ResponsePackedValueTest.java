package io.reticulum.link;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.msgpack.value.ImmutableArrayValue;
import org.msgpack.value.ValueFactory;

import io.reticulum.destination.Response;

class ResponsePackedValueTest {

    @Test
    void booleanValueIsPackedUnwrapped() {
        final Response response = Response.ofValue(true);
        final PackedResponse packed = new PackedResponse(new byte[]{1}, response.getData());
        final ImmutableArrayValue array = packed.toValue();

        assertEquals(2, array.size());
        assertEquals(ValueFactory.newBoolean(true), array.get(1));
        assertFalse(array.get(1).isBinaryValue());
    }

    @Test
    void byteArrayStillPacksAsBinary() {
        final Response response = Response.of(new byte[]{(byte) 0xc3});
        final PackedResponse packed = new PackedResponse(new byte[]{1}, response.getData());
        final ImmutableArrayValue array = packed.toValue();

        assertEquals(2, array.size());
        assertTrue(array.get(1).isBinaryValue());
    }

    @Test
    void integerValueIsPackedUnwrapped() {
        final Response response = Response.ofValue(42);
        final PackedResponse packed = new PackedResponse(new byte[]{1}, response.getData());
        final ImmutableArrayValue array = packed.toValue();

        assertEquals(2, array.size());
        assertEquals(ValueFactory.newInteger(42), array.get(1));
    }

    @Test
    void stringValueIsPackedUnwrapped() {
        final Response response = Response.ofValue("hi");
        final PackedResponse packed = new PackedResponse(new byte[]{1}, response.getData());
        final ImmutableArrayValue array = packed.toValue();

        assertEquals(2, array.size());
        assertEquals(ValueFactory.newString("hi"), array.get(1));
    }

    @Test
    void ofValueNullThrows() {
        assertThrows(NullPointerException.class, () -> Response.ofValue(null));
    }
}