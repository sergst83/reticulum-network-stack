package io.reticulum.link;

import io.reticulum.Reticulum;
import io.reticulum.Transport;
import io.reticulum.channel.Channel;
import io.reticulum.channel.LinkChannelOutlet;
import io.reticulum.cryptography.Stamp;
import io.reticulum.cryptography.Token;
import io.reticulum.destination.AbstractDestination;
import io.reticulum.destination.Destination;
import io.reticulum.destination.DestinationType;
import io.reticulum.destination.Request;
import io.reticulum.destination.Response;
import io.reticulum.identity.Identity;
import io.reticulum.identity.IdentityKnownDestination;
import io.reticulum.interfaces.ConnectionInterface;
import io.reticulum.packet.Packet;
import io.reticulum.packet.PacketContextType;
import io.reticulum.packet.PacketType;
import io.reticulum.resource.Resource;
import io.reticulum.resource.ResourceAdvertisement;
import io.reticulum.resource.ResourceStatus;
import io.reticulum.resource.ResourceStrategy;
import io.reticulum.utils.IdentityUtils;
import io.reticulum.utils.MsgPackUtils;
import lombok.Getter;
import lombok.NonNull;
import lombok.Setter;
import lombok.SneakyThrows;
import lombok.ToString;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.codec.binary.Hex;
import org.bouncycastle.crypto.agreement.X25519Agreement;
import org.bouncycastle.crypto.digests.SHA256Digest;
import org.bouncycastle.crypto.generators.HKDFBytesGenerator;
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters;
import org.bouncycastle.crypto.params.HKDFParameters;
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters;
import org.bouncycastle.crypto.params.X25519PublicKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;
import org.msgpack.core.MessagePack;
import org.msgpack.value.ValueFactory;

import java.io.IOException;
import java.math.BigInteger;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

import static io.reticulum.constant.IdentityConstant.HASHLENGTH;
import static io.reticulum.constant.IdentityConstant.KEYSIZE;
import static io.reticulum.constant.IdentityConstant.SIGLENGTH;
import static io.reticulum.constant.LinkConstant.ECPUBSIZE;
import static io.reticulum.constant.LinkConstant.ESTABLISHMENT_TIMEOUT_PER_HOP;
import static io.reticulum.constant.LinkConstant.KEEPALIVE;
import static io.reticulum.constant.LinkConstant.KEEPALIVE_TIMEOUT_FACTOR;
import static io.reticulum.constant.LinkConstant.LINK_MTU_SIZE;
import static io.reticulum.constant.LinkConstant.ENABLED_MODES;
import static io.reticulum.constant.LinkConstant.MDU;
import static io.reticulum.constant.LinkConstant.MODE_BYTEMASK;
import static io.reticulum.constant.LinkConstant.MODE_DEFAULT;
import static io.reticulum.constant.LinkConstant.MTU_BYTEMASK;
import static io.reticulum.constant.LinkConstant.STALE_GRACE;
import static io.reticulum.constant.LinkConstant.derivedKeyLength;
import static io.reticulum.constant.LinkConstant.modeDescription;
import static io.reticulum.constant.LinkConstant.STALE_TIME;
import static io.reticulum.constant.LinkConstant.TRAFFIC_TIMEOUT_FACTOR;
import static io.reticulum.constant.IdentityConstant.AES128_BLOCKSIZE;
import static io.reticulum.constant.IdentityConstant.TOKEN_OVERHEAD;
import static io.reticulum.constant.ReticulumConstant.HEADER_MINSIZE;
import static io.reticulum.constant.ReticulumConstant.IFAC_MIN_SIZE;
import static io.reticulum.constant.ReticulumConstant.MTU;
import static io.reticulum.constant.TransportConstant.ALWAYS_STAMP_LRS;
import static io.reticulum.constant.TransportConstant.LR_COST;
import static io.reticulum.constant.TransportConstant.STAMP_LRS;
import static io.reticulum.constant.ResourceConstant.HASHMAP_IS_EXHAUSTED;
import static io.reticulum.constant.ResourceConstant.MAPHASH_LEN;
import static io.reticulum.constant.ResourceConstant.RESPONSE_MAX_GRACE_TIME;
import static io.reticulum.destination.DestinationType.LINK;
import static io.reticulum.destination.DestinationType.SINGLE;
import static io.reticulum.destination.Direction.IN;
import static io.reticulum.destination.ProofStrategy.PROVE_ALL;
import static io.reticulum.destination.ProofStrategy.PROVE_APP;
import static io.reticulum.destination.RequestPolicy.ALLOW_ALL;
import static io.reticulum.destination.RequestPolicy.ALLOW_LIST;
import static io.reticulum.destination.RequestPolicy.ALLOW_NONE;
import static io.reticulum.link.LinkStatus.ACTIVE;
import static io.reticulum.link.LinkStatus.CLOSED;
import static io.reticulum.link.LinkStatus.HANDSHAKE;
import static io.reticulum.link.LinkStatus.PENDING;
import static io.reticulum.link.LinkStatus.STALE;
import static io.reticulum.link.TeardownSession.DESTINATION_CLOSED;
import static io.reticulum.link.TeardownSession.INITIATOR_CLOSED;
import static io.reticulum.link.TeardownSession.TIMEOUT;
import static io.reticulum.packet.PacketContextType.CHANNEL;
import static io.reticulum.packet.PacketContextType.LINKCLOSE;
import static io.reticulum.packet.PacketContextType.LINKIDENTIFY;
import static io.reticulum.packet.PacketContextType.LRPROOF;
import static io.reticulum.packet.PacketContextType.LRRTT;
import static io.reticulum.packet.PacketContextType.REQUEST;
import static io.reticulum.packet.PacketContextType.RESOURCE;
import static io.reticulum.packet.PacketContextType.RESOURCE_ADV;
import static io.reticulum.packet.PacketContextType.RESOURCE_HMU;
import static io.reticulum.packet.PacketContextType.RESOURCE_ICL;
import static io.reticulum.packet.PacketContextType.RESOURCE_PRF;
import static io.reticulum.packet.PacketContextType.RESOURCE_REQ;
import static io.reticulum.packet.PacketContextType.RESPONSE;
import static io.reticulum.packet.PacketType.DATA;
import static io.reticulum.packet.PacketType.PROOF;
import static io.reticulum.resource.ResourceStrategy.ACCEPT_ALL;
import static io.reticulum.resource.ResourceStrategy.ACCEPT_APP;
import static io.reticulum.resource.ResourceStrategy.ACCEPT_NONE;
import static io.reticulum.utils.IdentityUtils.concatArrays;
import static io.reticulum.utils.IdentityUtils.truncatedHash;
import static java.math.BigInteger.ONE;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;
import static java.util.concurrent.CompletableFuture.runAsync;
import static java.util.concurrent.Executors.defaultThreadFactory;
import static org.apache.commons.lang3.ArrayUtils.getLength;
import static org.apache.commons.lang3.ArrayUtils.subarray;
import static org.apache.commons.lang3.BooleanUtils.isFalse;

@Slf4j
@Getter
@Setter
@ToString(of = {"linkId"})
public class Link extends AbstractDestination {

    private byte[] linkId;
    private ConnectionInterface attachedInterface;
    private Instant requestTime;

    private long rtt;
    private AtomicLong establishmentCost = new AtomicLong(0);
    private LinkCallbacks callbacks = new LinkCallbacks();
    private ResourceStrategy resourceStrategy = ACCEPT_NONE;
    private List<Resource> outgoingResources = new CopyOnWriteArrayList<>();
    private List<Resource> incomingResources = new CopyOnWriteArrayList<>();
    private List<RequestReceipt> pendingRequests = new CopyOnWriteArrayList<>();
    private Instant lastInbound;
    private Instant lastOutbound;
    private Instant lastProof;
    private Instant lastData;
    private BigInteger tx = BigInteger.valueOf(0);
    private BigInteger rx = BigInteger.valueOf(0);
    private BigInteger txBytes = BigInteger.valueOf(0);
    private BigInteger rxBytes = BigInteger.valueOf(0);
    private Integer rssi;
    private Integer snr;
    private Integer q;
    private int trafficTimeoutFactor = TRAFFIC_TIMEOUT_FACTOR;
    private int keepaliveTimeoutFactor = KEEPALIVE_TIMEOUT_FACTOR;
    private int keepalive = KEEPALIVE;
    private int staleTime = STALE_TIME;
    private ReentrantLock watchdogLock = new ReentrantLock();
    private volatile LinkStatus status = PENDING;
    private Instant activatedAt;
    private DestinationType type = LINK;
    private Destination owner;
    private Destination destination;
    private Integer expectedHops;
    /** When this link's path was re-balanced, or null if it has not been. */
    private Instant rebalanced;
    private Identity remoteIdentity;
    private boolean trackPhyStats = false;
    private Channel channel;
    private boolean initiator;
    /**
     * {@code RESPONSE_MAX_GRACE_TIME * 1.125} expressed in milliseconds, for the
     * default request timeout calculation. The reference constant is in seconds.
     */
    private static final long RESPONSE_MAX_GRACE_TIME_MS_SCALED = Math.round(RESPONSE_MAX_GRACE_TIME * 1.125 * 1000);

