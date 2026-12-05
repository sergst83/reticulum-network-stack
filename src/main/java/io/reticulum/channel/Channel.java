package io.reticulum.channel;

import io.reticulum.link.Link;
import io.reticulum.message.MessageBase;
import io.reticulum.packet.Packet;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

import static io.reticulum.channel.MessageState.MSGSTATE_DELIVERED;
import static io.reticulum.channel.MessageState.MSGSTATE_SENT;
import static io.reticulum.constant.ChannelConstant.*;
import static io.reticulum.constant.ResourceConstant.FAST_RATE_THRESHOLD;
import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;
import static org.apache.commons.lang3.ArrayUtils.getLength;
import static org.apache.commons.lang3.BooleanUtils.isFalse;

/**
 * Provides reliable delivery of messages over a link.
 * <br>
 * <br>
 * {@link Channel} differs from {@link io.reticulum.destination.Request} and {@link io.reticulum.resource.Resource}
 * in some important ways:
 * <br>
 * <strong>Continuous</strong>:
 * Messages can be sent or received as long as {@link io.reticulum.link.Link} is open.
 * <br>
 * <strong>Bi-directional</strong>:
 * Messages can be sent in either direction on {@link io.reticulum.link.Link} neither end is the client or server.
 * <br>
 * <strong>Size-constrained</strong>:
 * Messages must be encoded into a single packet.
 * <br>
 * <br>
 * {@link Channel} is similar to {@link Packet}, except that it
 * provides reliable delivery (automatic retries) as well
 * as a structure for exchanging several types of
 * messages over the {@link io.reticulum.link.Link}
 * <br>
 * {@link Channel} is not instantiated directly, but rather
 * obtained from a {@link io.reticulum.link.Link} with {@link Link#getChannel()}
 */
@Slf4j
public class Channel {
    private final ReentrantLock lock = new ReentrantLock();

    private final LinkChannelOutlet outlet;
    private final List<Envelope> txRing;
    private final List<Envelope> rxRing;
    private final List<MessageCallbackType> messageCallbacks;
    //public final HashMap<Integer,MessageBase> messageFactories;
    public final Map<Integer, MessageBase> messageFactories;
    private final int windowFlexibility;
    private final int maxTries;

    private final AtomicInteger nextSequence;
    private final AtomicInteger nextRxSequence;
    private final AtomicInteger fastRateRounds;
    private final AtomicInteger mediumRateRounds;
    private final AtomicInteger window;
    private final AtomicInteger windowMax;
    private final AtomicInteger windowMin;

    public Channel(final LinkChannelOutlet linkChannelOutlet) {
        this.outlet = linkChannelOutlet;
        this.txRing = new CopyOnWriteArrayList<>();
        this.rxRing = new CopyOnWriteArrayList<>();
        this.messageCallbacks = new CopyOnWriteArrayList<>();
        this.messageFactories = new ConcurrentHashMap<>();
        this.nextSequence = new AtomicInteger(0);
        this.nextRxSequence = new AtomicInteger(0);
        this.maxTries = 5;
        this.fastRateRounds = new AtomicInteger(0);
        this.mediumRateRounds = new AtomicInteger(0);

        if (linkChannelOutlet.rtt() > RTT_SLOW) {
            this.window = new AtomicInteger(1);
            this.windowMax = new AtomicInteger(1);
            this.windowMin = new AtomicInteger(1);
            this.windowFlexibility = 1;
        } else {
            this.window = new AtomicInteger(WINDOW);
            this.windowMax = new AtomicInteger(WINDOW_MAX_SLOW);
            this.windowMin = new AtomicInteger(WINDOW_MIN);
            this.windowFlexibility = WINDOW_FLEXIBILITY;
        }
    }

