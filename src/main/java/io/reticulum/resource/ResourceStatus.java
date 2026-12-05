package io.reticulum.resource;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
@Getter
public enum ResourceStatus {
    NONE((byte) 0x00),
    QUEUED((byte) 0x01),
    ADVERTISED((byte) 0x02),
    TRANSFERRING((byte) 0x03),
    AWAITING_PROOF((byte) 0x04),
    ASSEMBLING((byte) 0x05),
    COMPLETE((byte) 0x06),
    FAILED((byte) 0x07),
    CORRUPT((byte) 0x08),
    REJECTED((byte) 0x09),
    ;

    private final byte value;
}