    /** Link cipher mode — one of the MODE_* constants in LinkConstant. */
    private int mode = MODE_DEFAULT;
    /** Negotiated link MTU; defaults to the global MTU until confirmed by handshake. */
    private int mtu = MTU;
    /**
     * Maximum data unit for this link, derived from the negotiated {@link #mtu}.
     * Starts at the value implied by the default MTU and is recomputed by
     * {@link #updateMdu()} once the MTU is agreed.
     */
    private int mdu = MDU;
    private X25519PrivateKeyParameters prv;
    private X25519PublicKeyParameters pub;
    private byte[] pubBytes;
    private Ed25519PrivateKeyParameters sigPrv;
    private Ed25519PublicKeyParameters sigPub;
    private byte[] sigPubBytes;
    /**
     * Timeout in <b>milliseconds</b>.
     * <p>
     * Both writers assign milliseconds — {@link #init()} from {@code firstHopTimeout()} (ms) plus
     * {@code ESTABLISHMENT_TIMEOUT_PER_HOP} (6000 ms) per hop, and
     * {@code LinkUtils.validateRequest()} for inbound links — and both log the value as "ms".
     * This javadoc previously said "seconds", which is how the watchdog came to consume it via
     * {@code plusSeconds()}: a 1000x overshoot that kept PENDING/HANDSHAKE watchdog threads
     * parked for hours (outbound) or days (inbound) instead of seconds, leaking one thread per
     * link attempt. Keep this unit and the watchdog's {@code plusMillis()} calls in agreement.
     */
    private int establishmentTimeout;
    private Token token;
    private byte[] peerPubBytes;
    private X25519PublicKeyParameters peerPub;
    private byte[] peerSigPubBytes;
    private Ed25519PublicKeyParameters peerSigPub;
    private byte[] requestData;
    private Packet packet;
    private byte[] hash;
    private byte[] sharedKey;
    private byte[] derivedKey;
    private long establishmentRate;
    private TeardownSession teardownReason;
    private Consumer<Link> establishedCallback;
    private Consumer<Link> closedCallback;

    @SneakyThrows
    private void init() {
        this.lastInbound = Instant.now();
        this.lastData = Instant.EPOCH;
        if (nonNull(destination) && destination.getType() != SINGLE) {
            throw new IllegalArgumentException("Links can only be established to the SINGLE destination type");
        }
        if (isNull(this.destination)) {
            this.initiator = false;
            this.sigPrv = owner.getIdentity().getSigPrv();
            this.sigPub = sigPrv.generatePublicKey();
            this.sigPubBytes = sigPub.getEncoded();
            this.prv = new X25519PrivateKeyParameters(new SecureRandom());
        } else {
            this.initiator = true;
            this.expectedHops = Transport.getInstance().hopsTo(destination.getHash());
            this.establishmentTimeout = Transport.getInstance().firstHopTimeout(destination.getHash())
                    + ESTABLISHMENT_TIMEOUT_PER_HOP * Math.max(1, Transport.getInstance().hopsTo(destination.getHash()));

            // A fresh signing key is generated per link request. When link request
            // stamping applies, the X25519 public key is generated such that it
            // satisfies the announced link cost over the material
            // destination_hash || sig_pub_bytes (RNS/Link.py:320-387).
            /**
     * Link constructor: the stamped link-request path (RNS/Link.py:320-387)
     * mines an X25519 key whose public part satisfies the announced link
     * cost over {@code destination_hash || sig_pub_bytes} synchronously on
     * the constructing thread — the reference does the same at request time.
     * Cost note for hosts: at the default 12.5 bits roughly 5.8k candidate
     * keys are generated per link on this thread; the announce and path
     * request stamps already run on the shared pool.
     */
    this.sigPrv = new Ed25519PrivateKeyParameters(new SecureRandom());
            this.sigPub = sigPrv.generatePublicKey();
            this.sigPubBytes = sigPub.getEncoded();

            var recalledCost = IdentityKnownDestination.recallLinkCost(destination.getHash());
            double linkCost = nonNull(recalledCost)
                    ? recalledCost
                    : (ALWAYS_STAMP_LRS ? LR_COST : 0.0);

            if (STAMP_LRS && linkCost > 0) {
                var stampMaterial = concatArrays(destination.getHash(), sigPubBytes);
                var stampedKey = Stamp.generateStampedKey(stampMaterial, linkCost);
                if (isNull(stampedKey)) {
                    throw new IllegalStateException("Could not generate link request stamp for "
                            + Hex.encodeHexString(destination.getHash()));
                }
                this.prv = new X25519PrivateKeyParameters(stampedKey.privateBytes, 0);
                log.debug("Generated stamped link request key with value {} for {}",
                        stampedKey.value, Hex.encodeHexString(destination.getHash()));
            } else {
                this.prv = new X25519PrivateKeyParameters(new SecureRandom());
            }
        }

        this.pub = prv.generatePublicKey();
        this.pubBytes = pub.getEncoded();

        if (isNull(peerPubBytes)) {
            this.peerPub = null;
        } else {
            loadPeer(peerPubBytes, peerSigPubBytes);
        }

        if (nonNull(establishedCallback)) {
            setLinkEstablishedCallback(establishedCallback);
        }
        if (nonNull(closedCallback)) {
            setLinkClosedCallback(closedCallback);
        }

        if (this.initiator) {
            // Advertise the next-hop interface's hardware MTU when link MTU
            // discovery is enabled and that interface declares one; otherwise
            // stay at the Reticulum default (RNS/Link.py:304-310).
            var nextHopHwMtu = Transport.getInstance().nextHopInterfaceHwMtu(destination.getHash());
            if (Reticulum.linkMtuDiscovery() && nonNull(nextHopHwMtu)) {
                this.mtu = nextHopHwMtu;
                log.debug("Signalling link MTU of {} bytes for link", nextHopHwMtu);
            }
            updateMdu();

            // Always include signalling bytes in the link request (mirrors Python behaviour)
            var sb = signallingBytes(this.mtu, this.mode);
            this.requestData = concatArrays(pubBytes, sigPubBytes, sb);
            this.packet = new Packet(destination, requestData, PacketType.LINKREQUEST);
            this.packet.pack();
            this.establishmentCost.getAndIncrement();
            // Compute link ID with signalling bytes stripped (mirrors Python link_id_from_lr_packet)
            this.linkId = io.reticulum.utils.LinkUtils.linkIdFromLrPacket(this.packet);
            this.hash = this.linkId;
            Transport.getInstance().registerLink(this);
            this.requestTime = Instant.now();
            startWatchdog();
            this.packet.send();
            this.hadOutbound();

            if (!this.packet.isSent()) {
                // LINKREQUEST could not be sent (e.g. jobsLock busy or no interface).
                // The link is already in pendingLinks; leaving it there as a zombie for
                // the full establishmentTimeout would fire expirePath() → cull cascade.
                // Close it immediately instead.
                log.warn("LINKREQUEST for {} could not be sent, closing link immediately to prevent zombie",
                        Hex.encodeHexString(linkId));
                this.status = CLOSED;
                this.teardownReason = TIMEOUT;
                linkClosed();
            } else {
                log.debug("Link request {}  sent to {}", linkId, destination);
                log.trace("Establishment timeout is {} ms  for link request {}", establishmentTimeout, linkId);
            }
        }
    }

    public Link(Destination destination) {
        this.destination = destination;
        init();
    }

    public Link(
        Destination owner,
        byte[] peerPubBytes,
        byte[] peerSigPubBytes
    ) {
        this.owner = owner;
        loadPeer(peerPubBytes, peerSigPubBytes);
        init();
    }

    public Link (
        Destination destination,
        Consumer<Link> estabishedCallback,
        Consumer<Link> closedCallback,
        Destination owner,
        byte[] peerPubBytes,
        byte[] peerSigPubBytes
    ) {
        this.destination = destination;
        this.establishedCallback = estabishedCallback;
        this.closedCallback = closedCallback;
        this.owner = owner;
        this.peerPubBytes = peerPubBytes;
        this.peerSigPubBytes = peerSigPubBytes;
        init();
    }

    private void loadPeer(byte[] peerPubBytes, byte[] peerSigPubBytes) {
        this.peerPubBytes = peerPubBytes;
        this.peerPub = new X25519PublicKeyParameters(this.peerPubBytes);

        this.peerSigPubBytes = peerSigPubBytes;
        this.peerSigPub = new Ed25519PublicKeyParameters(this.peerSigPubBytes);

//        if not hasattr(self.peer_pub, "curve"):
//            self.peer_pub.curve = Link.CURVE
    }

    public boolean isInitiator() {
        return this.initiator;
    }

    /**
     * Set link ID and hash directly from a pre-computed byte array.
     *
     * @param id full length identifier including any required padding/signaling fields
    */
    public void setLinkId(byte[] id) {
        this.linkId = id;
        this.hash = id;
    }

    /**
     * Set link ID and hash from a LINKREQUEST packet using its raw truncated hash (no signalling stripping).
     *
     * @param packet {@link Packet}
     */
    public void setLinkIdFromPacket(Packet packet) {
        setLinkId(packet.getTruncatedHash());
    }

    /**
     * Recomputes {@link #mdu} from the negotiated {@link #mtu}.
     * <p>
     * Mirrors {@code Link.update_mdu} (RNS/Link.py:512). Until this existed the
     * link kept the MDU implied by the default MTU, so a negotiated increase
     * bought no extra payload per packet.
     */
    public void updateMdu() {
        this.mdu = mduForMtu(this.mtu);
    }

