package io.reticulum.interfaces;

import io.netty.channel.Channel;

import java.math.BigInteger;
import java.util.concurrent.atomic.AtomicReference;

/** An interface that runs over one TCP connection, which {@link ResumeWatch} may have to replace. */
public interface StreamConnection {

    /** The open channel, or {@code null} when there is none. Must not block. */
    Channel currentChannel();

    /** Bytes received so far. */
    AtomicReference<BigInteger> getRxb();
}