    /**
     * Register a message class for reception over a Channel.
     * Message classes must extend MessageBase.
     *
     * @param messageClass    Class extending {@link MessageBase}
     * @param isSystemType Whether its an internal use only
     * @throws RChannelException if registration fails due to bad parameters etc..
     */
    public void registerMessageType(MessageBase messageClass, Boolean isSystemType) throws RChannelException {
        lock.lock();
        try {
            if (isNull(messageClass.msgType())) {
                throw new RChannelException(RChannelExceptionType.ME_INVALID_MSG_TYPE, "{} has invalid msgType");
            }
            if ((messageClass.msgType() >= 0xf000) & isFalse(isSystemType)) {
                throw new RChannelException(RChannelExceptionType.ME_INVALID_MSG_TYPE, "{} has system reserved message type");
            }
            this.messageFactories.putIfAbsent(messageClass.msgType(), messageClass);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Add a handler for incoming messages. <br>
     * <p>
     * Handlers are processed in the order they are
     * added. If any handler returns True, processing
     * of the message stops; handlers after the
     * returning handler will not be called.
     *
     * @param callback Function to call
     */
    public void addMessageHandler(MessageCallbackType callback) {
        // messageCallbacks is CopyOnWriteArrayList — no lock needed for thread safety.
        // Do NOT add synchronized here, nor take Channel.lock: callbacks run under Channel.lock
        // (and the Link monitor), so any second lock taken here invites an ABBA deadlock.
        if (isFalse(messageCallbacks.contains(callback))) {
            messageCallbacks.add(callback);
        }
    }

    public void removeMessageHandler(MessageCallbackType callback) {
        // See addMessageHandler — same ABBA risk; CopyOnWriteArrayList handles thread safety.
        messageCallbacks.remove(callback);
    }

    public void shutdown() {
        // Not synchronized: Channel.lock alone guards the callbacks and rings. With the
        // monitor taken first, shutdown() (monitor -> lock) and receive() (lock -> monitor via
        // runCallbacks) deadlocked when packetTimeout() tore down a Channel that was still
        // receiving; the stuck thread was a Backbone event loop, whose unsent writes then
        // filled the heap (musiqo, test-25b).
        lock.lock();
        try {
            messageCallbacks.clear();
            clearRings();
        } finally {
            lock.unlock();
        }
    }

    private void clearRings() {
        lock.lock();
        try {
            for (Envelope envelope : txRing) {
                if (nonNull(envelope.getPacket())) {
                    outlet.setPacketTimeoutCallback(envelope.getPacket(), null, null);
                    outlet.setPacketDeliveredCallback(envelope.getPacket(), null);
                }
                txRing.clear();
                rxRing.clear();
            }
        } finally {
            lock.unlock();
        }
    }

    /** How far {@code sequence} is ahead of {@code base}, modulo {@code SEQ_MODULUS}. */
    static int sequenceDistance(int sequence, int base) {
        return Math.floorMod(sequence - base, SEQ_MODULUS);
    }

    /**
     * Inserts a received envelope into {@link #rxRing}, keeping the ring ordered by distance from
     * the next expected sequence (so the wrap from SEQ_MAX to 0 needs no special case).
     * <p>
     * The previous version replaced the envelope at the insertion point ({@code ring.set})
     * instead of inserting before it, so whenever envelopes arrived out of order one already
     * waiting in the ring was lost. Its proof had been sent on receipt, so the sender never
     * resent it and the stream lost (or, after a wrap, misordered) a segment.
     *
     * @return false if an envelope with the same sequence is already waiting
     */
    private boolean emplaceRxEnvelope(@NonNull final Envelope envelope) {
        lock.lock();
        try {
            int base = nextRxSequence.get();
            int distance = sequenceDistance(envelope.getSequence(), base);
            var i = 0;
            for (Envelope existing : rxRing) {
                if (Objects.equals(existing.getSequence(), envelope.getSequence())) {
                    log.trace("Envelope: Emplacement of duplicate envelope sequence");
                    return false;
                }
                if (sequenceDistance(existing.getSequence(), base) > distance) {
                    break;
                }
                i++;
            }
            envelope.setTracked(true);
            rxRing.add(i, envelope);

            return true;
        } finally {
            lock.unlock();
        }
    }

    // Not synchronized: only called from receive(), which already holds Channel.lock.
    // See shutdown() for the deadlock the monitor caused.
    private void runCallbacks(MessageBase message) {
        for (MessageCallbackType messageCallback : messageCallbacks) {
            try {
                if (messageCallback.apply(message)) {
                    return;
                }
            } catch (Exception e) {
                log.error("Channel: Error running message callback.", e);
            }
        }
    }

    public void receive(byte[] raw) {
        lock.lock();
        try {
            var envelope = new Envelope(outlet, raw);
            var message = envelope.unpack(this.messageFactories);

            // Accept only sequences from the next expected one up to WINDOW_MAX ahead, as the
            // reference does. Anything else is a late resend of an envelope we already delivered
            // (its proof was slow, so the sender retried) or garbage. The previous version had
            // no else branch here and queued those resends; after the sequence wrapped they
            // could be delivered in place of new data.
            if (sequenceDistance(envelope.getSequence(), nextRxSequence.get()) > WINDOW_MAX) {
                log.debug("Channel: Invalid packet sequence ({}) received, expecting {}",
                        envelope.getSequence(), nextRxSequence.get());
                return;
            }

            var isNew = emplaceRxEnvelope(envelope);
            if (isFalse(isNew)) {
                log.debug("Channel: Duplicate message received");
                return;
            } else {
                // rxRing is ordered by distance from nextRxSequence: deliver from its head
                // while it holds the next expected sequence.
                var contiguous = new ArrayList<Envelope>();
                while (isFalse(rxRing.isEmpty()) && rxRing.get(0).getSequence() == nextRxSequence.get()) {
                    contiguous.add(rxRing.remove(0));
                    nextRxSequence.set((nextRxSequence.get() + 1) % SEQ_MODULUS);
                }
                MessageBase m;
                for (Envelope e : contiguous) {
                    if (isFalse(e.isUnpacked())) {
                        m = e.unpack(this.messageFactories);
                    } else {
                        m = e.getMessage();
                    }
                    this.runCallbacks(m);
                }
            }
            log.debug("Message received: {}", message);
            //defaultThreadFactory().newThread(() -> runCallbacks(message)).start();
        } catch (Exception e) {
            log.error("Channel: Error receiving data.", e);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Check if {@link Channel} is ready to send.
     * <p>
     * Like the reference implementation, this counts the envelopes still outstanding (not yet
     * delivered) and compares them against the current window. The previous port only looked
     * for envelopes in a state other than SENT, so it ignored the window entirely: a sender
     * could push any number of unacknowledged envelopes, and the receiver drops those that
     * land more than {@code WINDOW_MAX} ahead of its next expected sequence.
     *
     * @return True if ready
     */
    public boolean isReadyToSend() {
        if (isFalse(outlet.isUsable())) {
            log.trace("Channel: Link is not usable.");
            return false;
        }

        lock.lock();
        try {
            int outstanding = 0;
            for (Envelope envelope : txRing) {
                if (Objects.equals(envelope.getOutlet(), outlet)
                        && (isNull(envelope.getPacket())
                            || outlet.getPacketState(envelope.getPacket()) != MSGSTATE_DELIVERED)) {
                    outstanding++;
                }
            }
            if (outstanding >= window.get()) {
                return false;
            }
        } finally {
            lock.unlock();
        }

        return true;
    }

    /**
     * True once the underlying link is closed: nothing sent on this channel can be delivered
     * any more, so writers waiting for {@link #isReadyToSend()} should give up.
     *
     * @return true if the outlet's link is closed
     */
    public boolean isClosed() {
        return outlet.isClosed();
    }

    private void packetTxOp(Packet packet, Function<Envelope, Boolean> op) {
        var envelope = txRing.stream()
                .filter(e -> Arrays.equals(outlet.getPacketId(e.getPacket()), outlet.getPacketId(packet)))
                .findFirst()
                .orElse(null);

        lock.lock();
        try {
            if (nonNull(envelope) && op.apply(envelope)) {
                envelope.setTracked(false);

                if (isFalse(txRing.remove(envelope))) {
                    log.debug("Channel: Envelope not found in TX ring");
                } else {
                    if (window.get() < this.windowMax.get()) {
                        window.incrementAndGet();
                    }
                    if (outlet.rtt() != 0) {
                        if (outlet.rtt() > RTT_FAST) {
                            fastRateRounds.set(0);
                            if (outlet.rtt() > RTT_MEDIUM) {
                                mediumRateRounds.set(0);
                            } else {
                                mediumRateRounds.incrementAndGet();
                                if ((windowMax.get() < WINDOW_MAX_MEDIUM) && (mediumRateRounds.get() == FAST_RATE_THRESHOLD)) {
                                    windowMax.set(WINDOW_MAX_MEDIUM);
                                    windowMin.set(WINDOW_MIN_LIMIT_MEDIUM);
                                }
                            }
                        } else {
                            fastRateRounds.incrementAndGet();
                            if ((windowMax.get() < WINDOW_MAX_FAST) && (fastRateRounds.get() == FAST_RATE_THRESHOLD)) {
                                windowMax.set(WINDOW_MAX_FAST);
                                windowMin.set(WINDOW_MIN_LIMIT_FAST);
                            }
                        }
                    } else {
                        log.trace("Envelope not found in TX ring for {}", this);
                    }
                }
            }
        } finally {
            lock.unlock();
        }

        if (isNull(envelope)) {
            log.trace("Channel: Spurious message received on {}", this);
        }
    }

    private void packetDelivered(Packet packet) {
        packetTxOp(packet, envelope -> true);
    }

    private void updatePacketTimeouts() {
        for (Envelope e : this.txRing) {
            var updatedTimeout = getPacketTimeoutTime(e.getTries());
            var ep = e.getPacket();
            if (nonNull(ep)) {
                var epr = ep.getReceipt();
                if ((nonNull(epr) && epr.getTimeout() > 0)) {
                    if (updatedTimeout > epr.getTimeout()) {
                        epr.setTimeout(updatedTimeout);
                    }
                }
            }
        }
    }

    /**
     * How long to wait for a packet to be proven before resending it, in
     * milliseconds.
     * <p>
     * Transcribed from {@code Channel._get_packet_timeout_time}:
     * {@code pow(1.5, tries-1) * max(rtt*2.5, 0.025) * (len(tx_ring)+1.5)},
     * in seconds, converted to milliseconds here because
     * {@code PacketReceipt.timeout} is milliseconds.
     * <p>
     * The term that matters most is {@code tx_ring.size() + 1.5}: the allowance
     * scales with how many packets are already in flight, because a packet
     * queued behind a full window legitimately takes longer to be proven. The
     * previous constant factor of 5 ignored queue depth entirely, so on a busy
     * channel packets were declared timed out while they were merely waiting
     * their turn — each retry burning one of five tries until the link was torn
     * down. The exponent was also 2 rather than 1.5, and the RTT floor was
     * 100 (read as milliseconds) rather than the reference's 25 ms.
     */
    private long getPacketTimeoutTime(int tries) {
        return packetTimeoutMillis(tries, outlet.rtt(), txRing.size());
    }

    /**
     * The formula itself, separated so it can be checked against the reference
     * without standing up a live link.
     *
     * @param tries       attempt number, from 1
     * @param rttSeconds  link round-trip time in seconds
     * @param inFlight    packets currently in the TX ring
     * @return timeout in milliseconds
     */
    static long packetTimeoutMillis(int tries, double rttSeconds, int inFlight) {
        var rttAllowanceSeconds = Math.max(rttSeconds * 2.5, 0.025);
        var timeoutSeconds = Math.pow(1.5, tries - 1) * rttAllowanceSeconds * (inFlight + 1.5);

        return (long) (timeoutSeconds * 1000);
    }

    private void packetTimeout(Packet packet) {
        // Deferred until AFTER packetTxOp releases Channel.lock. Calling
        // outlet.timedOut() (→ Link.teardown, synchronized on Link) or
        // shutdown() from inside the retry lambda would run them while
        // Channel.lock is still held — and Link.receive → Channel.receive
        // takes the two locks in the opposite order. That's an ABBA
        // deadlock (observed: Synchronizer parked on Channel.lock while a
        // worker was blocked on the Link monitor).
        final boolean[] shouldTeardown = { false };

        Function<Envelope, Boolean> retryEnvelope = envelope -> {
            if (outlet.isClosed()) {
                // Link is already CLOSED (torn down by us, the remote, or a prior retry-exceeded).
                // Resends can't route (outbound() returns false), so they only produce
                // "No interfaces could process (resend)" noise and burn retries. Drop the in-flight
                // packet and stop — no teardown needed, the Link is already gone.
                log.debug("Channel: link CLOSED, dropping in-flight packet resend");
                return true; // remove envelope from TX ring; leave shouldTeardown false
            }
            if (envelope.getTries() >= maxTries) {
                log.error("Channel: Retry count exceeded, tearing down Link.");
                shouldTeardown[0] = true;
                return true;
            }
            envelope.setTries(envelope.getTries() + 1);
            outlet.resend(envelope.getPacket());
            outlet.setPacketDeliveredCallback(envelope.getPacket(), this::packetDelivered);
            outlet.setPacketTimeoutCallback(envelope.getPacket(), this::packetTimeout, getPacketTimeoutTime(envelope.getTries()));
            updatePacketTimeouts();

            if (window.get() > this.windowMin.get()) {
                window.decrementAndGet();

                if (windowMax.get() > (windowMin.get() + windowFlexibility)) {
                    windowMax.decrementAndGet();
                }
            }

            return false;
        };

        if (outlet.getPacketState(packet) != MSGSTATE_DELIVERED) {
            packetTxOp(packet, retryEnvelope);
        }

        // Runs OUTSIDE Channel.lock — safe to take Link monitor / Channel monitor here.
        if (shouldTeardown[0]) {
            shutdown();
            outlet.timedOut();
        }
    }

    /**
     * Send a message. If a message send is attempted and {@link Channel} is not ready, an exception is thrown.
     *
     * @param message {@link MessageBase}
     * @return {@link Envelope}
     */
    public Envelope send(MessageBase message) {
        Envelope envelope;
        lock.lock();
        try {
            if (isFalse(isReadyToSend())) {
                throw new IllegalStateException("Link is not ready");
                //throw new RChannelException(RChannelExceptionType.ME_LINK_NOT_READY, "Link is not ready");
            }
            envelope = new Envelope(outlet, message, nextSequence.get());
            nextSequence.set(nextSequence.incrementAndGet() % SEQ_MODULUS);
            // Sequences are assigned here, under the lock, in increasing order (mod
            // SEQ_MODULUS), so appending keeps txRing in send order.
            envelope.setTracked(true);
            txRing.add(envelope);

//            if (isNull(envelope)) {
//                throw new RuntimeException("BlockingIOError");
//            }

            try {
                envelope.pack();
            } catch (RChannelException e) {
                log.error("Error packing envelope", e);
            }
            if (getLength(envelope.getRaw()) > outlet.getMdu()) {
                throw new IllegalStateException(
                        String.format("Packed message too big for packet %s > %s", getLength(envelope.getRaw()), outlet.getMdu())
                );
                //throw new RChannelException(RChannelExceptionType.ME_TOO_BIG,
                //    String.format("Packed message too big for packet %s > %s", getLength(envelope.getRaw()), outlet.getMdu())
                //);
            }
            envelope.setPacket(outlet.send(envelope.getRaw()));
            envelope.setTries(envelope.getTries() + 1);
            outlet.setPacketDeliveredCallback(envelope.getPacket(), this::packetDelivered);
            outlet.setPacketTimeoutCallback(envelope.getPacket(), this::packetTimeout, getPacketTimeoutTime(envelope.getTries()));

            return envelope;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Maximum Data Unit: the number of bytes available
     * for a message to consume in a single send. This
     * value is adjusted from the {@link io.reticulum.link.Link} MDU to accommodate
     * message header information.
     *
     * @return number of bytes available
     */
    public int getMdu() {
        return this.outlet.getMdu() - 6;
    }
}