    /**
     * The MDU implied by a given link MTU. Split out from {@link #updateMdu()}
     * so the formula can be exercised without constructing a Link.
     *
     * @param mtu the negotiated link MTU
     * @return the maximum data unit for that MTU
     */
    public static int mduForMtu(final int mtu) {
        return (int) (Math.floor(
                (mtu - IFAC_MIN_SIZE - HEADER_MINSIZE - TOKEN_OVERHEAD) / (double) AES128_BLOCKSIZE)
                * AES128_BLOCKSIZE - 1);
    }

    /**
     * @return the link MDU once the link is active, or the default MDU otherwise
     */
    public int getMdu() {
        return status == ACTIVE ? this.mdu : MDU;
    }

    public synchronized void handshake() {
        if (status == PENDING && nonNull(this.prv)) {
            // Derived key length is selected by the negotiated cipher mode: 32 bytes
            // for AES-128-CBC, 64 for AES-256-CBC. Throws for any unsupported mode,
            // mirroring the TypeError raised by the reference implementation.
            var derivedKeyLength = derivedKeyLength(this.mode);

            this.status = LinkStatus.HANDSHAKE;

            var agreement = new X25519Agreement();
            agreement.init(this.prv);
            var sharedKey = new byte[agreement.getAgreementSize()];
            agreement.calculateAgreement(peerPub, sharedKey, 0);
            this.sharedKey = sharedKey;

            var hkdf = new HKDFBytesGenerator(new SHA256Digest());
            hkdf.init(new HKDFParameters(sharedKey, getSalt(), getContext()));
            var derivedKey = new byte[derivedKeyLength];
            hkdf.generateBytes(derivedKey, 0, derivedKey.length);
            this.derivedKey = derivedKey;
        } else {
            log.error("Handshake attempt on {} with invalid state {}", this, status);
        }
    }

    @SneakyThrows
    /**
     * Compute the 3-byte MTU/mode signalling field appended to link requests and proofs.
     *
     * @param mtu  link MTU (up to 21 bits)
     * @param mode link cipher mode (3 bits)
     * @return 3 big-endian bytes encoding the combined signalling value
     */
    public static byte[] signallingBytes(int mtu, int mode) {
        if (!ENABLED_MODES.contains(mode)) {
            throw new IllegalArgumentException("Requested link mode " + modeDescription(mode) + " not enabled");
        }
        // Python: signalling_value = (mtu & MTU_BYTEMASK) + (((mode<<5) & MODE_BYTEMASK)<<16)
        int value = (mtu & MTU_BYTEMASK) | (((mode << 5) & MODE_BYTEMASK) << 16);
        return new byte[]{(byte) (value >> 16), (byte) (value >> 8), (byte) value};
    }

    /**
     * Extract MTU from the signalling bytes at the end of a link-proof packet's data.
     *
     * @param data raw packet data field
     * @return parsed MTU, or {@code null} if the packet is not extended size
     */
    public static Integer mtuFromLpPacket(byte[] data) {
        int offset = SIGLENGTH / 8 + ECPUBSIZE / 2;
        if (getLength(data) == offset + LINK_MTU_SIZE) {
            int b0 = data[offset] & 0x1F;       // low 5 bits = MTU bits 16-20
            int b1 = data[offset + 1] & 0xFF;
            int b2 = data[offset + 2] & 0xFF;
            return (b0 << 16) | (b1 << 8) | b2;
        }
        return null;
    }

    /**
     * Extract the cipher mode from the signalling bytes of a link-proof packet.
     *
     * @param data raw packet data field
     * @return mode value, or {@link io.reticulum.constant.LinkConstant#MODE_DEFAULT} if not extended
     */
    public static int modeFromLpPacket(byte[] data) {
        int offset = SIGLENGTH / 8 + ECPUBSIZE / 2;
        if (getLength(data) > offset) {
            return (data[offset] & 0xFF) >> 5;
        }
        return MODE_DEFAULT;
    }

    /**
     * Extract MTU from the signalling bytes of a link-request packet's data.
     *
     * @param data raw link-request data field
     * @return parsed MTU, or {@code null} if not extended size
     */
    public static Integer mtuFromLrPacket(byte[] data) {
        if (getLength(data) == ECPUBSIZE + LINK_MTU_SIZE) {
            int b0 = data[ECPUBSIZE] & 0x1F;
            int b1 = data[ECPUBSIZE + 1] & 0xFF;
            int b2 = data[ECPUBSIZE + 2] & 0xFF;
            return (b0 << 16) | (b1 << 8) | b2;
        }
        return null;
    }

    /**
     * Return a copy of a link-request data field with its MTU signalling bytes
     * replaced, so the request advertises {@code mtu} instead.
     * <p>
     * Used by {@code Transport} to clamp an advertised MTU down to what an
     * interface can carry ({@code RNS/Transport.py:2556,2082}).
     *
     * @param data raw link-request data field
     * @param mtu  the MTU to advertise instead of the interface default
     * @param mode the cipher mode to signal alongside it
     * @return a copy of {@code data} with its MTU signalling bytes replaced
     * @throws IllegalArgumentException if {@code mode} is not an enabled mode
     */
    public static byte[] withClampedMtu(byte[] data, int mtu, int mode) {
        var clamped = signallingBytes(mtu, mode);
        var rewritten = Arrays.copyOf(data, getLength(data));
        System.arraycopy(clamped, 0, rewritten, getLength(data) - LINK_MTU_SIZE, LINK_MTU_SIZE);

        return rewritten;
    }

    /**
     * Return a copy of a link-request data field with its MTU signalling bytes
     * removed, so the link falls back to the Reticulum default MTU.
     * <p>
     * Used by {@code Transport} where an interface declares no hardware MTU at
     * all ({@code RNS/Transport.py:2553,2071}).
     *
     * @param data raw link-request data field
     * @return a copy of {@code data} with its MTU signalling bytes removed
     */
    public static byte[] withoutMtuSignalling(byte[] data) {
        return Arrays.copyOf(data, getLength(data) - LINK_MTU_SIZE);
    }

    /**
     * Extract the cipher mode from a link-request packet's data.
     *
     * @param data raw link-request data field
     * @return mode value, or {@link io.reticulum.constant.LinkConstant#MODE_DEFAULT} if not extended
     */
    public static int modeFromLrPacket(byte[] data) {
        if (getLength(data) > ECPUBSIZE) {
            // Python: (packet.data[ECPUBSIZE] & MODE_BYTEMASK) >> 5
            return (data[ECPUBSIZE] & MODE_BYTEMASK) >> 5;
        }
        return MODE_DEFAULT;
    }

    public void prove() {
        var sb = signallingBytes(this.mtu, this.mode);
        var signedData = concatArrays(this.linkId, this.pubBytes, this.sigPubBytes, sb);
        var signature = this.owner.getIdentity().sign(signedData);

        var proofData = concatArrays(signature, this.pubBytes, sb);
        var proof = new Packet(this, proofData, PROOF, LRPROOF);
        proof.send();
        this.establishmentCost.getAndAdd(proof.getRaw().length);
        this.hadOutbound();
    }

    @SneakyThrows
    public void provePacket(Packet packet) {
        if (status == CLOSED) {
            // The link closed between receiving the packet and proving it; there is no one
            // left to send the proof to, and Packet.send would throw on the receive thread.
            log.debug("Link {}: not proving packet, link already closed", this);
            return;
        }
        var signature = sign(packet.getPacketHash());
        // TODO: Hardcoded as explicit proof for now
        // if Reticulum.shouldUseImplicitProof():
        //   proofData = signature
        // else:
        //   proofData = packet.packetHash + signature
        var proofData = concatArrays(packet.getPacketHash(), signature);

        var proof = new Packet(this, proofData, PROOF);
        proof.send();
        this.hadOutbound();
    }

    public synchronized void validateProof(Packet packet) {
        try {
            if (this.status == PENDING) {
                var data = packet.getData();
                final int baseLen = SIGLENGTH / 8 + ECPUBSIZE / 2;
                final int extLen  = baseLen + LINK_MTU_SIZE;

                // Strip and remember signalling bytes if the proof is extended-size
                byte[] sb = new byte[0];
                if (getLength(data) == extLen) {
                    // The responder must confirm the mode we requested; a mismatch
                    // means the peers would derive different key lengths.
                    var proofMode = modeFromLpPacket(data);
                    if (proofMode != this.mode) {
                        throw new IllegalStateException(
                                "Invalid link mode " + modeDescription(proofMode) + " in link request proof");
                    }
                    Integer confirmedMtu = mtuFromLpPacket(data);
                    if (confirmedMtu != null) {
                        this.mtu = confirmedMtu;
                        updateMdu();
                    }
                    sb   = signallingBytes(this.mtu, this.mode);
                    data = subarray(data, 0, baseLen);
                }

                if (this.initiator && getLength(data) == baseLen) {
                    var peerPubBytes = subarray(data, SIGLENGTH / 8, baseLen);
                    var peerSigPubBytes = subarray(destination.getIdentity().getPublicKey(), ECPUBSIZE / 2, ECPUBSIZE);
                    loadPeer(peerPubBytes, peerSigPubBytes);
                    handshake();

                    establishmentCost.getAndAdd(packet.getRaw().length);
                    var signedData = concatArrays(linkId, this.peerPubBytes, this.peerSigPubBytes, sb);
                    var signature = subarray(data, 0, SIGLENGTH / 8);

                    if (destination.getIdentity().validate(signature, signedData)) {
                        if (status != HANDSHAKE) {
                            throw new IllegalStateException("Invalid link state for proof validation");
                        }
                        this.rtt = Duration.between(requestTime, Instant.now()).toMillis();
                        this.attachedInterface = packet.getReceivingInterface();
                        this.remoteIdentity = this.destination.getIdentity();
                        this.status = ACTIVE;
                        this.activatedAt = Instant.now();
                        this.lastProof = this.activatedAt;
                        Transport.getInstance().activateLink(this);

                        log.info("Link {} established with {}, RTT is {} ms", this, destination, rtt);

                        if (rtt > 0 && establishmentCost.get() > 0) {
                            this.establishmentRate = this.establishmentCost.get() / rtt;
                        }

                        try (var packer = MessagePack.newDefaultBufferPacker()) {
                            // Python sends RTT in seconds, Java stores in milliseconds
                            packer.packFloat((float) (this.rtt / 1000.0f));

                            var rttData = packer.toByteArray();
                            var rttPacket = new Packet(this, rttData, LRRTT);
                            rttPacket.send();

                            this.hadOutbound();
                        }

                        if (nonNull(callbacks.getLinkEstablished())) {
                            this.getCallbacks().getLinkEstablished().accept(this);
                        }
                    } else {
                        log.debug("Invalid link proof signature received by {}. Ignoring.", this);
                    }
                }
            }
        } catch (IllegalStateException e) {
            // Expected: protocol violations (invalid mode, invalid state, signature mismatch)
            status = CLOSED;
            log.error("Link {} validation failed (protocol error): {}", this, e.getMessage());
        } catch (Exception e) {
            // Unexpected: fail closed without crashing the transport path.
            status = CLOSED;
            log.error("Link {} validation failed with unexpected error", this, e);
        }
    }

    /**
     * Identifies the initiator of the link to the remote peer. This can only happen
     * once the link has been established, and is carried out over the encrypted link.
     * The identity is only revealed to the remote peer, and initiator anonymity is
     * thus preserved. This method can be used for authentication.
     *
     * @param identity {@link Identity} to identify as.
     */
    @SneakyThrows
    public void identify(@NonNull Identity identity) {
        if (this.initiator && this.status == ACTIVE) {
            var signedData = concatArrays(linkId, identity.getPublicKey());
            var signature = identity.sign(signedData);
            var proofData = concatArrays(identity.getPublicKey(), signature);

            var proof = new Packet(this, proofData, DATA, LINKIDENTIFY);
            proof.send();

            this.hadOutbound();
        }
    }

    /**
     * Sends a request to the remote peer.
     *
     * @param path The request path.
     * @param data The content associated with your message: {@code byte[]}, null, or any structure
     *             {@link MsgPackUtils#toValue} accepts (a {@code Map}, {@code List}, {@code String}, a msgpack
     *             value, ...). Packed as the reference packs {@code data} ({@code RNS/Link.py:487}), so
     *             a Python handler receives bytes as {@code bytes} and a map as a {@code dict}.
     * @param responseCallback An optional function or method with the signature
     * @param failedCallback An optional function or method with the signature to be called when a request fails.
     * @param progressCallback An optional function or method with the signature to be called when progress is made
     *                         receiving the response. Progress can be accessed as a float between 0.0 and 1.0 by the
     *                         *request_receipt.progress* property.
     * @param timeout An optional timeout in seconds for the request. If *None* is supplied it will be calculated based on link RTT.
     * @return A {@link RequestReceipt} instance if the request was sent. Or null if it was not.
     */
    public RequestReceipt request(
            String path,
            Object data,
            Consumer<RequestReceipt> responseCallback,
            Consumer<RequestReceipt> failedCallback,
            Consumer<RequestReceipt> progressCallback,
            Long timeout
    ) {
        return request(path, data, responseCallback, failedCallback, progressCallback, timeout, null);
    }

    /**
     * Sends a request to the remote peer, bounding the accepted response size.
     *
     * @param path              The request path.
     * @param data              The binary content associated with your message.
     * @param responseCallback  An optional callback invoked with the response
     *                          receipt once the response arrives.
     * @param failedCallback    An optional callback invoked when the request fails.
     * @param progressCallback  An optional callback invoked as the response is
     *                          received; progress is exposed as a float between
     *                          0.0 and 1.0 on the receipt.
     * @param timeout           An optional timeout in seconds for the request. If
     *                          null it is calculated based on link RTT.
     * @param maxResponseSize largest accepted response in bytes, or null for no
     *                        limit. An oversized response fails the request
     *                        instead of being delivered.
     * @return A {@link RequestReceipt} instance if the request was sent. Or null
     *         if it was not.
     */
    @SneakyThrows
    public RequestReceipt request(
            String path,
            Object data,
            Consumer<RequestReceipt> responseCallback,
            Consumer<RequestReceipt> failedCallback,
            Consumer<RequestReceipt> progressCallback,
            Long timeout,
            Integer maxResponseSize
    ) {
        byte[] requestPathHash = truncatedHash(path.getBytes(UTF_8));
        var unpackedRequest = new UnpackedRequest(Instant.now(), requestPathHash, MsgPackUtils.toValue(data));
        byte[] packedRequest;
        try (var packer = MessagePack.newDefaultBufferPacker()) {
            packer.packValue(unpackedRequest.toValue());
            packedRequest = packer.toByteArray();
        }

        // RNS/Link.py:491 — rtt*traffic_timeout_factor + RESPONSE_MAX_GRACE_TIME*1.125.
        // Python works in seconds, this class in milliseconds, so the grace term is
        // scaled accordingly. Optional.ofNullable, not Optional.of: a null timeout is
        // the documented "derive from RTT" case, and Optional.of would throw on it.
        long localTimeout = Optional.ofNullable(timeout)
                .orElse(this.rtt * this.trafficTimeoutFactor + RESPONSE_MAX_GRACE_TIME_MS_SCALED);

        if (packedRequest.length <= this.mdu) {
            var requestPacket = new Packet(this, packedRequest, DATA, REQUEST);
            var packetReceipt = requestPacket.send();

            if (isNull(packetReceipt)) {
                return null;
            } else {
                packetReceipt.setTimeout(localTimeout);

                var receipt = new RequestReceipt(
                        this,
                        packetReceipt,
                        responseCallback,
                        failedCallback,
                        progressCallback,
                        localTimeout,
                        packedRequest.length
                );
                receipt.setMaxResponseSize(maxResponseSize);

                return receipt;
            }
        } else {
            var requestId = truncatedHash(packedRequest);
            log.debug("Sending request {} as resource.", requestId);
            var requestResource = new Resource(packedRequest, this, requestId, false, localTimeout);

            var receipt = new RequestReceipt(
                    this,
                    requestResource,
                    responseCallback,
                    failedCallback,
                    progressCallback,
                    localTimeout,
                    packedRequest.length
            );
            receipt.setMaxResponseSize(maxResponseSize);

            return receipt;
        }
    }

    /**
     * Convert a wire RTT value to guarded milliseconds.
     *
     * <p>The wire value is ambiguous: Python and current Java send RTT in
     * seconds, Java nodes older than the 1.7.x compat release sent the value
     * already in milliseconds. A value above {@link io.reticulum.constant.LinkConstant#RTT_SECONDS_CEIL} is
     * implausible as seconds and is taken as milliseconds; anything at or below
     * the ceiling is disambiguated against the locally measured RTT (also
     * milliseconds) by picking the interpretation closest to it. This is what
     * lets an older Java sender on a fast link (30 ms arrives as the wire
     * value 30) be recognised as 30 ms instead of 30 seconds.
     * The result is floored by the locally measured RTT (so a garbage wire
     * value can never shrink the estimate) and capped by
     * {@link io.reticulum.constant.LinkConstant#RTT_MAX_MS} (so a corrupt wire value can never inflate request
     * timeouts, the stale grace or the watchdog sleep). NaN and negative wire
     * values fall through to the measured-Rtt floor.</p>
     *
     * @param wireSeconds  the RTT value received on the wire.
     * @param measuredRtt the locally measured round-trip time, in milliseconds.
     * @return the guarded RTT, in milliseconds.
     */
    static long guardRttMillis(float wireSeconds, long measuredRtt) {
        // The wire value is ambiguous: Python and current Java send RTT in
        // seconds, Java nodes older than the 1.7.x compat release sent the
        // already-milliseconds value straight on the wire. A value above
        // RTT_SECONDS_CEIL is implausible as seconds and is taken as
        // milliseconds; anything at or below the ceiling is disambiguated
        // against the locally measured RTT (also milliseconds) so that an
        // older Java sender with a fast link (e.g. 30 ms arrives as 30) is no
        // longer misread as 30 seconds. NaN and negative wire values fall
        // through to the measured-Rtt floor.
        long fromWire;
        if (Float.isNaN(wireSeconds) || wireSeconds <= 0) {
            fromWire = Long.MIN_VALUE;
        } else if (wireSeconds > io.reticulum.constant.LinkConstant.RTT_SECONDS_CEIL) {
            fromWire = (long) wireSeconds;
        } else {
            long asSeconds = Math.round(wireSeconds * 1000.0);
            long asMillis = Math.round(wireSeconds);
            if (Math.abs(asMillis - measuredRtt) <= Math.abs(asSeconds - measuredRtt)) {
                fromWire = asMillis;
            } else {
                fromWire = asSeconds;
            }
        }
        return Math.min(Math.max(measuredRtt, fromWire), io.reticulum.constant.LinkConstant.RTT_MAX_MS);
    }

    public synchronized void rttPacket(Packet packet) {
        try {
            var measuredRtt = Duration.between(requestTime, Instant.now()).toMillis();
            var rrt = measuredRtt;
            var plainText = decrypt(packet.getData());
            if (nonNull(plainText)) {
                try (var unpacker = MessagePack.newDefaultUnpacker(plainText)) {
                    rtt = guardRttMillis(unpacker.unpackFloat(), measuredRtt);
                }

                this.status = ACTIVE;
                activatedAt = Instant.now();

                if (rtt > 0 && establishmentCost.get() > 0) {
                    establishmentRate = establishmentCost.get() / rtt;
                }

                try {
                    if (nonNull(owner.getCallbacks().getLinkEstablished())) {
                        owner.getCallbacks().getLinkEstablished().accept(this);
                    }
                } catch (Exception e) {
                    log.error("Error occurred in external link establishment callback", e);
                }
            }
        } catch (Exception e) {
            this.teardown();
        }
    }

    /**
     * You can enable physical layer statistics on a per-link basis. If this is enabled,
     * and the link is running over an interface that supports reporting physical layer
     * statistics, you will be able to retrieve stats such as *RSSI*, *SNR* and physical
     * Link Quality for the link.
     *
     * @param track Whether or not to keep track of physical layer statistics. Value must be true or false
     */
    public synchronized void trackPhyStats(boolean track) {
        trackPhyStats = track;
    }

    /**
     * @return The data transfer rate at which the link establishment procedure ocurred, in bits per second.
     */
    public long getEstablishmentRate() {
        return establishmentRate * 8;
    }

    private byte[] getSalt() {
        return linkId;
    }

    private byte[] getContext() {
        return null;
    }

    /**
     * @return The time in milliseconds since this link was established, or 0 if not yet activated.
     */
    public long getAge() {
        if (nonNull(this.activatedAt)) {
            return Duration.between(this.activatedAt, Instant.now()).toMillis();
        } else {
            return 0;
        }
    }

    /**
     * @return The time in milliseconds since last inbound packet on the link. Includes keepalive packets.
     */
    public long noInboundFor() {
        Instant reference = lastInbound;
        if (nonNull(activatedAt) && activatedAt.isAfter(lastInbound)) {
            reference = activatedAt;
        }
        return Duration.between(reference, Instant.now()).toMillis();
    }

    /**
     * @return The time in milliseconds since last outbound packet on the link. Includes keepalive packets.
     */
    public long noOutboundFor() {
        return Duration.between(lastOutbound, Instant.now()).toMillis();
    }

    /**
     * @return The time in milliseconds since payload data traversed the link. Excludes keepalive packets.
     */
    public long noDataFor() {
        return Duration.between(lastData, Instant.now()).toMillis();
    }

    /**
     * @return The time in milliseconds since any activity on the link. Includes keepalive packets.
     */
    public long inactiveFor() {
        return Math.min(noInboundFor(), noOutboundFor());
    }

    /**
     * @return The identity of the remote peer if it has identified itself, otherwise null.
     */
    public Identity getRemoteIdentity() {
        return remoteIdentity;
    }

    /**
     * @return The physical layer RSSI if available and phy stats tracking is enabled, otherwise null.
     */
    public Integer getRssi() {
        return trackPhyStats ? rssi : null;
    }

    /**
     * @return The physical layer SNR if available and phy stats tracking is enabled, otherwise null.
     */
    public Integer getSnr() {
        return trackPhyStats ? snr : null;
    }

    /**
     * @return The physical layer link quality if available and phy stats tracking is enabled, otherwise null.
     */
    public Integer getQ() {
        return trackPhyStats ? q : null;
    }

    private synchronized void hadOutbound() {
        hadOutbound(false);
    }

    private synchronized void hadOutbound(boolean keepalive) {
        this.lastOutbound = Instant.now();
        // Python mirrors this: only non-keepalive outbound traffic advances the
        // payload timer (RNS/Link.py had_outbound). Keepalive packets must not make
        // noDataFor() report "data seen", otherwise an idle link exchanging only
        // keepalives masks the absence of payload data.
        if (!keepalive) {
            this.lastData = this.lastOutbound;
        }
    }

    /**
     * Closes the link and purges encryption keys. New keys will
     * be used if a new link to the same destination is established.
     */
    public synchronized void teardown() {
        if (status != PENDING && status != CLOSED) {
            var teardownPacket = new Packet(this, this.linkId, LINKCLOSE);
            teardownPacket.send();
            this.hadOutbound();
        }
        this.status = CLOSED;
        if (this.initiator) {
            this.teardownReason = INITIATOR_CLOSED;
        } else {
            this.teardownReason = DESTINATION_CLOSED;
        }
        linkClosed();
    }

    /**
     * Closes the link locally because the interface it is attached to has gone away for good
     * (e.g. a spawned Backbone/TCP connection from a peer that restarted). No LINKCLOSE packet
     * is sent, as there is no interface left to carry it. Without this the link stays ACTIVE
     * until {@code STALE_TIME} (12 min) and every write to it fails or stalls.
     */
    public synchronized void interfaceLost() {
        if (status == CLOSED) {
            return;
        }
        this.status = CLOSED;
        this.teardownReason = TIMEOUT;
        linkClosed();
    }

    private synchronized void teardownPacket(@NonNull Packet packet) {
        try {
            var plainText = decrypt(packet.getData());
            if (Arrays.equals(plainText, linkId)) {
                this.status = CLOSED;
                if (initiator) {
                    teardownReason = DESTINATION_CLOSED;
                } else {
                    teardownReason = INITIATOR_CLOSED;
                }
                updatePhyStats(packet);
                linkClosed();
            }
        } catch (Exception ignore) { }
    }

    private void updatePhyStats(Packet packet) {
        if (trackPhyStats) {
            if (nonNull(packet.getRssi())) {
                rssi = packet.getRssi();
            }
            if (nonNull(packet.getSnr())) {
                snr = packet.getSnr();
            }
            if (nonNull(packet.getQ())) {
                q = packet.getQ();
            }
        }
    }

    private synchronized void linkClosed() {
        try {
            incomingResources.forEach(Resource::cancel);
            outgoingResources.forEach(Resource::cancel);
        } catch (NoClassDefFoundError e) {
            log.error("Link.linkClosed(): Error cancelling resources");
        }

        if (nonNull(channel)) {
            channel.shutdown();
        }

        prv = null;
        pub = null;
        pubBytes = null;
        sharedKey = null;
        derivedKey = null;

        if (nonNull(destination) && destination.getDirection() == IN) {
            destination.getLinks().remove(this);
        }

        if (nonNull(callbacks.getLinkClosed())) {
            try {
                callbacks.getLinkClosed().accept(this);
            } catch (Exception e) {
                log.error("Error while executing link closed callback from {}", this, e);
            }
        }
    }

    public void startWatchdog() {
        // Watchdog must be a daemon thread: a Link whose watchdog is non-daemon keeps the
        // whole JVM alive after shutdown (thousands leaked in Qortal test-14), preventing a
        // clean stop and holding network ports until the OS reaps the process on reboot.
        var watchdogThread = defaultThreadFactory().newThread(watchdogJob());
        watchdogThread.setDaemon(true);
        watchdogThread.setName("RNS-LinkWatchdog");
        watchdogThread.start();
    }

    private Runnable watchdogJob() {
        return () -> {
            var sleepTime = 0L;
            var nextCheck = Instant.now();
            while (status != CLOSED) {
                while (watchdogLock.isLocked()) {
                    try {
                        Thread.sleep(Math.max(rtt, 25));
                    } catch (InterruptedException e) {
                        throw new RuntimeException(e);
                    }
                }

                //var sleepTime = 0L;
                //var nextCheck = Instant.now();
                if (this.status != CLOSED) {
                    // Link was initiated, but no response from destination yet
                    switch (this.status) {
                        case PENDING:
                            // establishmentTimeout is in milliseconds - see its declaration.
                            nextCheck = this.requestTime.plusMillis(this.establishmentTimeout);
                            sleepTime = Duration.between(Instant.now(), nextCheck).toMillis();
                            if (Instant.now().compareTo(nextCheck) >= 0) {
                                log.info("Link establishment timed out");
                                status = CLOSED;
                                teardownReason = TIMEOUT;
                                linkClosed();
                                sleepTime = 1;
                            }
                            break;
                        case HANDSHAKE:
                            // establishmentTimeout is in milliseconds - see its declaration.
                            nextCheck = this.requestTime.plusMillis(this.establishmentTimeout);
                            sleepTime = Duration.between(Instant.now(), nextCheck).toMillis();
                            if (Instant.now().compareTo(nextCheck) >= 0) {
                                if (initiator) {
                                    log.debug("Timeout waiting for link request proof");
                                } else {
                                    log.debug("Timeout waiting for RTT packet from link initiator");
                                }
                                status = CLOSED;
                                teardownReason = TIMEOUT;
                                linkClosed();
                                sleepTime = 1;
                            }
                            break;
                        case ACTIVE:
                            Instant time;
                            log.info("activatedAt: {}, lastInbound: {}, lastProof: {}", this.activatedAt, this.lastInbound, this.lastProof);
                            // Use the MORE RECENT of activatedAt / lastInbound as the staleness
                            // reference. Previously this took the older one (compareTo < 0), which
                            // pinned `time` to activatedAt for the whole life of any healthy link
                            // (lastInbound advances past activatedAt as soon as traffic/keepalive
                            // flows). That made every ACTIVE link go STALE at activatedAt + STALE_TIME
                            // (~12 min) regardless of ongoing keepalive/data. Taking the max means a
                            // link only goes stale after STALE_TIME with genuinely no inbound.
                            if (nonNull(this.activatedAt) && this.activatedAt.compareTo(this.lastInbound) > 0) {
                                time = this.activatedAt;
                            } else {
                                time = this.lastInbound;
                            }

                            var now = Instant.now();
                            if (now.compareTo(time.plusSeconds(this.keepalive)) >= 0) {
                                if (initiator) {
                                    sendKeepalive();
                                }

                                if (now.compareTo(time.plusSeconds(staleTime)) >= 0) {
                                    sleepTime = Duration.ofSeconds(STALE_GRACE).plusMillis(this.rtt * this.keepaliveTimeoutFactor).toMillis();
                                    status = STALE;
                                } else {
                                    sleepTime = Duration.ofSeconds(keepalive).toMillis();
                                }
                            } else {
                                sleepTime = Duration.between(now, time.plusSeconds(keepalive)).toMillis();
                            }
                            log.info("link status: {}", this.status);
                            break;
                        case STALE:
                            // Python: sends LINKCLOSE before transitioning to CLOSED
                            try {
                                var teardownPacket = new Packet(this, this.linkId, LINKCLOSE);
                                teardownPacket.send();
                            } catch (RuntimeException e) {
                                // The watchdog must not die here: whatever the send did, the link is
                                // timed out — leave STALE (below) only after the CLOSED transition,
                                // otherwise Channel.shutdown() never runs and the link hangs forever.
                                log.error("Watchdog: teardown packet send failed for {}; forcing CLOSED", this, e);
                            }
                            this.hadOutbound();
                            sleepTime = 1;
                            status = CLOSED;
                            teardownReason = TIMEOUT;
                            linkClosed();
                            break;
                        case CLOSED:
                            break;
                    }

                    if (sleepTime == 0) {
                        sleepTime = 1;
                    } else if (sleepTime < 0) {
                        log.error("Timing error! Tearing down link {}  now.", this);
                        teardown();
                        sleepTime = 100;
                    }

                    try {
                        Thread.sleep(sleepTime);
                    } catch (InterruptedException e) {
                        throw new RuntimeException(e);
                    }
                }
            }
        };
    }

    /**
     * @return true if a request of this packed size is within the destination's
     *         configured limit, or if no limit is set
     */
    private boolean requestSizeAccepted(final int packedRequestSize) {
        var maxRequestSize = destination.getMaxRequestSize();

        return isNull(maxRequestSize) || packedRequestSize <= maxRequestSize;
    }

    private void sendKeepalive() {
        var keepalivePacket = new Packet(this, new byte[]{(byte) 0xFF}, PacketContextType.KEEPALIVE);
        keepalivePacket.send();
        this.hadOutbound(true);
    }

    private void handleRequest(byte[] requestId, @NonNull UnpackedRequest uppackedRequest) throws IOException {
        if (status == ACTIVE) {
            var requestedAt = uppackedRequest.getTime();
            var pathHash = uppackedRequest.getRequestPathHash();
            var requestData = uppackedRequest.getData();

            var pathHashHex = Hex.encodeHexString(pathHash);
            if (destination.getRequestHandlers().containsKey(pathHashHex)) {
                var requestHandler = destination.getRequestHandlers().get(pathHashHex);
                var path = requestHandler.getPath();
                var responseGenerator = requestHandler.getResponseGenerator();
                var allow = requestHandler.getAllow();
                var allowedList = requestHandler.getAllowedList();

                var allowed = false;
                if (allow != ALLOW_NONE) {
                    if (allow == ALLOW_LIST) {
                        if (nonNull(remoteIdentity) && allowedList.stream().anyMatch(a -> Arrays.equals(remoteIdentity.getHash(), a))) {
                            allowed = true;
                        }
                    } else if (allow == ALLOW_ALL) {
                        allowed = true;
                    }
                }

                if (allowed) {
                    log.debug("Handling request {}  for: {}", Hex.encodeHexString(requestId), path);
                    var autoCompress = requestHandler.isAutoCompress();
                    var request = new Request(path, requestData, requestId, linkId, remoteIdentity, requestedAt);

                    // Off the interface I/O thread: see RequestHandlerExecutor
                    RequestHandlerExecutor.submit(() -> {
                        var response = responseGenerator.generate(request);
                        if (nonNull(response)) {
                            sendResponse(requestId, response, autoCompress);
                        }
                    });
                } else {
                    var identityString = Optional.ofNullable(getRemoteIdentity())
                            .map(Identity::toString)
                            .orElse("<Unknown>");
                    log.debug("Request {}  from {} not allowed for: {}", Hex.encodeHexString(requestId), identityString, path);
                }
            }
        }
    }

    /**
     * Sends a request handler's response: a file as a resource carrying its
     * metadata, otherwise {@code [request_id, response]} as a packet or, when
     * oversized, a resource (RNS/Link.py:836-851). Skipped if the link closed
     * while the handler ran.
     */
    @SneakyThrows
    private void sendResponse(byte[] requestId, Response response, boolean autoCompress) {
        if (status != ACTIVE) {
            log.debug("Link closed before the response to {} was ready, not sending it", Hex.encodeHexString(requestId));
            return;
        }

        if (response.isFileResponse()) {
            // A file response streams as a resource, with any metadata
            // riding along inside it (RNS/Link.py:846).
            new Resource(response.getFile(), this, response.getMetadata(), null, 1, null,
                    requestId, true, null, autoCompress, null, true);
        } else {
            try (var packer = MessagePack.newDefaultBufferPacker()) {
                packer.packValue(new PackedResponse(requestId, response.getData()).toValue());
                var packedResponse = packer.toByteArray();

                if (packedResponse.length <= this.mdu) {
                    new Packet(this, packedResponse, DATA, RESPONSE).send();
                } else {
                    new Resource(packedResponse, this, null, null, null, requestId, true, null,
                            autoCompress, null, true);
                }
            }
        }
    }

    private void handleResponse(byte[] requestId, byte[] responseData, int responseSize, int responseTransferSize) {
        handleResponse(requestId, responseData, responseSize, responseTransferSize, null, false, false);
    }

    /**
     * Delivers a response to its pending request.
     *
     * @param metadata     metadata from a file response, or null
     * @param updateSizes  whether to record the response and transfer sizes
     * @param checkSize    whether to enforce the requester's max response size
     */
    private void handleResponse(
            byte[] requestId,
            byte[] responseData,
            int responseSize,
            int responseTransferSize,
            Object metadata,
            boolean updateSizes,
            boolean checkSize
    ) {
        if (status == ACTIVE) {
            pendingRequests.stream()
                    .filter(pendingRequest -> Arrays.equals(pendingRequest.getRequestId(), requestId))
                    .findFirst()
                    .flatMap(
                            pendingRequest -> {
                                try {
                                    var maxResponseSize = pendingRequest.getMaxResponseSize();
                                    var sizeOk = isFalse(checkSize) || isNull(maxResponseSize)
                                            || responseSize <= maxResponseSize;

                                    if (updateSizes) {
                                        pendingRequest.setResponseSize(responseSize);
                                        pendingRequest.setResponseTransferSize(
                                                pendingRequest.getResponseTransferSize() + responseTransferSize);
                                    } else {
                                        pendingRequest.setResponseSize(responseSize);
                                        pendingRequest.setResponseTransferSize(responseTransferSize);
                                    }

                                    if (sizeOk) {
                                        pendingRequest.responseReceived(responseData, metadata);
                                    } else {
                                        log.debug("Rejected response with excessive size {} on {}", responseSize, this);
                                        pendingRequest.responseRejected();
                                    }
                                } catch (Exception e) {
                                    log.error("Error occurred while handling response.", e);
                                }

                                return Optional.of(pendingRequest);
                            }
                    ).ifPresent(pendingRequests::remove);
        }
    }

    @SneakyThrows
    private void requestResourceConcluded(@NonNull final Resource resource) {
        if (resource.getStatus() == ResourceStatus.COMPLETE) {
            var packedRequest = resource.getData();
            try (var unpacker = MessagePack.newDefaultUnpacker(packedRequest)) {
                var unpackedRequestValue = unpacker.unpackValue().asArrayValue();
                var requestId = IdentityUtils.truncatedHash(packedRequest);
                handleRequest(requestId, UnpackedRequest.fromValue(unpackedRequestValue));
            }
        } else {
            log.debug("Incoming request resource failed with status: {}", resource.getStatus());
        }
    }

    @SneakyThrows
    private void responseResourceConcluded(@NonNull Resource resource) {
        if (resource.getStatus() == ResourceStatus.COMPLETE) {
            // A response resource carrying metadata is a file response: hand the
            // payload over as-is rather than unpacking a [request_id, response]
            // structure that is not there (RNS/Link.py:899-903).
            if (resource.isHasMetadata()) {
                handleResponse(resource.getRequestId(), resource.getData(), resource.getTotalSize(),
                        resource.getSize(), resource.getUnpackedMetadata(), true, true);

                return;
            }

            try (var unpacker = MessagePack.newDefaultUnpacker(resource.getData())) {
                var unpackedResponseValue = unpacker.unpackValue().asArrayValue();
                var unpackedResponse = UnpackedResponse.fromValue(unpackedResponseValue);
                handleResponse(unpackedResponse.getRequestId(), unpackedResponse.getResponseData(),
                        resource.getTotalSize(), resource.getSize(), null, true, true);
            }
        } else {
            log.debug("Incoming response resource failed with status: {}", resource.getStatus());
            pendingRequests.stream()
                    .filter(pendingRequest -> Arrays.equals(pendingRequest.getRequestId(), resource.getRequestId()))
                    .findFirst()
                    .ifPresent(pendingRequest -> pendingRequest.requestTimedOut(null));
        }
    }

    /**
     * @return {@link Channel} for this link.
     */
    public synchronized Channel getChannel() {
        if (isNull(channel)) {
            channel = new Channel(new LinkChannelOutlet(this));
        }

        return channel;
    }

    @SneakyThrows
    public synchronized void receive(Packet packet) {
        watchdogLock.lock();
        try {
        if (status != CLOSED
                && isFalse(
                initiator && packet.getContext() == PacketContextType.KEEPALIVE
                        && Arrays.equals(packet.getData(), new byte[]{(byte) 0xFF}
                )
        )
        ) {
            if (isFalse(packet.getReceivingInterface().equals(attachedInterface))) {
                log.error("Link-associated packet received on unexpected interface! Someone might be trying to manipulate your communication!");
            } else {
                // Receiving a link packet is INBOUND activity — refresh lastInbound, not
                // lastOutbound (which hadOutbound() already maintains on every send). This was a
                // typo: lastInbound was therefore never advanced past link-init (line ~202), so the
                // watchdog's keepalive/staleness logic and getLastInbound() were both blind to
                // actual traffic. Mirrors Python RNS Link.receive() (self.last_inbound = now).
                lastInbound = Instant.now();
                // The payload timer tracks the last time non-keepalive data was seen on the
                // link. Python only advances last_data when packet.context != KEEPALIVE
                // (RNS/Link.py receive); keepalive packets must not reset it, so an idle
                // link exchanging only keepalives keeps reporting a growing noDataFor().
                if (packet.getContext() != PacketContextType.KEEPALIVE) {
                    lastData = Instant.now();
                }
                rx = rx.add(ONE);
                rxBytes = rxBytes.add(BigInteger.valueOf(packet.getData().length));
                if (status == STALE) {
                    status = ACTIVE;
                }

                if (packet.getPacketType() == DATA) {
                    var shouldQuery = false;
                    if (packet.getContext() == PacketContextType.NONE) {
                        var plainText = decrypt(packet.getData());
                        if (nonNull(plainText)) {
                            if (nonNull(callbacks.getPacket())) {
                                runAsync(() -> callbacks.getPacket().accept(plainText, packet));
                            }
                            if (destination.getProofStrategy() == PROVE_ALL) {
                                packet.prove(null);
                                shouldQuery = true;
                            } else if (destination.getProofStrategy() == PROVE_APP) {
                                if (nonNull(destination.getCallbacks().getProofRequested())) {
                                    try {
                                        if (destination.getCallbacks().getProofRequested().apply(packet)) {
                                            packet.prove(null);
                                            shouldQuery = true;
                                        }
                                    } catch (Exception e) {
                                        log.error("Error while executing proof request callback from {}.", this, e);
                                    }
                                }
                            }
                            updatePhyStats(packet);
                        }
                    } else if (packet.getContext() == LINKIDENTIFY) {
                        var plaintext = decrypt(packet.getData());
                        if (nonNull(plaintext)) {
                            // SIGLENGTH is in BITS; the payload is pubkey (KEYSIZE/8 bytes) + signature
                            // (SIGLENGTH/8 bytes). The guard must compare byte lengths — previously it
                            // used SIGLENGTH (bits), so it required KEYSIZE/8 + 512 = 576 bytes while the
                            // real payload is KEYSIZE/8 + SIGLENGTH/8 = 128 bytes, silently dropping every
                            // LINKIDENTIFY packet (remoteIdentity never set, remoteIdentified never fired).
                            // Now matches the SIGLENGTH/8 already used for the signature subarray below.
                            if (isFalse(initiator) && getLength(plaintext) == KEYSIZE / 8 + SIGLENGTH / 8) {
                                var publicKey = subarray(plaintext, 0, KEYSIZE / 8);
                                var signedData = concatArrays(linkId, publicKey);
                                var signature = subarray(plaintext, KEYSIZE / 8, KEYSIZE / 8 + SIGLENGTH / 8);
                                var identity = new Identity(false);
                                identity.loadPublicKey(publicKey);

                                if (identity.validate(signature, signedData)) {
                                    remoteIdentity = identity;
                                    if (nonNull(callbacks.remoteIdentified)) {
                                        try {
                                            callbacks.getRemoteIdentified().accept(this, remoteIdentity);
                                        } catch (Exception e) {
                                            log.error("Error while executing remote identified callback from {}.", this, e);
                                        }
                                    }
                                    updatePhyStats(packet);
                                }
                            }
                        }
                    } else if (packet.getContext() == REQUEST) {
                        try {
                            var requestId = packet.getTruncatedHash();
                            var packetRequest = decrypt(packet.getData());
                            if (nonNull(packetRequest)) {
                                if (requestSizeAccepted(packetRequest.length)) {
                                    try (var unpacker = MessagePack.newDefaultUnpacker(packetRequest)) {
                                        var unpackedRequestValue = unpacker.unpackValue().asArrayValue();
                                        handleRequest(requestId, UnpackedRequest.fromValue(unpackedRequestValue));
                                    }
                                } else {
                                    log.debug("Ignored request with excessive size {} on {}",
                                            packetRequest.length, destination);
                                }
                                updatePhyStats(packet);
                            }
                        } catch (Exception e) {
                            log.error("Error occurred while handling request", e);
                        }
                    } else if (packet.getContext() == RESPONSE) {
                        try {
                            var packedResponse = decrypt(packet.getData());
                            if (nonNull(packedResponse)) {
                                try (
                                        var unpacker = MessagePack.newDefaultUnpacker(packedResponse);
                                        var packer = MessagePack.newDefaultBufferPacker();
                                ) {
                                    var unpackedResponseValue = unpacker.unpackValue().asArrayValue();
                                    var unpackedResponse = UnpackedResponse.fromValue(unpackedResponseValue);
                                    packer.packValue(ValueFactory.newBinary(unpackedResponse.getResponseData()));
                                    var transferSize = getLength(packer.toByteArray()) - 2;
                                    handleResponse(
                                            unpackedResponse.getRequestId(),
                                            unpackedResponse.getResponseData(),
                                            transferSize,
                                            transferSize
                                    );
                                }
                                updatePhyStats(packet);
                            }
                        } catch (Exception e) {
                            log.error("Error occurred while handling response.", e);
                        }
                    } else if (packet.getContext() == LRRTT) {
                        if (isFalse(initiator)) {
                            rttPacket(packet);
                            updatePhyStats(packet);
                        }
                    } else if (packet.getContext() == LINKCLOSE) {
                        teardownPacket(packet);
                        updatePhyStats(packet);
                    } else if (packet.getContext() == RESOURCE_ADV) {
                        packet.setPlaintext(decrypt(packet.getData()));
                        if (nonNull(packet.getPlaintext())) {
                            updatePhyStats(packet);

                            if (ResourceAdvertisement.isRequest(packet)) {
                                if (requestSizeAccepted(ResourceAdvertisement.readSize(packet))) {
                                    Resource.accept(packet, this::requestResourceConcluded);
                                } else {
                                    Resource.reject(packet);
                                    log.debug("Rejected request with excessive size {} on {}",
                                            ResourceAdvertisement.readSize(packet), this);
                                }
                            } else if (ResourceAdvertisement.isResponse(packet)) {
                                var requestId = ResourceAdvertisement.readRequestId(packet);
                                for (RequestReceipt pendingRequest : pendingRequests) {
                                    if (Arrays.equals(pendingRequest.getRequestId(), requestId)) {
                                        // Refuse an oversized response before transferring it
                                        var maxResponseSize = pendingRequest.getMaxResponseSize();
                                        if (nonNull(maxResponseSize)
                                                && ResourceAdvertisement.readSize(packet) > maxResponseSize) {
                                            Resource.reject(packet);
                                            pendingRequest.responseRejected();
                                            log.debug("Rejected response with excessive size {} on {}",
                                                    ResourceAdvertisement.readSize(packet), this);

                                            continue;
                                        }

                                        var responseResource = Resource.accept(packet, this::responseResourceConcluded, pendingRequest::responseResourceProgress, requestId);
                                        pendingRequest.setResponseSize(ResourceAdvertisement.readSize(packet));
                                        pendingRequest.setResponseTransferSize(ResourceAdvertisement.readTransferSize(packet));
                                        pendingRequest.setStartedAt(Instant.now());
                                        if (responseResource != null) {
                                            pendingRequest.responseResourceProgress(responseResource);
                                        }
                                    }
                                }
                            } else if (resourceStrategy == ACCEPT_NONE) {
                                // pass
                            } else if (resourceStrategy == ACCEPT_APP) {
                                if (nonNull(callbacks.getResource())) {
                                    try {
                                        var resourceAdvertisement = ResourceAdvertisement.unpack(packet.getPlaintext());
                                        resourceAdvertisement.setLink(this);
                                        if (callbacks.getResource().apply(resourceAdvertisement)) {
                                            Resource.accept(packet, callbacks.getResourceConcluded());
                                        }
                                    } catch (Exception e) {
                                        log.error("Error while executing resource accept callback from {}.", this, e);
                                    }
                                }
                            } else if (resourceStrategy == ACCEPT_ALL) {
                                Resource.accept(packet, callbacks.getResourceConcluded());
                            }
                        }
                    } else if (packet.getContext() == RESOURCE_REQ) {
                        var plaintext = decrypt(packet.getData());
                        if (nonNull(plaintext)) {
                            updatePhyStats(packet);
                            byte[] resourceHash;
                            if (nonNull(plaintext) && new String(plaintext).codePointAt(0) == HASHMAP_IS_EXHAUSTED) {
                                resourceHash = subarray(plaintext, 1 + MAPHASH_LEN, HASHLENGTH / 8 + 1 + MAPHASH_LEN);
                            } else {
                                resourceHash = subarray(plaintext, 1, HASHLENGTH / 8 + 1);
                            }

                            for (Resource resource : outgoingResources) {
                                if (Arrays.equals(resource.getHash(), resourceHash)) {
                                    // We need to check that this request has not been
                                    // received before in order to avoid sequencing errors.
                                    if (resource.getReqHashlist().stream().noneMatch(reqHash -> Arrays.equals(reqHash, packet.getPacketHash()))) {
                                        resource.getReqHashlist().add(packet.getPacketHash());
                                        resource.request(plaintext);
                                    }
                                }
                            }
                        }
                    } else if (packet.getContext() == RESOURCE_HMU) {
                        var plaintext = decrypt(packet.getData());
                        if (nonNull(plaintext)) {
                            updatePhyStats(packet);
                            var resourceHash = subarray(plaintext, 0, HASHLENGTH / 8);
                            for (Resource resource : incomingResources) {
                                if (Arrays.equals(resourceHash, resource.getHash())) {
                                    resource.hashmapUpdatePacket(plaintext);
                                }
                            }
                        }
                    } else if (packet.getContext() == RESOURCE_ICL) {
                        var plaintext = decrypt(packet.getData());
                        if (nonNull(plaintext)) {
                            updatePhyStats(packet);
                            var resourceHash = subarray(plaintext, 0, HASHLENGTH / 8);
                            for (Resource resource : incomingResources) {
                                if (Arrays.equals(resourceHash, resource.getHash())) {
                                    resource.cancel();
                                }
                            }
                        }
                    } else if (packet.getContext() == PacketContextType.RESOURCE_RCL) {
                        // Receiver cancelled the resource — reject outgoing resource
                        var plaintext = decrypt(packet.getData());
                        if (nonNull(plaintext)) {
                            updatePhyStats(packet);
                            var resourceHash = subarray(plaintext, 0, HASHLENGTH / 8);
                            for (Resource resource : outgoingResources) {
                                if (Arrays.equals(resourceHash, resource.getHash())) {
                                    resource._rejected();
                                }
                            }
                        }
                    } else if (packet.getContext() == PacketContextType.KEEPALIVE) {
                        // Python: responder sends 0xFE in reply to initiator's 0xFF
                        if (isFalse(initiator) && Arrays.equals(packet.getData(), new byte[] {(byte) 0xFF})) {
                            var keepalivePacket = new Packet(this, new byte[] {(byte) 0xFE}, PacketContextType.KEEPALIVE);
                            keepalivePacket.send();
                            this.hadOutbound(true);
                        }
                    }
                    // TODO: find the most efficient way to allow multiple
                    // transfers at the same time, sending resource hash on
                    // each packet is a huge overhead. Probably some kind
                    // of hash -> sequence map
                    else if (packet.getContext() == RESOURCE) {
                        for (Resource resource : incomingResources) {
                            resource.receivePart(packet);
                            updatePhyStats(packet);
                        }
                    } else if (packet.getContext() == CHANNEL) {
                        if (isNull(channel)) {
                            log.debug("Channel data received without open channel.");
                        } else {
                            packet.prove(null);
                            var plaintext = decrypt(packet.getData());
                            //log.info("link - channel packet plaintext[8,9]: {}, {}", plaintext[8], plaintext[9]);
                            //if (plaintext[8] != 0) { // hack to avoid empty message callback
                            if (nonNull(plaintext)) {
                                updatePhyStats(packet);
                                channel.receive(plaintext);
                            }
                        }
                    }
                } else if (packet.getPacketType() == PROOF) {
                    if (packet.getContext() == RESOURCE_PRF) {
                        var resourceHash = subarray(packet.getData(), 0, HASHLENGTH / 8);
                        for (Resource resource : outgoingResources) {
                            if (Arrays.equals(resource.getHash(), resourceHash)) {
                                resource.validateProof(packet.getData());
                                updatePhyStats(packet);
                            }
                        }
                    }
                }
            }
        }
        } finally {
            // Always release: if any packet-processing step above throws (e.g. the known
            // PacketReceipt/validateProof ClassCastException), an unreleased watchdogLock
            // would trap this Link's watchdog in its isLocked() spin loop forever, so it
            // could never observe status==CLOSED and would leak as a live thread.
            watchdogLock.unlock();
        }
    }

    public byte[] encrypt(@NonNull final byte[] plaintext) {
        try {
            if (isNull(token)) {
                try {
                    token = new Token(derivedKey);
                } catch (Exception e) {
                    log.error("Could not instantiate token while performing encryption on link {}.", this, e);
                    throw e;
                }
            }

            return token.encrypt(plaintext);
        } catch (Exception e) {
            log.error("Encryption on link {} failed.", this, e);
            throw new RuntimeException(e);
        }
    }

    public byte[] decrypt(byte[] data) {
        try {
            if (isNull(token)) {
                token = new Token(derivedKey);
            }

            return token.decrypt(data);

        } catch (Exception e) {
            // Message only, no stack trace. This fires once per packet on any link
            // whose peer derived a different key — an old peer that still uses
            // AES-128 produces one per packet for the life of the link — and the
            // trace is the same 30-odd Netty frames every time. The reference logs
            // a single line here too (RNS/Link.py decrypt).
            log.error("Decryption failed on link {}. The contained exception was: {}", this, e.toString());
        }

        return null;
    }

    public byte[] sign(byte[] message) {
        var signer = new Ed25519Signer();
        signer.init(true, sigPrv);
        signer.update(message, 0, message.length);

        return signer.generateSignature();
    }

    public boolean validate(byte[] signature, byte[] message) {
        try {
            var verifier = new Ed25519Signer();
            verifier.init(false, peerSigPub);
            verifier.update(message, 0, message.length);

            return verifier.verifySignature(signature);
        } catch (Exception e) {
            return false;
        }
    }

    public void setLinkEstablishedCallback(Consumer<Link> establishedCallback) {
        callbacks.setLinkEstablished(establishedCallback);
    }

    /**
     * Registers a function to be called when a link has been torn down.
     *
     * @param closedCallback function callback. Argument passed as parameter.
     */
    public void setLinkClosedCallback(Consumer<Link> closedCallback) {
        callbacks.setLinkClosed(closedCallback);
    }

    /**
     * Registers a function to be called when a packet has been received over this link.
     *
     * @param callback function callbakc; arguments are raw bytes and {@link Packet}
     */
    public void setPacketCallback(BiConsumer<byte[], Packet> callback) {
        callbacks.setPacket(callback);
    }

    /**
     * Registers a function to be called when a resource has been advertised over this link. If the function returns
     * <strong>true</strong> the resource will be accepted. If it returns <strong>false</strong> it will be ignored.
     *
     * @param callback resource callback
     */
    public void setResourceCallback(Function<ResourceAdvertisement, Boolean> callback) {
        callbacks.setResource(callback);
    }

    /**
     * Registers a function to be called when a resource has begun transferring over this link.
     *
     * @param callback function arguments includenig instance of class implementing interface {@link Resource}
     */
    public void setResourceStartedCallback(Consumer<Resource> callback) {
        callbacks.setResourceStarted(callback);
    }

    /**
     * Registers a function to be called when a resource has concluded transferring over this link.
     *
     * @param callback resource callback
     */
    public void setResourceConcludedCallback(Consumer<Resource> callback) {
        callbacks.setResourceConcluded(callback);
    }

    /**
     * Registers a function to be called when an initiating peer has identified over this link.
     *
     * @param callback remote identification calback
     */
    public void setRemoteIdentifiedCallback(BiConsumer<Link, Identity> callback) {
        callbacks.setRemoteIdentified(callback);
    }

    public void resourceConcluded(Resource resource) {
        incomingResources.remove(resource);
        outgoingResources.remove(resource);
    }

    public void registerOutgoingResource(@NonNull Resource resource) {
        outgoingResources.add(resource);
    }

    public void registerIncomingResource(@NonNull Resource resource) {
        incomingResources.add(resource);
    }

    public boolean hasIncomingResource(@NonNull Resource resource) {
        return incomingResources.contains(resource);
    }

    public void cancelOutgoingResource(@NonNull Resource resource) {
        if (isFalse(outgoingResources.remove(resource))) {
            log.error("Attempt to cancel a non-existing outgoing resource");
        }
    }

    public void cancelIncomingResource(@NonNull Resource resource) {
        if (isFalse(incomingResources.remove(resource))) {
            log.error("Attempt to cancel a non-existing incoming resource");
        }
    }

    public boolean readyForNewResource() {
        return outgoingResources.isEmpty();
    }

    public void addEstablishmentCost(int length) {
        establishmentCost.getAndAdd(length);
    }
}
