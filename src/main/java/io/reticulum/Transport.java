package io.reticulum;

import io.reticulum.constant.ReticulumConstant;
import io.reticulum.constant.TransportConstant;
import io.reticulum.cryptography.Stamp;
import io.reticulum.destination.Destination;
import io.reticulum.identity.Identity;
import io.reticulum.interfaces.ConnectionInterface;
import io.reticulum.interfaces.InterfaceMode;
import io.reticulum.link.Link;
import io.reticulum.link.LinkStatus;
import io.reticulum.packet.Packet;
import io.reticulum.packet.PacketReceipt;
import io.reticulum.packet.PacketReceiptStatus;
import io.reticulum.packet.PacketType;
import io.reticulum.packet.data.DataPacket;
import io.reticulum.packet.data.DataPacketConverter;
import io.reticulum.storage.Storage;
import io.reticulum.storage.entity.DestinationTable;
import io.reticulum.storage.entity.HopEntity;
import io.reticulum.storage.entity.PacketCache;
import io.reticulum.storage.entity.TunnelEntity;
import io.reticulum.transport.AnnounceEntry;
import io.reticulum.transport.AnnounceHandler;
import io.reticulum.transport.AnnounceQueueEntry;
import io.reticulum.transport.Hops;
import io.reticulum.transport.LinkEntry;
import io.reticulum.transport.PathRequestEntry;
import io.reticulum.transport.RateEntry;
import com.fasterxml.jackson.core.type.TypeReference;
import io.reticulum.interfaces.discovery.InterfaceAnnouncer;
import io.reticulum.transport.BlackholeEntry;
import org.msgpack.jackson.dataformat.MessagePackMapper;
import io.reticulum.transport.ReversEntry;
import io.reticulum.transport.TransportState;
import io.reticulum.transport.Tunnel;
import io.reticulum.utils.IdentityUtils;
import io.reticulum.utils.Scheduler;
import lombok.Getter;
import lombok.NonNull;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.collections4.MapUtils;
import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;

import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.Map;
import java.util.Set;
import java.util.Objects;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

import static io.reticulum.constant.IdentityConstant.EXTPAYLOADMARKER;
import static io.reticulum.constant.IdentityConstant.HASHLENGTH;
import static io.reticulum.constant.IdentityConstant.KEYSIZE;
import static io.reticulum.constant.IdentityConstant.NAME_HASH_LENGTH;
import static io.reticulum.constant.IdentityConstant.SIGLENGTH;
import static io.reticulum.constant.IdentityConstant.STAMPLENGTH;
import static io.reticulum.constant.LinkConstant.ECPUBSIZE;
import static io.reticulum.constant.LinkConstant.ESTABLISHMENT_TIMEOUT_PER_HOP;
import static io.reticulum.constant.LinkConstant.LINK_MTU_SIZE;
import static io.reticulum.constant.PacketConstant.EXPL_LENGTH;
import static io.reticulum.constant.ReticulumConstant.ANNOUNCE_CAP;
import static io.reticulum.constant.ReticulumConstant.DEFAULT_PER_HOP_TIMEOUT;
import static io.reticulum.constant.ReticulumConstant.HEADER_MINSIZE;
import static io.reticulum.constant.ReticulumConstant.MAX_QUEUED_ANNOUNCES;
import static io.reticulum.constant.ReticulumConstant.MINIMUM_BITRATE;
import static io.reticulum.constant.ReticulumConstant.MTU;
import static io.reticulum.constant.ReticulumConstant.TRUNCATED_HASHLENGTH;
import static io.reticulum.constant.TransportConstant.ANNOUNCES_CHECK_INTERVAL;
import static io.reticulum.constant.TransportConstant.APP_NAME;
import static io.reticulum.constant.TransportConstant.ALLOW_LINK_PATH_REBALANCE;
import static io.reticulum.constant.TransportConstant.AP_PATH_TIME;
import static io.reticulum.constant.TransportConstant.BOUNDARY_SEARCH_MODES;
import static io.reticulum.constant.TransportConstant.AWAIT_PATH_POLL_INTERVAL;
import static io.reticulum.constant.TransportConstant.DESTINATION_TIMEOUT;
import static io.reticulum.constant.TransportConstant.DISCOVER_PATHS_FOR;
import static io.reticulum.constant.TransportConstant.HASHLIST_MAXSIZE;
import static io.reticulum.constant.TransportConstant.JOB_INTERVAL;
import static io.reticulum.constant.TransportConstant.LINKS_CHECK_INTERVAL;
import static io.reticulum.constant.TransportConstant.LINK_TIMEOUT;
import static io.reticulum.constant.TransportConstant.LOCAL_CLIENT_CACHE_MAXSIZE;
import static io.reticulum.constant.TransportConstant.LOCAL_REBROADCASTS_MAX;
import static io.reticulum.constant.TransportConstant.MAX_PR_TAGS;
import static io.reticulum.constant.TransportConstant.MAX_RATE_TIMESTAMPS;
import static io.reticulum.constant.TransportConstant.MAX_RECEIPTS;
import static io.reticulum.constant.TransportConstant.PATHFINDER_E;
import static io.reticulum.constant.TransportConstant.PATHFINDER_G;
import static io.reticulum.constant.TransportConstant.PATHFINDER_M;
import static io.reticulum.constant.TransportConstant.PATHFINDER_R;
import static io.reticulum.constant.TransportConstant.PATHFINDER_RW;
import static io.reticulum.constant.TransportConstant.PATH_REQUEST_GATE_TIMEOUT;
import static io.reticulum.constant.TransportConstant.PATH_REQUEST_GRACE;
import static io.reticulum.constant.TransportConstant.PATH_REQUEST_MI;
import static io.reticulum.constant.TransportConstant.PATH_REQUEST_RG;
import static io.reticulum.constant.TransportConstant.PATH_REQUEST_TIMEOUT;
import static io.reticulum.constant.TransportConstant.PR_COST;
import static io.reticulum.constant.TransportConstant.PR_VALUE;
import static io.reticulum.constant.TransportConstant.STAMP_PRS;
import static io.reticulum.constant.TransportConstant.STAMPS_ENABLED;
import static io.reticulum.constant.TransportConstant.STAMPS_ENFORCED;
import static io.reticulum.constant.TransportConstant.MAX_RANDOM_BLOBS;
import static io.reticulum.constant.TransportConstant.RECEIPTS_CHECK_INTERVAL;
import static io.reticulum.constant.TransportConstant.REVERSE_TIMEOUT;
import static io.reticulum.constant.TransportConstant.ROAMING_PATH_TIME;
import static io.reticulum.constant.TransportConstant.TABLES_CULL_INTERVAL;
import static io.reticulum.destination.DestinationType.GROUP;
import static io.reticulum.destination.DestinationType.LINK;
import static io.reticulum.destination.DestinationType.PLAIN;
import static io.reticulum.destination.DestinationType.SINGLE;
import static io.reticulum.destination.Direction.IN;
import static io.reticulum.destination.Direction.OUT;
import static io.reticulum.destination.ProofStrategy.PROVE_ALL;
import static io.reticulum.destination.ProofStrategy.PROVE_APP;
import static io.reticulum.identity.IdentityKnownDestination.recall;
import static io.reticulum.identity.IdentityKnownDestination.recallAppData;
import static io.reticulum.identity.IdentityKnownDestination.validateAnnounce;
import static io.reticulum.interfaces.InterfaceMode.MODE_ACCESS_POINT;
import static io.reticulum.interfaces.InterfaceMode.MODE_BOUNDARY;
import static io.reticulum.interfaces.InterfaceMode.MODE_INTERNAL;
import static io.reticulum.interfaces.InterfaceMode.MODE_ROAMING;
import static io.reticulum.link.LinkStatus.ACTIVE;
import static io.reticulum.link.LinkStatus.CLOSED;
import static io.reticulum.packet.HeaderType.HEADER_1;
import static io.reticulum.packet.HeaderType.HEADER_2;
import static io.reticulum.packet.PacketContextType.CACHE_REQUEST;
import static io.reticulum.packet.PacketContextType.CHANNEL;
import static io.reticulum.packet.PacketContextType.KEEPALIVE;
import static io.reticulum.packet.PacketContextType.LRPROOF;
import static io.reticulum.packet.PacketContextType.NONE;
import static io.reticulum.packet.PacketContextType.PATH_RESPONSE;
import static io.reticulum.packet.PacketContextType.RESOURCE;
import static io.reticulum.packet.PacketContextType.RESOURCE_PRF;
import static io.reticulum.packet.PacketContextType.RESOURCE_RCL;
import static io.reticulum.packet.PacketContextType.RESOURCE_REQ;
import static io.reticulum.packet.PacketType.ANNOUNCE;
import static io.reticulum.packet.PacketType.DATA;
import static io.reticulum.packet.PacketType.LINKREQUEST;
import static io.reticulum.packet.PacketType.PROOF;
import static io.reticulum.storage.Storage.DESTINATION_TABLE;
import static io.reticulum.transport.TransportState.STATE_RESPONSIVE;
import static io.reticulum.transport.TransportState.STATE_UNKNOWN;
import static io.reticulum.transport.TransportState.STATE_UNRESPONSIVE;
import static io.reticulum.transport.TransportType.BROADCAST;
import static io.reticulum.transport.TransportType.TRANSPORT;
import static io.reticulum.utils.DestinationUtils.hashFromNameAndIdentity;
import static io.reticulum.utils.IdentityUtils.concatArrays;
import static io.reticulum.utils.IdentityUtils.fullHash;
import static io.reticulum.utils.IdentityUtils.getRandomHash;
import static io.reticulum.utils.IdentityUtils.hkdf;
import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;
import static java.util.Objects.requireNonNullElse;
import static java.util.concurrent.Executors.newSingleThreadScheduledExecutor;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.apache.commons.codec.binary.Hex.decodeHex;
import static org.apache.commons.codec.binary.Hex.encodeHexString;
import static org.apache.commons.collections4.CollectionUtils.isNotEmpty;
import static org.apache.commons.lang3.ArrayUtils.getLength;
import static org.apache.commons.lang3.ArrayUtils.subarray;
import static org.apache.commons.lang3.BooleanUtils.isFalse;
import static org.apache.commons.lang3.BooleanUtils.isNotTrue;

@Slf4j
public final class Transport implements ExitHandler {
    private final ReentrantLock savingPathTableLock = new ReentrantLock();
    private final ReentrantLock savingTunnelTableLock = new ReentrantLock();
    private final ReentrantLock jobsLock = new ReentrantLock(true);

    /**
     * How long {@link #outbound} waits for {@code jobsLock} before dropping the
     * packet. Generous, because legitimate holders can be slow (a table cull under
     * announce flooding has been measured in tens of seconds); the point is only to
     * put a ceiling on a wait that was previously unbounded.
     */
    private static final long OUTBOUND_LOCK_TIMEOUT_MS =
            Long.getLong("io.reticulum.outboundLockTimeoutMs", 120_000L);

    /**
     * The shorter budget used once the lock looks leaked. Without it, every caller
     * would burn the full timeout on every packet and the node would crawl rather
     * than degrade.
     */
    private static final long OUTBOUND_LOCK_TIMEOUT_DEGRADED_MS = 1_000L;

    /** Set when a wait for {@code jobsLock} timed out; cleared when one succeeds. */
    private final AtomicBoolean jobsLockSuspectedLeaked = new AtomicBoolean();

    private final AtomicReference<Instant> linksLastChecked = new AtomicReference<>(Instant.EPOCH);
    private final AtomicReference<Instant> announcesLastChecked = new AtomicReference<>(Instant.EPOCH);
    private final AtomicReference<Instant> receiptsLastChecked = new AtomicReference<>(Instant.EPOCH);
    private final AtomicReference<Instant> tablesLastCulled = new AtomicReference<>(Instant.EPOCH);
    private final AtomicReference<Instant> interfaceLastJobs = new AtomicReference<>(Instant.EPOCH);
    private final AtomicReference<Duration> interfaceJobsInterval = new AtomicReference<>(Duration.ofSeconds(5));

    private static volatile Transport INSTANCE;
    @Getter
    private final Reticulum owner;
    @Getter
    private Identity identity;
    private final Storage storage;
    @Getter
    private InterfaceAnnouncer interfaceAnnouncer;

    /**
     * All active interfaces
     */
    @Getter
    private final List<ConnectionInterface> interfaces = new CopyOnWriteArrayList<>();
    /**
     * All active destinations
     */
    @Getter
    private final List<Destination> destinations = new CopyOnWriteArrayList<>();

    /**
     * Interfaces for communicating with local clients connected to a shared Reticulum instance
     */
    @Getter
    private final List<ConnectionInterface> localClientInterfaces = new CopyOnWriteArrayList<>();

    /**
     * A table for storing announces currently waiting to be retransmitted
     */
    private final Map<String, AnnounceEntry> announceTable = new ConcurrentHashMap<>();
    /**
     * A table containing temporarily held announce-table entries
     */
    private final Map<String, AnnounceEntry> heldAnnounces = new ConcurrentHashMap<>();
    /**
     * A table for keeping track of announce rates
     */
    private final Map<String, RateEntry> announceRateTable = new ConcurrentHashMap<>();
    /**
     * A table storing externally registered announce handlers
     */
    @Getter
    private final List<AnnounceHandler> announceHandlers = new CopyOnWriteArrayList<>();
    private final Queue<AnnounceQueueEntry> announceQueue = new ConcurrentLinkedQueue<>();
    /**
     * A table for storing path request timestamps
     */
    private final Map<String, Instant> pathRequests = new ConcurrentHashMap<>();
    private final Map<String, TransportState> pathStates = new ConcurrentHashMap<>();
    /**
     * A table of blackholed identity hashes and their associated metadata.
     * Announces and path table entries for identities in this table are suppressed.
     */
    @Getter
    private final Map<String, BlackholeEntry> blackholedIdentities = new ConcurrentHashMap<>();
    /**
     * A lookup table containing the next hop to a given destination
     */
    @Getter
    private final Map<String, Hops> destinationTable = new ConcurrentHashMap<>();
    /**
     * A lookup table for storing packet hashes used to return proofs and replies
     */
    private final Map<String, ReversEntry> reverseTable = new ConcurrentHashMap<>();
    /**
     * A lookup table containing hops for links
     */
    @Getter
    private final Map<String, LinkEntry> linkTable = new ConcurrentHashMap<>();
    /**
     * A table storing tunnels to other transport instances
     */
    private final Map<String, Tunnel> tunnels = new ConcurrentHashMap<>();
    /**
     * Links that are active
     */
    private final List<Link> activeLinks = new CopyOnWriteArrayList<>();
    /**
     * Links that are being established
     */
    private final List<Link> pendingLinks = new CopyOnWriteArrayList<>();
    private final Map<String, ConnectionInterface> pendingLocalPathRequests = new ConcurrentHashMap<>();
    /**
     * A table for keeping track of path requests on behalf of other nodes
     */
    private final Map<String, PathRequestEntry> discoveryPathRequests = new ConcurrentHashMap<>();
    /**
     * A list of packet hashes for duplicate detection
     */
    /**
     * Rolling duplicate-detection window, as hex packet hashes.
     * <p>
     * Two generations, mirroring the reference's {@code packet_hashlist} /
     * {@code packet_hashlist_prev} ({@code RNS/Transport.py:172-173}): at the cull
     * point the current set becomes the previous one and a fresh set starts, so
     * dedup keeps working across the rotation. Clearing outright, as this used to,
     * dropped the whole window at once and let every duplicate through until it
     * refilled.
     * <p>
     * A set of hashes, not a map to the same bytes: the value was the decoded key
     * and cost an extra byte[] and reference per entry.
     */
    private volatile Set<String> packetHashList = ConcurrentHashMap.newKeySet();
    private volatile Set<String> packetHashListPrev = ConcurrentHashMap.newKeySet();
    /**
     * A table for keeping track of tagged path requests
     */
    private final List<byte[]> discoveryPrTags = new CopyOnWriteArrayList<>();
    /**
     * Receipts of all outgoing packets for proof processing
     */
    private final List<PacketReceipt> receipts = new CopyOnWriteArrayList<>();

    //Transport control destinations are used for control purposes like path requests
    private final List<byte[]> controlHashes = new CopyOnWriteArrayList<>();
    private final List<Destination> controlDestinations = new CopyOnWriteArrayList<>();

    private final Deque<Pair<byte[], Integer>> localClientRssiCache = new ConcurrentLinkedDeque<>();
    private final Deque<Pair<byte[], Integer>> localClientSnrCache = new ConcurrentLinkedDeque<>();
    private final Deque<Pair<byte[], Integer>> localClientQCache = new ConcurrentLinkedDeque<>();

    @SneakyThrows
    private void init() {
        identity = Optional.ofNullable(storage.getIdentity())
                .map(i -> {
                    log.debug("Loaded Transport Identity from storage");

                    return i;
                })
                .orElseGet(() -> {
                    log.debug("No valid Transport Identity in storage, creating...");
                    var idt = new Identity();
                    storage.saveIdentity(idt);

                    return idt;
                });

        if (isFalse(owner.isConnectedToSharedInstance())) {
            // The packet hashlist is an in-memory dedup window only (Python RNS
            // behaviour) and is no longer persisted. Do not load it from storage —
            // a multi-GB legacy collection would be read into memory here and risk
            // OOM at startup. Drop any legacy on-disk collection instead.
            packetHashList.clear();
            packetHashListPrev.clear();
            storage.clearPacketHashList();
            reloadBlacklist();
        }

        //Create transport-specific destinations
        var pathRequestDestination = new Destination(null, IN, PLAIN, APP_NAME, "path", "request");
        pathRequestDestination.setPacketCallback(this::pathRequestHandler);
        controlDestinations.add(pathRequestDestination);
        controlHashes.add(pathRequestDestination.getHash());

        var tunnelSynthesizeDestination = new Destination(null, IN, PLAIN, APP_NAME, "tunnel", "synthesize");
        tunnelSynthesizeDestination.setPacketCallback(this::tunnelSynthesizeHandler);
        controlDestinations.add(tunnelSynthesizeDestination);
        controlHashes.add(tunnelSynthesizeDestination.getHash());

        // Start interface discovery announcer
        if (isFalse(owner.isConnectedToSharedInstance())) {
            interfaceAnnouncer = new InterfaceAnnouncer(this);
            interfaceAnnouncer.start();
        }
    }

    /**
     * Loads the saved path and tunnel tables. Reticulum calls this once its
     * interfaces are registered, as RNS/Reticulum.py applies its config before
     * Transport.start(): a saved path is only restored onto an interface that
     * exists. Loading them in {@link #init()}, before any interface was
     * registered, dropped every saved path ("The interface is no longer available").
     */
    @SneakyThrows
    public void loadPersistedTables() {
        if (owner.isTransportEnabled()) {
            var dtList = storage.getDestinationTables();
            if (isNotEmpty(dtList) && isFalse(owner.isConnectedToSharedInstance())) {
                for (DestinationTable entry : dtList) {
                    var destinationHash = entry.getDestinationHash();
                    var hopEntry = entry.getHop();
                    if (getLength(decodeHex(destinationHash)) == TRUNCATED_HASHLENGTH / 8) {
                        var receivingInterface = findInterfaceFromHash(hopEntry.getInterfaceHash());
                        var announcePacket = getCachedPacket(hopEntry.getPacketHash());
                        if (nonNull(announcePacket) && nonNull(receivingInterface)) {
                            announcePacket.unpack();
                            // We increase the hops, since reading a packet
                            // from cache is equivalent to receiving it again
                            // over an interface. It is cached with it's non-increased hop-count.
                            announcePacket.setHops(announcePacket.getHops() + 1);
                            destinationTable.put(
                                    destinationHash,
                                    Hops.builder()
                                            .timestamp(hopEntry.getTimestamp())
                                            .via(hopEntry.getVia())
                                            .expires(hopEntry.getExpires())
                                            .hops(hopEntry.getHops())
                                            .randomBlobs(hopEntry.getRandomBlobs())
                                            .anInterface(receivingInterface)
                                            .packet(announcePacket)
                                            .build()
                            );
                            log.debug("Loaded path table entry for {} from storage {}", destinationHash, DESTINATION_TABLE);
                        } else {
                            log.debug("Could not reconstruct path table entry from storage for {}", destinationHash);
                            if (isNull(announcePacket)) {
                                log.debug("The announce packet could not be loaded from cache");
                            }
                            if (isNull(receivingInterface)) {
                                log.debug("The interface is no longer available");
                            }
                        }
                    }
                }

                log.debug("Loaded {}  path table entries  from storage", destinationTable.size());
            }

            // A tunnel table that cannot be loaded must not stop Transport from starting
            // (RNS/Transport.py logs and carries on). Tables saved before the converter fix
            // hold null paths, which are skipped here.
            try {
                var tunnelList = storage.getTunnelTables();
                if (isNotEmpty(tunnelList) && isFalse(owner.isConnectedToSharedInstance())) {
                    for (TunnelEntity tunnelEntity : tunnelList) {
                        var tunnelPaths = new HashMap<String, Hops>();
                        MapUtils.emptyIfNull(tunnelEntity.getTunnelPaths()).forEach((destinationHash, hopEntry) -> {
                            if (isNull(hopEntry) || isNull(hopEntry.getPacketHash())) {
                                return;
                            }
                            var receivingInterface = findInterfaceFromHash(hopEntry.getInterfaceHash());
                            var announcePacket = getCachedPacket(hopEntry.getPacketHash());
                            if (nonNull(announcePacket) && announcePacket.unpack()) {
                                // We increase the hops, since reading a packet
                                // from cache is equivalent to receiving it again
                                // over an interface. It is cached with it's non-increased hop-count.
                                announcePacket.setHops(announcePacket.getHops() + 1);

                                var tunnelPath = Hops.builder()
                                        .timestamp(hopEntry.getTimestamp())
                                        .hops(hopEntry.getHops())
                                        .via(hopEntry.getVia())
                                        .expires(hopEntry.getExpires())
                                        .randomBlobs(hopEntry.getRandomBlobs())
                                        .anInterface(receivingInterface)
                                        .packet(announcePacket)
                                        .build();
                                tunnelPaths.put(destinationHash, tunnelPath);
                            }
                        });
                        if (tunnelPaths.isEmpty()) {
                            continue;
                        }
                        tunnels.put(
                                tunnelEntity.getTunnelIdHex(),
                                Tunnel.builder()
                                        .tunnelId(tunnelEntity.getTunnelId())
                                        .tunnelPaths(tunnelPaths)
                                        .expires(tunnelEntity.getExpires())
                                        .anInterface(findInterfaceFromHash(tunnelEntity.getInterfaceHash()))
                                        .build()
                        );
                    }
                    log.debug("Loaded {} tunnel table entries from storage", tunnels.size());
                }
            } catch (Exception e) {
                log.error("Could not load tunnel table from storage", e);
            }
        }

        //Synthesize tunnels for any interfaces wanting it
        for (ConnectionInterface anInterface : interfaces) {
            anInterface.setTunnelId(null);
            if (anInterface.wantsTunnel()) {
                synthesizeTunnel(anInterface);
            }
        }
    }

    private Transport(@NonNull final Reticulum reticulum) {
        this.owner = reticulum;
        this.storage = Storage.init(reticulum.getStoragePath(), reticulum.getStorageOptions());
    }

    public static Transport start(@NonNull final Reticulum reticulum) {
        var transport = INSTANCE;
        if (transport == null) {
            synchronized (Transport.class) {
                transport = INSTANCE;
                if (transport == null) {
                    INSTANCE = transport = new Transport(reticulum);
                    transport.init();
                }
            }
        }

        Scheduler.scheduleWithFixedDelaySafe(() -> reticulum.runPeriodicJob(INSTANCE::jobs), JOB_INTERVAL, MILLISECONDS);

        log.info("Transport instance {} started", transport.identity.getHexHash());

        return transport;
    }

    public static Transport getInstance() {
        if (INSTANCE == null) {
            throw new IllegalStateException("You have to call start method first to init transport instance");
        }

        return INSTANCE;
    }

    /**
     * Whether the process-wide transport singleton has been initialised.
     * <p>
     * Lets interface teardown paths degrade instead of throwing when the
     * transport is not up (for example in unit tests that build interfaces in
     * isolation).
     */
    public static boolean isInitialized() {
        return INSTANCE != null;
    }

    @Override
    public void exitHandler() {
        // As RNS/Transport.py: a node with its own transport saves its tables on exit.
        // This was inverted, so no standalone node ever saved its path or tunnel table
        // on shutdown, and a restarted gateway could not restore paths through tunnels.
        if (isFalse(owner.isConnectedToSharedInstance())) {
            persistData();
        }
    }

    /** Last step of the exit path that touches the store: nothing is persisted after this. */
    void closeStorage() {
        storage.close();
    }

    public void detachInterfaces() {
        var detachableInterfaces = new LinkedList<ConnectionInterface>();

        for (ConnectionInterface anInterface : interfaces) {
            // Currently no rules are being applied
            // here, and all interfaces will be sent
            // the detach call on RNS teardown.
            if (true) {
                detachableInterfaces.add(anInterface);
            } else {
                //pass
            }
        }

        for (ConnectionInterface localClientInterface : localClientInterfaces) {
            // Currently no rules are being applied
            // here, and all interfaces will be sent
            // the detach call on RNS teardown.
            if (true) {
                detachableInterfaces.add(localClientInterface);
            } else {
                //pass
            }
        }

        detachableInterfaces.forEach(anInterface -> {
            try {
                anInterface.detach();
            } catch (Exception e) {
                log.error("An error occurred while detaching {}.", anInterface, e);
            }
        });
    }

    public void persistData() {
        savePacketHashlist();
        savePathTable();
        saveTunnelTable();
    }

    private void savePacketHashlist() {
        // The packet hashlist is an in-memory dedup window only (matching Python RNS)
        // and is intentionally NOT persisted. The previous implementation upserted the
        // current hashes into Nitrite on every persist but never deleted aged-out ones,
        // so the on-disk collection grew without bound (the union of every packet hash
        // ever seen) and drove jreticulum.db into multi-GB territory on transport-enabled
        // nodes. The in-memory map is bounded by the HASHLIST_MAXSIZE clear in jobs(), so
        // nothing needs to be written here.
    }

    private void savePathTable() {
        if (owner.isConnectedToSharedInstance()) {
            return;
        }

        try {
            if (savingPathTableLock.tryLock(5, TimeUnit.SECONDS)) {
                var saveStart = Instant.now();

                log.debug("Saving path table to storage...");

                var dtList = new LinkedList<DestinationTable>();
                for (String destinationHash : destinationTable.keySet()) {
                    // Get the destination entry from the destination table
                    var de = destinationTable.get(destinationHash);
                    var interfaceHash = de.getInterface().getHash();

                    //Only store destination table entry if the associated interface is still active
                    var iface = findInterfaceFromHash(interfaceHash);
                    if (nonNull(iface)) {
                        //Get the destination entry from the destination table
                        dtList.add(
                                DestinationTable.builder()
                                        .destinationHash(destinationHash)
                                        .hop(
                                                HopEntity.builder()
                                                        .timestamp(de.getTimestamp())
                                                        .via(de.getVia())
                                                        .hops(de.getHops())
                                                        .expires(de.getExpires())
                                                        .randomBlobs(de.getRandomBlobs())
                                                        .interfaceHash(interfaceHash)
                                                        .packetHash(de.getPacket().getHash())
                                                        .build()
                                        )
                                        .build()
                        );
                        cache(de.getPacket(), true);
                    }
                }
                storage.saveDestinationTables(dtList);

                log.debug("Saved {}  path table entries in {} ms", dtList, Duration.between(saveStart, Instant.now()).toMillis());
            } else {
                log.error("Could not save path table to storage, waiting for previous save operation timed out.");
            }
        } catch (Exception e) {
            log.error("Error", e);
        } finally {
            savingPathTableLock.unlock();
        }
    }

    /**
     * When caching packets to storage, they are written
     * exactly as they arrived over their interface. This
     * means that they have not had their hop count
     * increased yet! Take note of this when reading from
     * the packet cache.
     *
     * @param packet
     * @param forceCache
     */
    private void cache(Packet packet, boolean forceCache) {
        if (forceCache || shouldCache(packet)) {
            try {
                String interfaceName = null;
                if (nonNull(packet.getReceivingInterface())) {
                    interfaceName = packet.getReceivingInterface().getInterfaceName();
                }

                storage.savePacketCache(
                        PacketCache.builder()
                                .interfaceName(interfaceName)
                                .raw(packet.getRaw())
                                .packetHash(encodeHexString(packet.getHash()))
                                .build()
                );
            } catch (Exception e) {
                log.error("Error writing packet to cache", e);
            }
        }
    }

    private Packet getCachedPacket(byte[] packetHash) {
        return getCachedPacket(packetHash, null);
    }

    private Packet getCachedPacket(byte[] packetHash, PacketType packetType) {
        var paketCache = storage.getPacketCache(encodeHexString(packetHash));
        //if (isNull(paketCache) && (packetType != ANNOUNCE)) {
        if (isNull(paketCache)) {
            return null;
        }

        var packet = new Packet(paketCache.getRaw());
        //if (packetType == ANNOUNCE) {
        //    var announceEntry = announceTable.get(encodeHexString(packetHash));
        //    if (nonNull(announceEntry)) {
        //        packet = announceEntry.getPacket();
        //    }
        //}

        interfaces.stream()
                .filter(i -> StringUtils.equals(i.getInterfaceName(), paketCache.getInterfaceName()))
                .findAny()
                .ifPresent(packet::setReceivingInterface);

        return packet;
    }

    private boolean shouldCache(Packet packet) {
        // TODO: Rework the caching system. It's currently
        // not very useful to even cache Resource proofs,
        // disabling it for now, until redesigned.
        // return packet.getContext() == RESOURCE_PRF;

        return false;
    }

    private ConnectionInterface findInterfaceFromHash(byte[] interfaceHash) {
        return interfaces.stream()
                .filter(iface -> Arrays.equals(iface.getHash(), interfaceHash))
                .findFirst()
                .orElse(null);
    }

    private void saveTunnelTable() {
        if (owner.isConnectedToSharedInstance()) {
            return;
        }

        try {
            if (savingTunnelTableLock.tryLock(5, TimeUnit.SECONDS)) {
                var start = Instant.now();

                log.debug("Saving tunnel table to storage...");

                var serialisedTunnels = new LinkedList<TunnelEntity>();
                for (String tunnelId : tunnels.keySet()) {
                    var te = tunnels.get(tunnelId);
                    var iface = te.getInterface();
                    var tunnelPaths = te.getTunnelPaths();
                    var expires = te.getExpires();

                    byte[] interfaceHash = null;
                    if (nonNull(iface)) {
                        interfaceHash = iface.getHash();
                    }

                    var serialisedPaths = new HashMap<String, HopEntity>();
                    for (String destinationHash : tunnelPaths.keySet()) {
                        var de = tunnelPaths.get(destinationHash);
                        var pkt = de.getPacket();
                        if (isNull(pkt)) {
                            log.debug("Skipping tunnel path entry with null packet for {}", destinationHash);
                            continue;
                        }
                        var hopEntity = HopEntity.builder()
                                .timestamp(de.getTimestamp())
                                .via(de.getVia())
                                .hops(de.getHops())
                                .expires(de.getExpires())
                                .randomBlobs(de.getRandomBlobs())
                                .interfaceHash(interfaceHash)
                                .packetHash(pkt.getHash())
                                .build();
                        serialisedPaths.put(destinationHash, hopEntity);
                        cache(pkt, true);
                    }

                    serialisedTunnels.add(
                            TunnelEntity.builder()
                                    .expires(expires)
                                    .tunnelIdHex(tunnelId)
                                    .tunnelId(te.getTunnelId())
                                    .tunnelPaths(serialisedPaths)
                                    .build()
                    );
                }
                storage.saveTunnelTable(serialisedTunnels);

                log.debug("Saved {} tunnel table entries in {} ms", serialisedTunnels.size(), Duration.between(start, Instant.now()).toMillis());
            } else {
                log.error("Could not save tunnel table to storage, waiting for previous save operation timed out.");
            }
        } catch (Exception e) {
            log.error("Error", e);
        } finally {
            savingTunnelTableLock.unlock();
        }
    }

    // TODO: 12.05.2023 for refactoring.
    public void inbound(final byte[] raw, final ConnectionInterface iface) {
        byte[] localRaw;
        //If interface access codes are enabled, we must authenticate each packet.
        if (getLength(raw) > 2) {
            if (nonNull(iface) && nonNull(iface.getIdentity())) {
                // diagnostic log
                //log.debug("inbound IFAC check: iface={}, identity null={}", iface.getInterfaceName(), iface.getIdentity() == null);
                //Check that IFAC flag is set
                if ((raw[0] & 0x80) == 0x80) {
                    if (getLength(raw) > 2 + iface.getIfacSize()) {
                        //Extract IFAC
                        var ifac = subarray(raw, 2, 2 + iface.getIfacSize());

                        //Generate mask. Not BouncyCastle's HKDF: it stops at 8160 bytes,
                        //and packets on links with a large MTU are longer than that.
                        var mask = hkdf(getLength(raw), ifac, iface.getIfacKey(), null);

                        //Unmask payload
                        var unmaskedRaw = new byte[raw.length];
                        for (int i = 0; i < raw.length; i++) {
                            if (i <= 1 || i > iface.getIfacSize() + 1) {
                                //Unmask header bytes and payload
                                unmaskedRaw[i] = (byte) (raw[i] ^ mask[i]);
                            } else {
                                //Don't unmask IFAC itself
                                unmaskedRaw[i] = raw[i];
                            }
                        }

                        //Unset IFAC flag
                        var newHeader = new byte[]{(byte) (unmaskedRaw[0] & 0x7f), unmaskedRaw[1]};

                        //Re-assemble packet
                        var newRaw = concatArrays(newHeader, subarray(unmaskedRaw, 2 + iface.getIfacSize(), unmaskedRaw.length));

                        //Calculate expected IFAC
                        var signed = iface.getIdentity().sign(newRaw);
                        var expectedIfac = subarray(signed, signed.length - iface.getIfacSize(), signed.length);

                        //Check it
                        if (Arrays.equals(ifac, expectedIfac)) {
                            localRaw = newRaw;
                        } else {
                            return;
                        }
                    } else {
                        return;
                    }
                } else {
                    //If the IFAC flag is not set, but should be, drop the packet.
                    log.trace("The IFAC flag is not set, but should be, drop the packet: {}, iface: {}", raw, iface);
                    return;
                }
            } else {
                //If the interface does not have IFAC enabled, check the received packet IFAC flag.
                if ((raw[0] & 0x80) == 0x80) {
                    //If the flag is set, drop the packet
                    log.trace("Interface does not have IFAC enabled, but the flag is set. Drop the packet: {}, iface: {}", raw, iface);
                    return;
                }

                localRaw = raw;
            }
        } else {
            return;
        }

        // Drop frames larger than the receiving interface ever promised to carry
        // (RNS/Transport.py:1790). This is the backstop behind MTU negotiation: if
        // a link ends up over-negotiated, oversized frames are reported here rather
        // than being silently truncated by the interface (as UDP would do on
        // AutoInterface). Checked before taking jobsLock — a frame this size is
        // going nowhere.
        if (nonNull(iface) && nonNull(iface.getHwMtu())) {
            var ifacSlack = nonNull(iface.getIfacSize()) ? iface.getIfacSize() : 0;
            if (getLength(localRaw) > iface.getHwMtu() + ifacSlack) {
                iface.protocolViolation(
                        "Frame size exceeded MTU of " + iface.getHwMtu() + " on " + iface);

                return;
            }
        }

        // tryLock(2ms) enters the fair queue, preventing starvation of outbound() callers.
        // Plain tryLock() barges past waiting threads; with high inbound rate this starves announce.
        try {
            while (isFalse(jobsLock.tryLock(2, MILLISECONDS))) {
                if (Thread.currentThread().isInterrupted()) {
                    return;
                }
            }
        } catch (InterruptedException e) {
            log.trace("inbound lock wait interrupted");
            Thread.currentThread().interrupt();
            return;
        }

        var inboundLockAcquiredAt = System.currentTimeMillis();
        // Collect all outgoing I/O operations; execute them AFTER releasing jobsLock
        // to prevent ABBA deadlock with channel.lock (processOutgoing → channel.send acquires it).
        List<Runnable> deferredIO = new ArrayList<>();
        try {

        if (isNull(identity)) {
            return;
        }

        var packet = new Packet(localRaw);
        if (isFalse(packet.unpack())) {
            return;
        }

        packet.setReceivingInterface(iface);
        packet.setHops(packet.getHops() + 1);

        if (nonNull(iface)) {
            if (nonNull(iface.getRStatRssi())) {
                packet.setRssi(iface.getRStatRssi());
                if (isNotEmpty(localClientInterfaces)) {
                    localClientRssiCache.add(Pair.of(packet.getHash(), packet.getRssi()));

                    while (localClientRssiCache.size() > LOCAL_CLIENT_CACHE_MAXSIZE) {
                        localClientRssiCache.pop();
                    }
                }
            }

            if (nonNull(iface.getRStatSnr())) {
                packet.setSnr(iface.getRStatSnr());
                if (isNotEmpty(localClientInterfaces)) {
                    localClientSnrCache.add(Pair.of(packet.getHash(), packet.getSnr()));

                    while (localClientSnrCache.size() > LOCAL_CLIENT_CACHE_MAXSIZE) {
                        localClientSnrCache.pop();
                    }
                }
            }

            if (nonNull(iface.getRStatQ())) {
                packet.setQ(iface.getRStatQ());
                if (isNotEmpty(localClientInterfaces)) {
                    localClientQCache.push(Pair.of(packet.getPacketHash(), packet.getQ()));

                    while (localClientQCache.size() > LOCAL_CLIENT_CACHE_MAXSIZE) {
                        localClientQCache.pop();
                    }
                }
            }
        }

        if (isNotEmpty(localClientInterfaces)) {
            if (isLocalClientInterface(iface)) {
                packet.setHops(packet.getHops() - 1);
            }
        } else if (interfaceToSharedInstance(iface)) {
            packet.setHops(packet.getHops() - 1);
        }

        if (packetFilter(packet)) {
            // By default, remember packet hashes to avoid routing loops in the network, using the packet filter.
            var rememberPacketHash = true;

            // If this packet belongs to a link in our link table,
            // we'll have to defer adding it to the filter list.
            // In some cases, we might see a packet over a shared-
            // medium interface, belonging to a link that transports
            // or terminates with this instance, but before it would
            // normally reach us. If the packet is appended to the
            // filter list at this point, link transport will break.
            if (linkTable.containsKey(encodeHexString(packet.getDestinationHash()))) {
                rememberPacketHash = false;
            }

            // If this is a link request proof, don't add it until
            // we are sure it's not actually somewhere else in the
            // routing chain.
            if (packet.getPacketType() == PROOF && packet.getContext() == LRPROOF) {
                rememberPacketHash = false;
            }

            if (rememberPacketHash) {
                packetHashList.add(encodeHexString(packet.getPacketHash()));
                cache(packet, false);
            }

            //Check special conditions for local clients connected through a shared Reticulum instance
            var fromLocalClient = localClientInterfaces.contains(packet.getReceivingInterface());
            var forLocalClient = packet.getPacketType() != ANNOUNCE
                    && destinationTable.containsKey(encodeHexString(packet.getDestinationHash()))
                    && destinationTable.get(encodeHexString(packet.getDestinationHash())).getHops() == 0;
            var forLocalClientLink = packet.getPacketType() != ANNOUNCE
                    && linkTable.containsKey(encodeHexString(packet.getDestinationHash()))
                    && (
                    localClientInterfaces.contains(linkTable.get(encodeHexString(packet.getDestinationHash())).getNextHopInterface())
                            || localClientInterfaces.contains(linkTable.get(encodeHexString(packet.getDestinationHash())).getReceivingInterface())
            );
            var proofForLocalClient = reverseTable.containsKey(encodeHexString(packet.getDestinationHash()))
                    && localClientInterfaces.contains(reverseTable.get(encodeHexString(packet.getDestinationHash())).getReceivingInterface());

            //Plain broadcast packets from local clients are sent
            // directly on all attached interfaces, since they are
            // never injected into transport.
            if (controlHashes.stream().noneMatch(hash -> Arrays.equals(packet.getDestinationHash(), hash))) {
                if (packet.getDestinationType() == PLAIN && packet.getTransportType() == BROADCAST) {
                    //Send to all interfaces except the originator
                    if (fromLocalClient) {
                        for (ConnectionInterface anInterface : interfaces) {
                            if (isFalse(anInterface.equals(packet.getReceivingInterface()))) {
                                final var _iface = anInterface;
                                final var _raw = packet.getRaw();
                                deferredIO.add(() -> transmit(_iface, _raw));
                            }
                        }
                    } else {
                        //If the packet was not from a local client, send it directly to all local clients
                        for (ConnectionInterface localClientInterface : localClientInterfaces) {
                            final var _iface = localClientInterface;
                            final var _raw = packet.getRaw();
                            deferredIO.add(() -> transmit(_iface, _raw));
                        }
                    }
                }
            }

            //General transport handling.
            // Takes care of directing packets according to transport tables and recording entries in reverse and link tables.
            if (owner.isTransportEnabled() || fromLocalClient || forLocalClient || forLocalClientLink) {
                // If there is no transport id, but the packet is for a local client, we generate the transport
                // id (it was stripped on the previous hop, since we "spoof" the hop count for clients behind a
                // shared instance, so they look directly reach-able), and reinsert, so the normal transport
                // implementation can handle the packet.
                if (isNull(packet.getTransportId()) && forLocalClient) {
                    packet.setTransportId(identity.getHash());
                }

                // If this is a cache request, and we can fullfill it, do so and stop processing. Otherwise resume normal processing.
                if (packet.getContext() == CACHE_REQUEST) {
                    if (cacheRequestPacket(packet)) {
                        return;
                    }
                }

                // If the packet is in transport, check whether we are the designated next hop, and process it accordingly if we are.
                if (nonNull(packet.getTransportId()) && packet.getPacketType() != ANNOUNCE) {
                    if (Arrays.equals(packet.getTransportId(), identity.getHash())) {
                        if (destinationTable.containsKey(encodeHexString(packet.getDestinationHash()))) {
                            var hopsEntry = destinationTable.get(encodeHexString(packet.getDestinationHash()));
                            var nextHop = hopsEntry.getVia();
                            var remainingHops = hopsEntry.getHops();

                            DataPacket dataPacket = new DataPacket();
                            if (remainingHops > 1) {
                                //Just increase hop count and transmit
                                dataPacket = DataPacketConverter.fromBytes(packet.getRaw());
                                dataPacket.getHeader().setHops((byte) packet.getHops());
                                dataPacket.getAddresses().setHash1(nextHop);
                            } else if (remainingHops == 1) {
                                //Strip transport headers and transmit
                                dataPacket = DataPacketConverter.fromBytes(packet.getRaw());
                                dataPacket.getHeader().getFlags().setHeaderType(HEADER_1);
                                dataPacket.getHeader().getFlags().setPropagationType(BROADCAST);
                                dataPacket.getHeader().setHops((byte) packet.getHops());
                                // Packet arrived as HEADER_2 (transport_id | dest_hash).
                                // When stripping the transport layer, promote dest_hash (hash2)
                                // into hash1, otherwise the forwarded HEADER_1 packet carries
                                // the transport ID as the destination address and the recipient
                                // never recognises it.
                                dataPacket.getAddresses().setHash1(dataPacket.getAddresses().getHash2());
                            } else if (remainingHops == 0) {
                                //Just increase hop count and transmit
                                dataPacket = DataPacketConverter.fromBytes(packet.getRaw());
                                dataPacket.getHeader().setHops((byte) packet.getHops());
                            }

                            var outboundInterface = destinationTable.get(encodeHexString(packet.getDestinationHash())).getInterface();

                            if (packet.getPacketType() == LINKREQUEST) {
                                if (isFalse(clampRelayedLinkRequest(packet, dataPacket, outboundInterface))) {
                                    return;
                                }

                                var now = Instant.now();
                                var proofTimeout =  now
                                        .plusMillis((long) ESTABLISHMENT_TIMEOUT_PER_HOP * Math.max(1, remainingHops))
                                        .plusSeconds(extraLinkProofTimeout(packet.getReceivingInterface()));

                                //Entry format is
                                var linkEntry = LinkEntry.builder()
                                        .timestamp(now)
                                        .nextHop(nextHop)
                                        .nextHopInterface(outboundInterface)
                                        .remainingHops(remainingHops)
                                        .receivingInterface(packet.getReceivingInterface())
                                        .hops(packet.getHops())
                                        .destinationHash(packet.getDestinationHash())
                                        .validated(false)
                                        .proofTimestamp(proofTimeout)
                                        .build();

                                // Key must be the link ID computed WITHOUT signalling bytes
                                // (mirrors Python's link_id_from_lr_packet which strips them).
                                // The LRPROOF arrives with destinationHash = that stripped link ID.
                                linkTable.put(encodeHexString(io.reticulum.utils.LinkUtils.linkIdFromLrPacket(packet)), linkEntry);
                            } else {
                                //Entry format is
                                var reserveEntry = ReversEntry.builder()
                                        .receivingInterface(packet.getReceivingInterface())
                                        .outboundInterface(outboundInterface)
                                        .timestamp(Instant.now())
                                        .build();

                                reverseTable.put(encodeHexString(packet.getDestinationHash()), reserveEntry);
                                //reverseTable.put(encodeHexString(packet.getTruncatedHash()), reserveEntry);
                            }

                            final var _hopIface = outboundInterface;
                            final var _hopRaw = DataPacketConverter.toBytes(dataPacket);
                            deferredIO.add(() -> transmit(_hopIface, _hopRaw));
                            hopsEntry.setTimestamp(Instant.now());
                        } else {
                            // TODO: 11.05.2023 There should probably be some kind of REJECT
                            // mechanism here, to signal to the source that their expected path failed.
                            log.debug(
                                    "Got packet in transport, but no known path to final destination {}. Dropping packet.",
                                    encodeHexString(packet.getDestinationHash())
                            );
                        }
                    }
                }

                //Link transport handling. Directs packets according to entries in the link tables
                if (packet.getPacketType() != ANNOUNCE && packet.getPacketType() != LINKREQUEST && packet.getContext() != LRPROOF) {
                    if (linkTable.containsKey(encodeHexString(packet.getDestinationHash()))) {
                        var linkEntry = linkTable.get(encodeHexString(packet.getDestinationHash()));
                        //If receiving and outbound interface is the same for this link, direction doesn't matter, and we simply send the packet on.
                        ConnectionInterface outboundInterface = null;
                        if (Objects.equals(linkEntry.getNextHopInterface(), linkEntry.getReceivingInterface())) {
                            //But check that taken hops matches one of the expectede values.
                            if (packet.getHops() == linkEntry.getHops() || packet.getHops() == linkEntry.getRemainingHops()) {
                                outboundInterface = linkEntry.getNextHopInterface();
                            }
                        } else {
                            // If interfaces differ, we transmit on the opposite interface of what the packet was received on.
                            if (Objects.equals(packet.getReceivingInterface(), linkEntry.getNextHopInterface())) {
                                //Also check that expected hop count matches
                                if (packet.getHops() == linkEntry.getRemainingHops()) {
                                    outboundInterface = linkEntry.getReceivingInterface();
                                }
                            } else if (Objects.equals(packet.getReceivingInterface(), linkEntry.getReceivingInterface())) {
                                //Also check that expected hop count matches
                                if (packet.getHops() == linkEntry.getHops()) {
                                    outboundInterface = linkEntry.getNextHopInterface();
                                }
                            }
                        }

                        if (nonNull(outboundInterface)) {
                            var dataPacket = DataPacketConverter.fromBytes(packet.getRaw());
                            dataPacket.getHeader().setHops((byte) packet.getHops());
                            final var _linkIface = outboundInterface;
                            final var _linkRaw = DataPacketConverter.toBytes(dataPacket);
                            deferredIO.add(() -> transmit(_linkIface, _linkRaw));
                            linkEntry.setTimestamp(Instant.now());
                        }
                    }
                }
            }

            // Announce handling. Handles logic related to incoming
            // announces, queueing rebroadcasts of these, and removal
            // of queued announce rebroadcasts once handed to the next node.
            if (packet.getPacketType() == ANNOUNCE) {
                // Silently drop announces from blackholed identities
                var announceSourceIdentity = recall(packet.getDestinationHash());
                if (announceSourceIdentity != null) {
                    var announceSourceHex = encodeHexString(announceSourceIdentity.getHash());
                    if (blackholedIdentities.containsKey(announceSourceHex)) {
                        var bhEntry = blackholedIdentities.get(announceSourceHex);
                        if (bhEntry.getUntil() == null || Instant.now().isBefore(bhEntry.getUntil())) {
                            log.debug("Dropping announce from blackholed identity {}", announceSourceHex);
                            return;
                        } else {
                            // Expired inline — clean up
                            blackholedIdentities.remove(announceSourceHex);
                            persistBlacklist();
                        }
                    }
                }
                if (nonNull(iface) && validateAnnounce(packet)) {
                    iface.receivedAnnounce();
                }
                if (isFalse(destinationTable.containsKey(encodeHexString(packet.getDestinationHash())))) {
                    // This is an unknown destination, and we'll apply
                    // potential ingress limiting. Already known
                    // destinations will have re-announces controlled
                    // by normal announce rate limiting.
                    if (isPathRequestPending(packet.getDestinationHash())) {
                        // The answer to a path request, ours or one we are resolving for
                        // another node, is never held (RNS/Transport.py, inbound()).
                        log.debug("Skipping ingress limit check for {} due to waiting path requests",
                                encodeHexString(packet.getDestinationHash()));
                    } else if (iface.shouldIngressLimit()) {
                        iface.holdAnnounce(packet);
                        return;
                    }
                }

                var localDestination = destinations.stream()
                        .filter(destination -> Arrays.equals(destination.getHash(), packet.getDestinationHash()))
                        .findFirst()
                        .orElse(null);
                if (isNull(localDestination) && validateAnnounce(packet)) {
                    byte[] receivedFrom;
                    if (nonNull(packet.getTransportId())) {
                        receivedFrom = packet.getTransportId();

                        //Check if this is a next retransmission from another node. If it is, we're removing the
                        // announce in question from our pending table
                        if (owner.isTransportEnabled() && announceTable.containsKey(encodeHexString(packet.getDestinationHash()))) {
                            var announceEntry = announceTable.get(encodeHexString(packet.getDestinationHash()));

                            if (packet.getHops() - 1 == announceEntry.getHops()) {
                                log.debug("Heard a local rebroadcast of announce for {}", encodeHexString(packet.getDestinationHash()));
                                announceEntry.setLocalRebroadcasts(announceEntry.getLocalRebroadcasts() + 1);
                                if (announceEntry.getLocalRebroadcasts() >= LOCAL_REBROADCASTS_MAX) {
                                    log.debug("Max local rebroadcasts of announce for {} reached, dropping announce from our table",
                                            encodeHexString(packet.getDestinationHash()));
                                    announceTable.remove(encodeHexString(packet.getDestinationHash()));
                                }
                            }

                            if (packet.getHops() - 1 == announceEntry.getHops() + 1 && announceEntry.getRetries() > 0) {
                                var now = Instant.now();
                                if (now.isBefore(announceEntry.getRetransmitTimeout())) {
                                    log.debug("Rebroadcasted announce for {} has been passed on to another node, no further tries needed",
                                            encodeHexString(packet.getDestinationHash()));
                                    announceTable.remove(encodeHexString(packet.getDestinationHash()));
                                }
                            }
                        }
                    } else {
                        receivedFrom = packet.getDestinationHash();
                    }

                    //Check if this announce should be inserted into announce and destination tables
                    var shouldAdd = false;

                    //First, check that the announce is not for a destination local to this system, and that hops are less than the max
                    if (
                            destinations.stream().noneMatch(destination -> Arrays.equals(destination.getHash(), packet.getDestinationHash()))
                                    && packet.getHops() < PATHFINDER_M + 1
                    ) {
                        var announceEmitted = announceEmitted(packet);

                        var randomBlob = subarray(
                                packet.getData(),
                                KEYSIZE / 8 + NAME_HASH_LENGTH / 8,
                                KEYSIZE / 8 + NAME_HASH_LENGTH / 8 + 10
                        );
                        List<byte[]> randomBlobs = new ArrayList<>();
                        if (destinationTable.containsKey(encodeHexString(packet.getDestinationHash()))) {
                            var hopsEntry = destinationTable.get(encodeHexString(packet.getDestinationHash()));
                            randomBlobs = hopsEntry.getRandomBlobs();

                            //If we already have a path to the announced destination, but the hop count is equal or less, we'll update our tables.
                            if (packet.getHops() <= hopsEntry.getHops()) {
                                var pathTimebase = timebaseFromRandomBlobs(randomBlobs);
                                var unheardBlob = randomBlobs.stream().noneMatch(bytes -> Arrays.equals(bytes, randomBlob));

                                // The announce must be both unheard AND newer than the
                                // path we hold. Without the timebase comparison an
                                // announce carrying a fresh blob but an older emission
                                // timestamp would still displace a newer path
                                // (RNS/Transport.py:2237).
                                if (unheardBlob && announceEmitted > pathTimebase) {
                                    markPathUnknownState(packet.getDestinationHash());
                                    shouldAdd = true;
                                } else if (announceEmitted != pathTimebase) {
                                    shouldAdd = false;
                                } else {
                                    // The same announce arriving again: prefer the
                                    // interface with higher gravity (RNS/Transport.py:2243).
                                    var currentGravity = nonNull(hopsEntry.getInterface())
                                            ? hopsEntry.getInterface().getGravity()
                                            : null;
                                    var announceGravity = nonNull(packet.getReceivingInterface())
                                            ? packet.getReceivingInterface().getGravity()
                                            : null;

                                    if (isNull(currentGravity) || isNull(announceGravity)
                                            || announceGravity <= currentGravity) {
                                        shouldAdd = false;
                                    } else {
                                        log.debug("Replacing path table entry for {} with new announce due to higher gravity ({}->{})",
                                                encodeHexString(packet.getDestinationHash()), currentGravity, announceGravity);
                                        shouldAdd = true;
                                    }
                                }
                            } else {
                                //If an announce arrives with a larger hop count than we already have in the table,
                                // ignore it, unless the path is expired, or the emission timestamp is more recent.
                                var now = Instant.now();
                                var pathExpires = hopsEntry.getExpires();

                                var pathAnnounceEmitted = 0L;
                                for (byte[] pathRandomBlob : randomBlobs) {
                                    pathAnnounceEmitted = Math.max(
                                            pathAnnounceEmitted,
                                            new BigInteger(subarray(pathRandomBlob, 5, 10)).longValue()
                                    );
                                    if (pathAnnounceEmitted > announceEmitted) {
                                        break;
                                    }
                                }

                                //If the path has expired, consider this
                                //announce for adding to the path table.
                                if (now.isAfter(pathExpires)) {
                                    // We also check that the announce is
                                    // different from ones we've already heard,
                                    // to avoid loops in the network
                                    if (randomBlobs.stream().noneMatch(bytes -> Arrays.equals(bytes, randomBlob))) {
                                        // TODO: 11.05.2023 Check that this ^ approach actually works under all circumstances
                                        log.debug("Replacing destination table entry for {} with new announce due to expired path",
                                                encodeHexString(packet.getDestinationHash()));
                                        markPathUnknownState(packet.getDestinationHash());
                                        shouldAdd = true;
                                    } else {
                                        shouldAdd = false;
                                    }
                                } else {
                                    // If the path is not expired, but the emission
                                    // is more recent, and we haven't already heard
                                    // this announce before, update the path table.
                                    if (announceEmitted > pathAnnounceEmitted) {
                                        if (randomBlobs.stream().noneMatch(bytes -> Arrays.equals(bytes, randomBlob))) {
                                            log.debug("Replacing destination table entry for {}  with new announce, since it was more recently emitted",
                                                    encodeHexString(packet.getDestinationHash()));
                                            markPathUnknownState(packet.getDestinationHash());
                                            shouldAdd = true;
                                        } else {
                                            shouldAdd = false;
                                        }
                                    }
                                    // If we have already heard this announce before,
                                    // but the path has been marked as unresponsive
                                    // by a failed communications attempt or similar,
                                    // allow updating the path table to this one.
                                    else if (announceEmitted == pathAnnounceEmitted) {
                                        if (pathIsUnresponsive(packet.getDestinationHash())) {
                                            log.debug("Replacing destination table entry for {} with new announce, since previously tried path was unresponsive",
                                                    encodeHexString(packet.getDestinationHash()));
                                            shouldAdd = true;
                                        } else {
                                            shouldAdd = false;
                                        }
                                    }
                                }
                            }
                        } else {
                            //If this destination is unknown in our table we should add it
                            shouldAdd = true;
                        }

                        if (shouldAdd) {
                            var now = Instant.now();

                            var rateBlocked = false;
                            if (packet.getContext() != PATH_RESPONSE && nonNull(packet.getReceivingInterface().getAnnounceRateTarget())) {
                                if (isFalse(announceRateTable.containsKey(encodeHexString(packet.getDestinationHash())))) {
                                    var rateEntryBuilder = RateEntry.builder()
                                            .last(now)
                                            .rateViolations(0)
                                            .blockedUntil(Instant.EPOCH)
                                            .timestamps(new ArrayList<>() {{
                                                add(now);
                                            }});
                                    announceRateTable.put(encodeHexString(packet.getDestinationHash()), rateEntryBuilder.build());
                                } else {
                                    var rateEntry = announceRateTable.get(encodeHexString(packet.getDestinationHash()));
                                    rateEntry.getTimestamps().add(now);

                                    while (rateEntry.getTimestamps().size() > MAX_RATE_TIMESTAMPS) {
                                        rateEntry.getTimestamps().remove(0);
                                    }

                                    var currentRate = rateEntry.getLast();
                                    if (now.isAfter(rateEntry.getBlockedUntil())) {
                                        if (Duration.between(currentRate, now).toSeconds() < packet.getReceivingInterface().getAnnounceRateTarget()) {
                                            rateEntry.setRateViolations(rateEntry.getRateViolations() + 1);
                                        } else {
                                            rateEntry.setRateViolations(Math.max(0, rateEntry.getRateViolations() - 1));
                                        }

                                        if (rateEntry.getRateViolations() > packet.getReceivingInterface().getAnnounceRateGrace()) {
                                            var rateTarget = packet.getReceivingInterface().getAnnounceRateTarget();
                                            var ratePenalty = packet.getReceivingInterface().getAnnounceRatePenalty();
                                            rateEntry.setBlockedUntil(rateEntry.getLast().plusSeconds(rateTarget).plusSeconds(ratePenalty));
                                            rateBlocked = true;
                                        } else {
                                            rateEntry.setLast(now);
                                        }
                                    } else {
                                        rateBlocked = true;
                                    }
                                }
                            }

                            var retries = 0;
                            var announceHops = packet.getHops();
                            var localRebroadcasts = 0;
                            var blockRebroadcasts = false;
                            var attachedInterface = (ConnectionInterface) null;
                            var expires = (Instant) null;

                            var retransmitTimeout = now.plusMillis((long) (Math.random() * PATHFINDER_RW));

                            if (nonNull(packet.getReceivingInterface().getMode()) && packet.getReceivingInterface().getMode() == MODE_ACCESS_POINT) {
                                expires = now.plusSeconds(AP_PATH_TIME);
                            } else if (nonNull(packet.getReceivingInterface().getMode()) && packet.getReceivingInterface().getMode() == MODE_ROAMING) {
                                expires = now.plusSeconds(ROAMING_PATH_TIME);
                            } else {
                                expires = now.plusSeconds(PATHFINDER_E);
                            }

                            randomBlobs.add(randomBlob);
                            // Bound the list: drop oldest entries once we exceed the cap.
                            // Without this the list grows monotonically (one blob per
                            // unique announce) and is fully serialized on every 12h
                            // savePathTable() dump, which on transport-enabled public
                            // nodes has driven jreticulum.db into multi-GB territory.
                            while (randomBlobs.size() > MAX_RANDOM_BLOBS) {
                                randomBlobs.remove(0);
                            }

                            if ((owner.isTransportEnabled() || fromLocalClient(packet)) && packet.getContext() != PATH_RESPONSE) {
                                //Insert announce into announce table for retransmission

                                if (rateBlocked) {
                                    log.debug("Blocking rebroadcast of announce from {} due to excessive announce rate",
                                            encodeHexString(packet.getDestinationHash()));
                                } else {
                                    if (fromLocalClient(packet)) {
                                        //If the announce is from a local client, it is announced immediately, but only one time.
                                        retransmitTimeout = now;
                                        retries = PATHFINDER_R;
                                    }

                                    announceTable.put(
                                            encodeHexString(packet.getDestinationHash()),
                                            AnnounceEntry.builder()
                                                    .timestamp(now)
                                                    .retransmitTimeout(retransmitTimeout)
                                                    .retries(retries)
                                                    .transportId(receivedFrom)
                                                    .hops(announceHops)
                                                    .packet(packet)
                                                    .localRebroadcasts(localRebroadcasts)
                                                    .blockRebroadcasts(blockRebroadcasts)
                                                    .attachedInterface(attachedInterface)
                                                    .build()
                                    );
                                }
                            }
                            // TODO: 11.05.2023 Check from_local_client once and store result
                            else if (fromLocalClient(packet) && packet.getContext() == PATH_RESPONSE) {
                                //If this is a path response from a local client, check if any external interfaces have pending path requests.
                                if (pendingLocalPathRequests.containsKey(encodeHexString(packet.getDestinationHash()))) {
                                    pendingLocalPathRequests.remove(encodeHexString(packet.getDestinationHash()));
                                    retransmitTimeout = now;
                                    retries = PATHFINDER_R;

                                    announceTable.put(
                                            encodeHexString(packet.getDestinationHash()),
                                            AnnounceEntry.builder()
                                                    .timestamp(now)
                                                    .retransmitTimeout(retransmitTimeout)
                                                    .retries(retries)
                                                    .transportId(receivedFrom)
                                                    .hops(announceHops)
                                                    .packet(packet)
                                                    .localRebroadcasts(localRebroadcasts)
                                                    .blockRebroadcasts(blockRebroadcasts)
                                                    .attachedInterface(attachedInterface)
                                                    .build()
                                    );
                                }
                            }

                            //If we have any local clients connected, we re-transmit the announce to them immediately
                            if (isNotEmpty(localClientInterfaces)) {
                                var announceIdentity = recall(packet.getDestinationHash());
                                var announceDestination = new Destination(announceIdentity, OUT, SINGLE, "unknown", "unknown");
                                announceDestination.setHash(packet.getDestinationHash());
                                announceDestination.setHexHash(encodeHexString(announceDestination.getHash()));
                                var announceContext = NONE;
                                var announceData = packet.getData();

                                // TODO: 11.05.2023 Shouldn't the context be PATH_RESPONSE in the first case here?
                                if (fromLocalClient(packet) && packet.getContext() == PATH_RESPONSE) {
                                    for (ConnectionInterface localClientInterface : localClientInterfaces) {
                                        if (isFalse(localClientInterface.equals(packet.getReceivingInterface()))) {
                                            var newAnnounce = new Packet(
                                                    announceDestination,
                                                    announceData,
                                                    ANNOUNCE,
                                                    announceContext,
                                                    HEADER_2,
                                                    TRANSPORT,
                                                    identity.getHash(),
                                                    localClientInterface
                                            );
                                            newAnnounce.setHops(packet.getHops());
                                            final var _a1 = newAnnounce;
                                            deferredIO.add(_a1::send);
                                        }
                                    }
                                } else {
                                    for (ConnectionInterface localClientInterface : localClientInterfaces) {
                                        if (isFalse(localClientInterface.equals(packet.getReceivingInterface()))) {
                                            var newAnnounce = new Packet(
                                                    announceDestination,
                                                    announceData,
                                                    ANNOUNCE,
                                                    announceContext,
                                                    HEADER_2,
                                                    TRANSPORT,
                                                    identity.getHash(),
                                                    localClientInterface
                                            );
                                            newAnnounce.setHops(packet.getHops());
                                            final var _a2 = newAnnounce;
                                            deferredIO.add(_a2::send);
                                        }
                                    }
                                }
                            }

                            // If we have any waiting discovery path requests for this
                            // destination, answer every interface waiting on it, not just
                            // the first — several peers behind a transport node routinely
                            // ask for the same destination, and the reference batches them
                            // onto one request (RNS/Transport.py:2433-2454). The entry is
                            // removed as it is served, as the reference pops it.
                            var prEntry = discoveryPathRequests.remove(encodeHexString(packet.getDestinationHash()));
                            if (nonNull(prEntry)) {
                                for (ConnectionInterface requestingInterface : prEntry.getRequestingInterfaces()) {
                                    log.debug("Got matching announce, answering waiting discovery path request for {} on {}",
                                            encodeHexString(packet.getDestinationHash()), requestingInterface.getInterfaceName()
                                    );
                                    var announceIdentity = recall(packet.getDestinationHash());
                                    var announceDestination = new Destination(announceIdentity, OUT, SINGLE, "unknown", "unknown");
                                    announceDestination.setHash(packet.getDestinationHash());
                                    announceDestination.setHexHash(encodeHexString(announceDestination.getHash()));
                                    var announceData = packet.getData();

                                    var newAnnounce = new Packet(
                                            announceDestination,
                                            announceData,
                                            ANNOUNCE,
                                            PATH_RESPONSE,
                                            HEADER_2,
                                            TRANSPORT,
                                            identity.getHash(),
                                            requestingInterface
                                    );
                                    newAnnounce.setHops(packet.getHops());
                                    final var _a3 = newAnnounce;
                                    deferredIO.add(_a3::send);
                                }
                            }

                            var destinationTableEntry = Hops.builder()
                                    .timestamp(now)
                                    .via(receivedFrom)
                                    .hops(announceHops)
                                    .expires(expires)
                                    .randomBlobs(randomBlobs)
                                    .anInterface(packet.getReceivingInterface())
                                    .packet(packet)
                                    .build();
                            destinationTable.put(
                                    encodeHexString(packet.getDestinationHash()),
                                    destinationTableEntry
                            );
                            log.debug(
                                    "Destination {} is now {} hops away via {} on {}",
                                    encodeHexString(packet.getDestinationHash()),
                                    announceHops,
                                    encodeHexString(receivedFrom),
                                    packet.getReceivingInterface()
                            );

                            //If the receiving interface is a tunnel, we add the announce to the tunnels table
                            if (
                                    nonNull(packet.getReceivingInterface().getTunnelId())
                                            && tunnels.containsKey(encodeHexString(packet.getReceivingInterface().getTunnelId()))
                            ) {
                                var tunnelEntry = tunnels.get(encodeHexString(packet.getReceivingInterface().getTunnelId()));
                                var paths = tunnelEntry.getTunnelPaths();
                                paths.put(encodeHexString(packet.getDestinationHash()), destinationTableEntry);
                                expires = Instant.now().plusSeconds(DESTINATION_TIMEOUT);
                                tunnelEntry.setExpires(expires);
                                log.debug(
                                        "Path to {} associated with tunnel {}.",
                                        encodeHexString(packet.getDestinationHash()),
                                        encodeHexString(packet.getReceivingInterface().getTunnelId())
                                );
                            }

                            // Call externally registered callbacks from apps
                            // wanting to know when an announce arrives.
                            // Callbacks are deferred to run AFTER jobsLock is released to avoid
                            // holding the lock while application code runs (e.g. creating links).
                            for (AnnounceHandler handler : announceHandlers) {
                                try {
                                    //Check that the announced destination matches the handlers aspect filter
                                    var executeCallback = false;
                                    var announceIdentity = recall(packet.getDestinationHash());
                                    if (isNull(handler.getAspectFilter())) {
                                        //If the handlers aspect filter is set to None, we execute the callback in all cases
                                        executeCallback = true;
                                    } else {
                                        var handlerExpectedHash = hashFromNameAndIdentity(handler.getAspectFilter(), announceIdentity);
                                        if (Arrays.equals(packet.getDestinationHash(), handlerExpectedHash)) {
                                            executeCallback = true;
                                        }
                                    }

                                    // If this is a path response, check whether the
                                    // # handler wants to receive it.
                                    if (packet.getContext() == PATH_RESPONSE) {
                                        if (isNotTrue(handler.receivePathResponses())) {
                                            executeCallback = false;
                                        }
                                    }

                                    if (executeCallback) {
                                        // Capture all data needed by the callback while still holding jobsLock,
                                        // then defer the actual invocation to after the lock is released.
                                        final AnnounceHandler _handler = handler;
                                        final byte[] _destHash = packet.getDestinationHash();
                                        final Identity _identity = announceIdentity;
                                        final byte[] _appData = recallAppData(packet.getDestinationHash());
                                        final byte[] _pktHash = packet.getPacketHash();
                                        final boolean _isPathResponse = packet.getContext() == PATH_RESPONSE;
                                        deferredIO.add(() -> {
                                            try {
                                                _handler.receivedAnnounce(_destHash, _identity, _appData, _pktHash, _isPathResponse);
                                            } catch (Exception e) {
                                                log.error("Error while processing external announce callback.", e);
                                            }
                                        });
                                    }
                                } catch (Exception e) {
                                    log.error("Error while processing external announce callback.", e);
                                }
                            }
                        }
                    }
                }
            }

            //Handling for link requests to local destinations
            else if (packet.getPacketType() == LINKREQUEST) {
                if (isNull(packet.getTransportId()) || Arrays.equals(packet.getTransportId(), identity.getHash())) {
                    Destination linkRequestDest = null;
                    for (Destination destination : destinations) {
                        if (
                                Arrays.equals(destination.getHash(), packet.getDestinationHash())
                                        && destination.getType() == packet.getDestinationType()
                        ) {
                            packet.setDestination(destination);
                            linkRequestDest = destination;
                            break;
                        }
                    }
                    if (linkRequestDest != null && clampInboundLinkRequest(packet)) {
                        // Release jobsLock before dispatch to prevent ABBA deadlock:
                        // destination.receive() on a link request triggers Link establishment
                        // which may acquire channel.lock, while channel.send() holds channel.lock
                        // and spins for jobsLock (in outbound()).
                        jobsLock.unlock();
                        linkRequestDest.receive(packet);
                    }
                }
            }

            //Handling for local data packets
            else if (packet.getPacketType() == DATA) {
                if (packet.getDestinationType() == LINK) {
                    Link dataLink = null;
                    for (Link link : activeLinks) {
                        if (Arrays.equals(link.getLinkId(), packet.getDestinationHash())) {
                            packet.setDestination(link);
                            dataLink = link;
                            break;
                        }
                    }
                    if (dataLink != null) {
                        // Release jobsLock before calling link.receive() to prevent ABBA deadlock:
                        // inbound holds jobsLock and blocks on channel.lock (inside channel.receive()),
                        // while channel.send() holds channel.lock and spins for jobsLock (in outbound()).
                        jobsLock.unlock();
                        dataLink.receive(packet);
                    }
                } else {
                    Destination dataDest = null;
                    for (Destination destination : destinations) {
                        if (
                                Arrays.equals(destination.getHash(), packet.getDestinationHash())
                                        && destination.getType() == packet.getDestinationType()
                        ) {
                            packet.setDestination(destination);
                            dataDest = destination;
                            break;
                        }
                    }
                    if (dataDest != null) {
                        // Release jobsLock before dispatch to prevent ABBA deadlock:
                        // destination.receive() may acquire other locks (channel.lock, etc.)
                        // while outbound() holds channel.lock and spins for jobsLock.
                        jobsLock.unlock();
                        dataDest.receive(packet);

                        if (dataDest.getProofStrategy() == PROVE_ALL) {
                            packet.prove(null);
                        } else if (dataDest.getProofStrategy() == PROVE_APP) {
                            if (nonNull(dataDest.getCallbacks().getProofRequested())) {
                                try {
                                    if (dataDest.getCallbacks().getProofRequested().apply(packet)) {
                                        packet.prove(null);
                                    }
                                } catch (Exception e) {
                                    log.error("Error while executing proof request callback.", e);
                                }
                            }
                        }
                    }
                }
            }

            //Handling for proofs and link-request proofs
            else if (packet.getPacketType() == PROOF) {
                if (packet.getContext() == LRPROOF) {
                    // This is a link request proof, check if it needs to be transported
                    if (
                            (owner.isTransportEnabled() || forLocalClientLink || fromLocalClient)
                                    && linkTable.containsKey(encodeHexString(packet.getDestinationHash()))
                    ) {
                        var linkEntry = linkTable.get(encodeHexString(packet.getDestinationHash()));
                        if (packet.getHops() == linkEntry.getRemainingHops()) {
                            if (Objects.equals(packet.getReceivingInterface(), linkEntry.getNextHopInterface())) {
                                try {
                                    //if (getLength(packet.getData()) == (SIGLENGTH / 8 + ECPUBSIZE / 2)) {
                                    if (
                                            (getLength(packet.getData()) == (SIGLENGTH / 8 + ECPUBSIZE / 2)
                                            || getLength(packet.getData()) == SIGLENGTH / 8 + ECPUBSIZE / 2 + LINK_MTU_SIZE)
                                    ) {
                                        var peerPubBytes = subarray(
                                                packet.getData(),
                                                SIGLENGTH / 8,
                                                SIGLENGTH / 8 + ECPUBSIZE / 2
                                        );
                                        var peerIdentity = recall(linkEntry.getDestinationHash());
                                        var peerSigPubBytes = subarray(peerIdentity.getPublicKey(), ECPUBSIZE / 2, ECPUBSIZE);

                                        // Include signalling bytes in signed data for extended-size proofs
                                        byte[] sb = new byte[0];
                                        if (getLength(packet.getData()) == SIGLENGTH / 8 + ECPUBSIZE / 2 + LINK_MTU_SIZE) {
                                            var confirmedMtu = io.reticulum.link.Link.mtuFromLpPacket(packet.getData());
                                            var mode = io.reticulum.link.Link.modeFromLpPacket(packet.getData());
                                            sb = io.reticulum.link.Link.signallingBytes(
                                                    confirmedMtu != null ? confirmedMtu : MTU,
                                                    mode
                                            );
                                        }
                                        var signedData = concatArrays(packet.getDestinationHash(), peerPubBytes, peerSigPubBytes, sb);
                                        var signature = subarray(packet.getData(), 0, SIGLENGTH / 8);

                                        if (peerIdentity.validate(signature, signedData)) {
                                            log.debug("Link request proof validated for transport via {}", linkEntry.getReceivingInterface().getInterfaceName());
                                            var dataPacket = DataPacketConverter.fromBytes(packet.getRaw());
                                            dataPacket.getHeader().setHops((byte) packet.getHops());
                                            linkEntry.setValidated(true);
                                            final var _lrpIface = linkEntry.getReceivingInterface();
                                            final var _lrpRaw = DataPacketConverter.toBytes(dataPacket);
                                            deferredIO.add(() -> transmit(_lrpIface, _lrpRaw));
                                        } else {
                                            log.debug("Invalid link request proof in transport for link {}, dropping proof.",
                                                    encodeHexString(packet.getDestinationHash()));
                                        }
                                    }
                                } catch (Exception e) {
                                    log.error("Error while transporting link request proof.", e);
                                }
                            } else {
                                log.debug("Received link request proof on wrong interface, not transporting it");
                            }
                        }
                    } else {
                        //Check if we can deliver it to a local pending link
                        for (Link link : pendingLinks) {
                            if (Arrays.equals(link.getLinkId(), packet.getDestinationHash())) {
                                // We need to also allow an expected hops value of
                                // PATHFINDER_M, since in some cases, the number of hops
                                // to the destination will be unknown at link creation
                                // time. The real chance of this occuring is likely to be
                                // extremely small, and this allowance could probably
                                // be discarded without major issues, but it is kept
                                // for now to ensure backwards compatibility.

                                if (packet.getHops() != link.getExpectedHops()
                                        && link.getStatus() == LinkStatus.PENDING
                                        && ALLOW_LINK_PATH_REBALANCE) {
                                    rebalanceLinkPath(link, packet);
                                }

                                if ((packet.getHops() <= link.getExpectedHops()) || (link.getExpectedHops() == TransportConstant.PATHFINDER_M)) {
                                    // Add this packet to the filter hashlist if we
                                    // have determined that it's actually destined
                                    // for this system, and then validate the proof
                                    packetHashList.add(encodeHexString(packet.getHash()));
                                    link.validateProof(packet);
                                }
                            }
                        }
                    }
                } else if (packet.getContext() == RESOURCE_PRF) {
                    Link resourceLink = null;
                    for (Link link : activeLinks) {
                        if (Arrays.equals(link.getLinkId(), packet.getDestinationHash())) {
                            resourceLink = link;
                            break;
                        }
                    }
                    if (resourceLink != null) {
                        jobsLock.unlock(); // same deadlock risk as DATA/LINK dispatch
                        resourceLink.receive(packet);
                    }
                } else {
                    if (packet.getDestinationType() == LINK) {
                        for (Link link : activeLinks) {
                            if (Arrays.equals(link.getLinkId(), packet.getDestinationHash())) {
                                packet.setDestination(link);
                            }
                        }
                    }

                    var proofHash = getLength(packet.getData()) == EXPL_LENGTH
                            ? subarray(packet.getData(), 0, HASHLENGTH / 8)
                            : null;

                    //Check if this proof needs to be transported
                    if (
                            (owner.isTransportEnabled() || fromLocalClient || proofForLocalClient)
                                    && reverseTable.containsKey(encodeHexString(packet.getDestinationHash()))
                    ) {
                        var reverseEntry = reverseTable.remove(encodeHexString(packet.getDestinationHash()));
                        if (Objects.equals(packet.getReceivingInterface(), reverseEntry.getOutboundInterface())) {
                            log.debug("Proof received on correct interface, transporting it via {}",
                                    reverseEntry.getReceivingInterface().getInterfaceName());
                            var dataPacket = DataPacketConverter.fromBytes(packet.getRaw());
                            dataPacket.getHeader().setHops((byte) packet.getHops());
                            //transmit(reverseEntry.getOutboundInterface(), DataPacketConverter.toBytes(dataPacket));
                            final var _proofIface = reverseEntry.getReceivingInterface();
                            final var _proofRaw = DataPacketConverter.toBytes(dataPacket);
                            deferredIO.add(() -> transmit(_proofIface, _proofRaw));
                        } else {
                            log.debug("Proof received on wrong interface, not transporting it.");
                        }
                    }

                    // validateProofPacket() fires delivery callbacks → Channel.packetTxOp()
                    // → channel.lock.lock() (blocking).  Calling it while holding jobsLock
                    // creates a classic ABBA deadlock with any thread that holds channel.lock
                    // and spins for jobsLock in outbound().  Defer to deferredIO instead.
                    final var _proofPacket = packet;
                    for (PacketReceipt receipt : receipts) {
                        if (nonNull(proofHash) && !Arrays.equals(receipt.getHash(), proofHash)) {
                            continue; // skip non-matching receipts for explicit proofs
                        }
                        final PacketReceipt _receipt = receipt;
                        deferredIO.add(() -> {
                            if (_receipt.validateProofPacket(_proofPacket)) {
                                receipts.remove(_receipt);
                            }
                        });
                    }
                }
            }
        }

        } finally {
            // Unlock BEFORE logging: log.warn() allocates (string format + autoboxing) and can
            // itself throw OutOfMemoryError under heap pressure, which would skip unlock() and
            // leak the lock forever. Capture timing into primitives first, release the lock,
            // then log.
            long inboundHeldMs = System.currentTimeMillis() - inboundLockAcquiredAt;
            if (jobsLock.isHeldByCurrentThread()) {
                jobsLock.unlock();
            }
            if (inboundHeldMs > 200) {
                log.warn("inbound() held jobsLock for {}ms (thread={})", inboundHeldMs, Thread.currentThread().getName());
            }
            // Flush deferred I/O AFTER releasing jobsLock to prevent ABBA deadlock:
            // processOutgoing → channel.send acquires channel.lock; if jobsLock were still
            // held here, and another thread held channel.lock while spinning for jobsLock,
            // we would deadlock.
            for (Runnable io : deferredIO) {
                try { io.run(); } catch (Exception e) { log.error("Error in deferred inbound I/O", e); }
            }
        }
    }

    // TODO: 12.05.2023 подлежит рефакторингу. (subject to refactoring)
    public boolean outbound(@NonNull final Packet packet) {
        var outboundSpinStart = System.currentTimeMillis();
        var waitBudgetMs = jobsLockSuspectedLeaked.get()
                ? OUTBOUND_LOCK_TIMEOUT_DEGRADED_MS
                : OUTBOUND_LOCK_TIMEOUT_MS;

        while (isFalse(jobsLock.tryLock())) {
            try {
                MILLISECONDS.sleep(5);
            } catch (InterruptedException e) {
                log.debug("sleep interrupted: {}", e);
                Thread.currentThread().interrupt();
                return false;
            }
            if (Thread.currentThread().isInterrupted()) {
                return false;
            }
            long outboundWaitedMs = System.currentTimeMillis() - outboundSpinStart;

            // Give up rather than wait forever. The reference blocks indefinitely on
            // its jobs_lock, which is safe there because Python's `with` always
            // releases it. Java's finally does not offer that guarantee: an
            // OutOfMemoryError can abort at an arbitrary bytecode index — including
            // during the deoptimisation that materialises scalar-replaced objects —
            // and leave the lock held by a thread that has since gone back to its
            // pool. Observed in production: a node OOMed, a scheduler thread kept
            // jobsLock while idle, and every outbound() here spun for ten hours until
            // the node was killed. Dropping packets degrades the node; spinning
            // forever ends it.
            if (outboundWaitedMs > waitBudgetMs) {
                if (jobsLockSuspectedLeaked.compareAndSet(false, true)) {
                    log.error("outbound() gave up after {}ms waiting for jobsLock — it appears "
                                    + "to be leaked. Holder: {}. Dropping outbound packets and "
                                    + "retrying briefly until it is released.",
                            outboundWaitedMs, jobsLock);
                }

                return false;
            }
            if (outboundWaitedMs > 1000 && outboundWaitedMs % 5000 < 10) {
                log.warn("outbound() spin-waited {}ms for jobsLock; lock state: {}", outboundWaitedMs, jobsLock);
            }
            // At 30s intervals, log the full stack trace of the lock holder for root-cause diagnosis.
            if (outboundWaitedMs > 30_000 && outboundWaitedMs % 30_000 < 10) {
                String holderDesc = jobsLock.toString();
                Thread.getAllStackTraces().forEach((t, frames) -> {
                    if (holderDesc.contains(t.getName())) {
                        StringBuilder sb = new StringBuilder();
                        for (StackTraceElement f : frames) sb.append("\n  at ").append(f);
                        log.warn("outbound() spin-waited {}ms — lock holder '{}' stack trace:{}", outboundWaitedMs, t.getName(), sb);
                    }
                });
            }
        }

        if (jobsLockSuspectedLeaked.compareAndSet(true, false)) {
            log.warn("jobsLock is available again — resuming normal outbound processing");
        }

        var sent = false;
        var lockAcquiredAt = System.currentTimeMillis();
        try {
            var outboundTime = Instant.now();

        var generateReceipt = packet.isCreateReceipt()
                // Only generate receipts for DATA packets
                && packet.getPacketType() == DATA
                // Don't generate receipts for PLAIN destinations
                && packet.getDestination().getType() != PLAIN
                //Don't generate receipts for link-related packets
                && isFalse(packet.getContext().getValue() >= KEEPALIVE.getValue() && packet.getContext().getValue() <= LRPROOF.getValue())
                // Don't generate receipts for resource packets
                && isFalse(packet.getContext().getValue() >= RESOURCE.getValue() && packet.getContext().getValue() <= RESOURCE_RCL.getValue());

        var packetSent = (Consumer<Packet>) p -> {
            p.setSent(true);
            p.setSentAt(Instant.now());

            if (generateReceipt) {
                p.setReceipt(new PacketReceipt(p));
                receipts.add(p.getReceipt());
            }

            // TODO: Enable when caching has been redesigned
            //cache(packet, false);
        };

        //Check if we have a known path for the destination in the path table
        if (
                packet.getPacketType() != ANNOUNCE
                        && packet.getDestination().getType() != PLAIN
                        && packet.getDestination().getType() != GROUP
                        && destinationTable.containsKey(encodeHexString(packet.getDestinationHash()))
        ) {
            var hopsEntry = destinationTable.get(encodeHexString(packet.getDestinationHash()));
            var outboundInterface = hopsEntry.getInterface();

            //If there's more than one hop to the destination, and we know
            // a path, we insert the packet into transport by adding the next
            // transport nodes address to the header, and modifying the flags.
            // This rule applies both for "normal" transport, and when connected
            // to a local shared Reticulum instance.
            if (hopsEntry.getHops() > 1) {
                if (packet.getHeaderType() == HEADER_1) {
                    //Insert packet into transport
                    var dataPacket = DataPacketConverter.fromBytes(packet.getRaw());
                    dataPacket.getHeader().getFlags().setHeaderType(HEADER_2);
                    dataPacket.getHeader().getFlags().setPropagationType(TRANSPORT);
                    dataPacket.getAddresses().setHash2(dataPacket.getAddresses().getHash1());
                    dataPacket.getAddresses().setHash1(hopsEntry.getVia());
                    packetSent.accept(packet);
                    transmit(outboundInterface, DataPacketConverter.toBytes(dataPacket));
                    hopsEntry.setTimestamp(outboundTime);
                    sent = true;
                }
            }

            // In the special case where we are connected to a local shared
            // Reticulum instance, and the destination is one hop away, we
            // also add transport headers to inject the packet into transport
            // via the shared instance. Normally a packet for a destination
            // one hop away would just be broadcast directly, but since we
            // are "behind" a shared instance, we need to get that instance
            // to transport it onto the network.
            else if (hopsEntry.getHops() == 1 && owner.isConnectedToSharedInstance()) {
                if (packet.getHeaderType() == HEADER_1) {
                    //Insert packet into transport
                    var dataPacket = DataPacketConverter.fromBytes(packet.getRaw());
                    dataPacket.getHeader().getFlags().setHeaderType(HEADER_2);
                    dataPacket.getHeader().getFlags().setPropagationType(TRANSPORT);
                    dataPacket.getAddresses().setHash2(dataPacket.getAddresses().getHash1());
                    dataPacket.getAddresses().setHash1(hopsEntry.getVia());
                    packetSent.accept(packet);
                    transmit(outboundInterface, DataPacketConverter.toBytes(dataPacket));
                    hopsEntry.setTimestamp(outboundTime);
                    sent = true;
                }
            }

            // If none of the above applies, we know the destination is
            // directly reachable, and also on which interface, so we
            // simply transmit the packet directly on that one.
            else {
                packetSent.accept(packet);
                transmit(outboundInterface, packet.getRaw());
                sent = true;
            }
        }

        // If we don't have a known path for the destination, we'll
        // broadcast the packet on all outgoing interfaces, or
        // just the relevant interface if the packet has an attached
        // interface, or belongs to a link.
        else {
            var storedHash = false;
            for (ConnectionInterface anInterface : interfaces) {
                if (anInterface.OUT()) {
                    var shouldTransmit = true;

                    if (packet.getDestination().getType() == LINK) {
                        if (((Link) packet.getDestination()).getStatus() == CLOSED) {
                            shouldTransmit = false;
                        }
                        if (isFalse(Objects.equals(anInterface, ((Link) packet.getDestination()).getAttachedInterface()))) {
                            shouldTransmit = false;
                        }
                    }

                    if (nonNull(packet.getAttachedInterface())
                            && isFalse(Objects.equals(anInterface, packet.getAttachedInterface()))) {
                        shouldTransmit = false;
                    }

                    if (packet.getPacketType() == ANNOUNCE) {
                        if (isNull(packet.getAttachedInterface())) {
                            // Mirrors the branch order of RNS/Transport.py:1458-1517.
                            // Both of these are needed by every branch below, so they
                            // are resolved once rather than per branch.
                            var fromInterface = nextHopInterface(packet.getDestinationHash());
                            var localDestination = destinations.stream()
                                    .filter(destination -> Arrays.equals(destination.getHash(), packet.getDestinationHash()))
                                    .findFirst()
                                    .orElse(null);

                            var gate = announceModeGate(anInterface, fromInterface, nonNull(localDestination));
                            if (nonNull(gate)) {
                                log.debug("Blocking announce broadcast on {}: {}",
                                        anInterface.getInterfaceName(), gate);
                                shouldTransmit = false;
                            } else if (anInterface.getMode() == MODE_ACCESS_POINT
                                    || anInterface.getMode() == MODE_INTERNAL
                                    || anInterface.getMode() == MODE_ROAMING
                                    || anInterface.getMode() == MODE_BOUNDARY) {
                                // Permitted by the mode gate above; no announce cap applies
                            } else {
                                // Currently, annouces originating locally are always
                                // allowed, and do not conform to bandwidth caps.
                                // TODO: Rethink whether this is actually optimal.
                                if (packet.getHops() > 0) {
                                    if (isNull(anInterface.getAnnounceCap())) {
                                        anInterface.setAnnounceCap(ANNOUNCE_CAP);
                                    }
                                    if (isNull(anInterface.getAnnounceAllowedAt())) {
                                        anInterface.setAnnounceAllowedAt(Instant.EPOCH);
                                    }

                                    var queuedAnnounces = isNotEmpty(anInterface.getAnnounceQueue());
                                    if (isFalse(queuedAnnounces) && outboundTime.isAfter(anInterface.getAnnounceAllowedAt())) {
                                        var txTime = packet.getRaw().length * 8 / anInterface.getBitrate();
                                        var waitTime = txTime / anInterface.getAnnounceCap();
                                        anInterface.setAnnounceAllowedAt(outboundTime.plusSeconds((long) waitTime));
                                    } else {
                                        shouldTransmit = false;
                                        if (isFalse(anInterface.getAnnounceQueue().size() >= MAX_QUEUED_ANNOUNCES)) {
                                            var shouldQueue = true;

                                            var alreadyQueued = false;
                                            AnnounceQueueEntry existingEntry = null;
                                            for (AnnounceQueueEntry e : announceQueue) {
                                                if (Arrays.equals(e.getDestination(), packet.getDestinationHash())) {
                                                    alreadyQueued = true;
                                                    existingEntry = e;
                                                }
                                            }

                                            var emissionTimestamp = announceEmitted(packet);
                                            if (alreadyQueued) {
                                                shouldQueue = false;

                                                if (emissionTimestamp > existingEntry.getEmitted()) {
                                                    existingEntry.setTime(outboundTime);
                                                    existingEntry.setHops(packet.getHops());
                                                    existingEntry.setEmitted(emissionTimestamp);
                                                    existingEntry.setRaw(packet.getRaw());
                                                }
                                            }

                                            if (shouldQueue) {
                                                var entry = AnnounceQueueEntry.builder()
                                                        .destination(packet.getDestinationHash())
                                                        .time(outboundTime)
                                                        .hops(packet.getHops())
                                                        .emitted(emissionTimestamp)
                                                        .raw(packet.getRaw())
                                                        .build();

                                                queuedAnnounces = isNotEmpty(anInterface.getAnnounceQueue());
                                                anInterface.getAnnounceQueue().add(entry);

                                                var waitTime = Math.max(Duration.between(Instant.now(), anInterface.getAnnounceAllowedAt()).toMillis(), 0);
                                                if (isFalse(queuedAnnounces)) {
                                                    Executors.defaultThreadFactory().newThread(anInterface::processAnnounceQueue).start();
                                                }
                                                log.debug(
                                                        "Added announce to queue (height {}) on {} for processing in {} ms",
                                                        CollectionUtils.size(anInterface.getAnnounceQueue()),
                                                        anInterface.getInterfaceName(),
                                                        waitTime
                                                );
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (shouldTransmit) {
                        if (isFalse(storedHash)) {
                            packetHashList.add(encodeHexString(packet.getPacketHash()));
                            storedHash = true;
                        }

                        // TODO: Re-evaluate potential for blocking
                        // def send_packet():
                        //     Transport.transmit(interface, packet.raw)
                        // thread = threading.Thread(target=send_packet)
                        // thread.daemon = True
                        // thread.start()

                        transmit(anInterface, packet.getRaw());

                        if (packet.getPacketType() == ANNOUNCE) {
                            anInterface.sentAnnounce();
                        }
                        packetSent.accept(packet);
                        sent = true;
                    }
                }
            }
        }

            return sent;
        } catch (Exception e) {
            log.error("Exception in outbound() for packet type={} context={}: ",
                    packet.getPacketType(), packet.getContext(), e);
            throw e;
        } finally {
            // Unlock BEFORE logging: log.warn() allocates (string format + autoboxing) and can
            // itself throw OutOfMemoryError under heap pressure, which would skip unlock() and
            // leak the lock forever. Capture timing into primitives first, release the lock,
            // then log.
            long heldMs = System.currentTimeMillis() - lockAcquiredAt;
            jobsLock.unlock();
            if (heldMs > 200) {
                log.warn("outbound() held jobsLock for {}ms (thread={}, pkt={})",
                        heldMs, Thread.currentThread().getName(),
                        packet.getPacketType());
            }
        }
    }

    /**
     * @param destinationHash A destination hash as byte[].
     * @return The destination hash as byte[] for the next hop to the specified destination, or null if unknown.
     */
    public byte[] nextHop(byte[] destinationHash) {
        return Optional.ofNullable(destinationTable.get(encodeHexString(destinationHash)))
                .map(Hops::getVia)
                .orElse(null);
    }

    /**
     * @param destinationHash A destination hash as byte[].
     * @return The interface for the next hop to the specified destination, or null if the interface is unknown.
     */
    public ConnectionInterface nextHopInterface(byte[] destinationHash) {
        return Optional.ofNullable(destinationTable.get(encodeHexString(destinationHash)))
                .map(Hops::getInterface)
                .orElse(null);
    }

    private Integer nextHopInterfaceBitrate(byte[] destinationHash) {
        var nextHopInterface = nextHopInterface(destinationHash);

        return nonNull(nextHopInterface) ? nextHopInterface.getBitrate() : null;
    }

    /**
     * Seconds required to transmit one bit over the next-hop interface.
     * <p>
     * This used to be {@code 1 / bitrate} in integer arithmetic, which is 0 for
     * every bitrate above 1 bit/s. Every timeout derived from it therefore
     * ignored link speed entirely — {@link #firstHopTimeout} collapsed to a flat
     * {@code DEFAULT_PER_HOP_TIMEOUT}, which is far too short to establish a
     * link over a slow radio interface.
     */
    private Double nextHopPerBitLatency(byte[] destinationHash) {
        var nextHopInterfaceBitrate = nextHopInterfaceBitrate(destinationHash);

        return nonNull(nextHopInterfaceBitrate) && nextHopInterfaceBitrate > 0
                ? 1.0 / nextHopInterfaceBitrate
                : null;
    }

    /** Seconds required to transmit one byte over the next-hop interface. */
    private Double nextHopPerByteLatency(byte[] destinationHash) {
        var perBitLatency = nextHopPerBitLatency(destinationHash);

        return nonNull(perBitLatency) ? perBitLatency * 8 : null;
    }

    /**
     * Time to allow for the first hop towards a destination, in
     * <b>milliseconds</b>: one MTU across the next-hop interface plus the
     * per-hop grace.
     *
     * @param destinationHash A Destination object's Hash property
     *
     * @return milliseconds
     */
    public int firstHopTimeout(byte[] destinationHash) {
        return firstHopTimeoutForLatency(nextHopPerByteLatency(destinationHash));
    }

    /**
     * The first hop timeout formula, split out so it can be exercised without a
     * running Transport.
     *
     * @param perByteLatency seconds per byte on the next-hop interface, or null
     * @return timeout in milliseconds
     */
    public static int firstHopTimeoutForLatency(final Double perByteLatency) {
        return nonNull(perByteLatency)
                ? (int) Math.round(MTU * perByteLatency * 1_000) + DEFAULT_PER_HOP_TIMEOUT
                : DEFAULT_PER_HOP_TIMEOUT;
    }

    /**
     * Seconds per byte for a given interface bitrate, or null if unknown.
     *
     * @param bitrate interface bitrate in bits per second, or null if unknown
     * @return seconds per byte, or null if the bitrate is unknown or not positive
     */
    public static Double perByteLatency(final Integer bitrate) {
        return nonNull(bitrate) && bitrate > 0 ? 8.0 / bitrate : null;
    }

    /**
     * Decides whether an announce may be broadcast out of one interface, given
     * the interface its destination's next hop lies on.
     * <p>
     * Mirrors the branch chain at {@code RNS/Transport.py:1458-1517}, in the same
     * order — the order matters, since several conditions overlap.
     *
     * @param outInterface     the interface the announce would go out on
     * @param fromInterface    the next-hop interface towards the destination, or null
     * @param localDestination whether the announce is for an instance-local destination
     * @return null if the announce may be transmitted, otherwise the reason it is blocked
     */
    public static String announceModeGate(
            final ConnectionInterface outInterface,
            final ConnectionInterface fromInterface,
            final boolean localDestination
    ) {
        if (isFalse(localDestination) && isNull(fromInterface)) {
            return "next hop interface doesn't exist";
        }

        if (isFalse(localDestination)
                && isFalse(outInterface.isAnnouncesFromInternal())
                && fromInterface.getMode() == MODE_INTERNAL) {
            return "internal-mode next hop interface";
        }

        if (outInterface.getMode() == MODE_ACCESS_POINT) {
            return "AP mode";
        }

        if (isFalse(localDestination) && outInterface.getMode() == MODE_INTERNAL) {
            if (isNull(fromInterface.getMode())) {
                return "next hop interface has no mode configured";
            }
            if (Boolean.TRUE.equals(fromInterface.getAnnouncesToInternal())) {
                return null;
            }
            if (fromInterface.getMode() == MODE_BOUNDARY) {
                return "boundary-mode next-hop interface";
            }

            return null;
        }

        if (outInterface.getMode() == MODE_ROAMING) {
            if (localDestination) {
                return null;
            }
            if (isNull(fromInterface.getMode())) {
                return "next hop interface has no mode configured";
            }
            if (fromInterface.getMode() == MODE_ROAMING) {
                return "roaming-mode next-hop interface";
            }
            if (fromInterface.getMode() == MODE_BOUNDARY) {
                return "boundary-mode next-hop interface";
            }

            return null;
        }

        if (outInterface.getMode() == MODE_BOUNDARY) {
            if (localDestination) {
                return null;
            }
            if (isNull(fromInterface.getMode())) {
                return "next hop interface has no mode configured";
            }
            if (fromInterface.getMode() == MODE_ROAMING) {
                return "roaming-mode next-hop interface";
            }

            return null;
        }

        return null;
    }

    /**
     * Largest frame the next-hop interface towards a destination can carry, or
     * null when that interface does not declare one.
     * <p>
     * Only interfaces that autoconfigure or fix their MTU report a value; for
     * anything else the link stays at the Reticulum default
     * ({@code RNS/Transport.py:3173}).
     */
    /**
     * Clamp a relayed link request's MTU signalling to what this hop can carry
     * end to end, rewriting the outgoing packet's data.
     * <p>
     * Mirrors {@code RNS/Transport.py:2062-2087}. A transport node sits between
     * two interfaces that may have very different widths, so the advertised MTU
     * has to come down to the narrower of the two before it is passed on —
     * otherwise the far end negotiates an MTU this hop cannot forward.
     * <p>
     * One deliberate deviation: where the previous hop declares no hardware MTU,
     * the reference evaluates {@code min(nh_mtu, None)}, which raises and drops
     * the request. Here that case simply clamps to the next-hop MTU, which is
     * evidently the intent.
     *
     * @return true if the packet should be forwarded, false if it was dropped
     */
    private boolean clampRelayedLinkRequest(Packet packet, DataPacket outgoing, ConnectionInterface outboundInterface) {
        var pathMtu = Link.mtuFromLrPacket(outgoing.getData());
        if (isNull(pathMtu) || pathMtu == 0) {
            return true;
        }
        var mode = Link.modeFromLrPacket(outgoing.getData());

        var prevHopMtu = nonNull(packet.getReceivingInterface())
                ? packet.getReceivingInterface().getHwMtu()
                : null;
        var nextHopMtu = nonNull(outboundInterface) ? outboundInterface.getHwMtu() : null;

        if (isNull(nextHopMtu)) {
            log.debug("No next-hop HW MTU, disabling link MTU upgrade");
            outgoing.setData(Link.withoutMtuSignalling(outgoing.getData()));

            return true;
        }
        if (isFalse(outboundInterface.isAutoconfigureMtu()) && isFalse(outboundInterface.isFixedMtu())) {
            log.debug("Outbound interface doesn't support MTU autoconfiguration, disabling link MTU upgrade");
            outgoing.setData(Link.withoutMtuSignalling(outgoing.getData()));

            return true;
        }

        if (nextHopMtu < pathMtu || (nonNull(prevHopMtu) && prevHopMtu < pathMtu)) {
            var clampedMtu = nonNull(prevHopMtu) ? Math.min(nextHopMtu, prevHopMtu) : nextHopMtu;
            try {
                outgoing.setData(Link.withClampedMtu(outgoing.getData(), clampedMtu, mode));
                log.debug("Clamping link MTU to {}", clampedMtu);
            } catch (Exception e) {
                log.debug("Dropping link request packet: {}", e.getMessage());
                if (nonNull(packet.getReceivingInterface())) {
                    packet.getReceivingInterface().protocolViolation("Undecodable path MTU signalling bytes");
                }

                return false;
            }
        }

        return true;
    }

    /**
     * Add a requester to a path request already in flight, so it is answered
     * along with the peer that started the search.
     */
    private void batchOntoWaitingPathRequest(
            PathRequestEntry waiting, byte[] destinationHash, ConnectionInterface attachedInterface) {
        if (waiting.addRequestingInterface(attachedInterface)) {
            log.debug("Batching path request for {} onto the one already waiting, now {} requester(s)",
                    encodeHexString(destinationHash), waiting.getRequestingInterfaces().size());
        } else {
            log.debug("There is already a waiting path request for {} on behalf of path request on {}",
                    encodeHexString(destinationHash), attachedInterface);
        }
    }

    /**
     * Whether this packet hash is in either generation of the dedup window.
     */
    private boolean seenBefore(String packetHashHex) {
        return packetHashList.contains(packetHashHex) || packetHashListPrev.contains(packetHashHex);
    }

    /**
     * Clamp an inbound link request's MTU signalling to what the receiving
     * interface can actually carry, rewriting the packet's data in place.
     * <p>
     * The reference does this in Transport rather than in Link
     * ({@code RNS/Transport.py:2544-2565}), which is why
     * {@code Link.validate_request} has no clamp of its own — by the time it
     * runs, the signalling bytes have already been corrected. Without this a
     * responder confirms whatever MTU it is offered, and both ends then emit
     * frames larger than the interface ever promised to carry. Java↔Python only
     * appeared to work because the reference clamps on our behalf.
     *
     * @return true if the packet should be dispatched to the destination,
     *         false if it was dropped as a protocol violation
     */
    private boolean clampInboundLinkRequest(Packet packet) {
        var receivingInterface = packet.getReceivingInterface();
        if (isNull(receivingInterface)) {
            return true;
        }

        var pathMtu = Link.mtuFromLrPacket(packet.getData());
        if (isNull(pathMtu) || pathMtu == 0) {
            return true;
        }
        var mode = Link.modeFromLrPacket(packet.getData());

        var ifaceMtu = receivingInterface.getHwMtu();
        if (isNull(ifaceMtu)) {
            // The interface declares no hardware MTU at all: strip the
            // signalling bytes so the link falls back to the Reticulum default.
            packet.setData(Link.withoutMtuSignalling(packet.getData()));

            return true;
        }

        var nextHopMtu = receivingInterface.isAutoconfigureMtu() || receivingInterface.isFixedMtu()
                ? ifaceMtu
                : ReticulumConstant.MTU;

        if (nextHopMtu < pathMtu) {
            try {
                packet.setData(Link.withClampedMtu(packet.getData(), nextHopMtu, mode));
                log.debug("Clamped inbound link request MTU from {} to {} on {}",
                        pathMtu, nextHopMtu, receivingInterface);
            } catch (Exception e) {
                log.warn("Dropping link request packet to local destination: {}", e.getMessage());
                receivingInterface.protocolViolation("Undecodable path MTU signalling bytes");

                return false;
            }
        }

        return true;
    }

    public Integer nextHopInterfaceHwMtu(byte[] destinationHash) {
        var nextHopInterface = nextHopInterface(destinationHash);
        if (isNull(nextHopInterface)) {
            return null;
        }

        return nextHopInterface.isAutoconfigureMtu() || nextHopInterface.isFixedMtu()
                ? nextHopInterface.getHwMtu()
                : null;
    }

    /**
     * Bitrate of the slowest currently online interface, in bits per second, or
     * null if no online interface reports one.
     * <p>
     * Computed on demand rather than cached on interface changes as the
     * reference does, so it cannot go stale.
     *
     * @return the bitrate in bits per second, or null if no online interface
     *         reports one
     */
    public Integer lowestInterfaceBitrate() {
        return interfaces.stream()
                .filter(ConnectionInterface::isOnline)
                .map(ConnectionInterface::getBitrate)
                .filter(bitrate -> nonNull(bitrate) && bitrate > 0)
                .min(Integer::compareTo)
                .orElse(null);
    }

    /**
     * Bitrate of the fastest currently online interface, in bits per second, or
     * null if no online interface reports one.
     *
     * @return the bitrate in bits per second, or null if no online interface
     *         reports one
     */
    public Integer highestInterfaceBitrate() {
        return interfaces.stream()
                .filter(ConnectionInterface::isOnline)
                .map(ConnectionInterface::getBitrate)
                .filter(bitrate -> nonNull(bitrate) && bitrate > 0)
                .max(Integer::compareTo)
                .orElse(null);
    }

    /**
     * A reasonable minimum path request timeout, in <b>milliseconds</b>: a full
     * round trip for one MTU on the slowest currently online interface, plus the
     * per-hop grace.
     *
     * @return the timeout in milliseconds, or 0 if no online interface bitrate
     *         is known
     */
    public long mediumPathTimeout() {
        return mediumPathTimeout(lowestInterfaceBitrate());
    }

    /**
     * The medium path timeout formula, split out so it can be exercised without
     * a running Transport.
     *
     * @param lowestBitrate slowest online interface bitrate in bits per second,
     *                      or null if unknown
     * @return timeout in milliseconds, or 0 when the bitrate is unknown
     */
    public static long mediumPathTimeout(final Integer lowestBitrate) {
        if (isNull(lowestBitrate)) {
            return 0;
        }

        var effectiveBitrate = Math.max(lowestBitrate, MINIMUM_BITRATE);

        return Math.round(2 * (MTU * 8 * 1_000L / (double) effectiveBitrate)) + DEFAULT_PER_HOP_TIMEOUT;
    }

    private boolean fromLocalClient(Packet packet) {
        if (nonNull(packet.getReceivingInterface().getParentInterface())) {
            return isLocalClientInterface(packet.getReceivingInterface().getParentInterface());
        }

        return false;
    }

    private boolean cacheRequestPacket(Packet packet) {
        if (getLength(packet.getData()) == HASHLENGTH / 8) {
            var localPacket = getCachedPacket(packet.getData());
            if (nonNull(localPacket)) {
                //If the packet was retrieved from the local cache, replay it to the Transport instance,
                // so that it can be directed towards it original destination.
                inbound(localPacket.getRaw(), localPacket.getReceivingInterface());

                return true;
            } else {
                return false;
            }
        }

        return false;
    }

    private boolean packetFilter(Packet packet) {
        // TODO: 12.05.2023 Think long and hard about this.
        //Is it even strictly necessary with the current transport rules?

        // Filter packets intended for other transport instances
        if (nonNull(packet.getTransportId()) && (packet.getPacketType() != ANNOUNCE)) {
            if (isFalse(Arrays.equals(packet.getTransportId(),Transport.getInstance().getIdentity().getHash()))) {
            //if (packet.getTransportId() != Transport.getInstance().getIdentity().getHash()) {
                return false;
            }
        }

        if (Arrays.asList(KEEPALIVE, RESOURCE_REQ, RESOURCE_PRF, RESOURCE, CACHE_REQUEST, CHANNEL).contains(packet.getContext())) {
            return true;
        }

        if (packet.getDestinationType() == PLAIN) {
            if (packet.getPacketType() != ANNOUNCE) {
                if (packet.getHops() > 1) {
                    log.debug("Dropped PLAIN packet {} with {} hops", encodeHexString(packet.getHash()), packet.getHops());
                    return false;
                } else {
                    return true;
                }
            } else {
                log.debug("Dropped invalid PLAIN announce packet");
                return false;
            }
        }

        if (packet.getDestinationType() == GROUP) {
            if (packet.getPacketType() != ANNOUNCE) {
                if (packet.getHops() > 1) {
                    log.debug("Dropped GROUP packet {} with {} hops", encodeHexString(packet.getHash()), packet.getHops());
                    return false;
                } else {
                    return true;
                }
            } else {
                log.debug("Dropped invalid GROUP announce packet");
                return false;
            }
        }

        if (isFalse(seenBefore(encodeHexString(packet.getPacketHash())))) {
            return true;
        } else {
            if (packet.getPacketType() == ANNOUNCE) {
                if (packet.getDestinationType() == SINGLE) {
                    return true;
                } else {
                    log.debug("Dropped invalid announce packet");
                    return false;
                }
            }
        }

        log.trace("Filtered packet with hash {}", encodeHexString(packet.getPacketHash()));

        return false;
    }

    private boolean interfaceToSharedInstance(ConnectionInterface iface) {
        return nonNull(iface) && iface.isConnectedToSharedInstance();
    }

    private boolean isLocalClientInterface(ConnectionInterface iface) {
        return nonNull(iface) && nonNull(iface.getParentInterface()) && iface.getParentInterface().isLocalSharedInstance();
    }

    /**
     * Called when a spawned (non-initiator) Backbone/TCP connection has closed and been removed
     * from the active interface list. That interface object never comes back (a reconnecting peer
     * gets a new one), so links attached to it can no longer send or receive: close them now
     * instead of letting them sit ACTIVE until STALE_TIME. Runs off the caller's thread, because
     * link-closed callbacks must not run on a Netty event loop.
     *
     * @param iface the connection interface that was detached
     */
    public void interfaceDetached(ConnectionInterface iface) {
        if (iface == null) {
            return;
        }
        CompletableFuture.runAsync(() -> {
            int closed = 0;
            for (List<Link> links : List.of(activeLinks, pendingLinks)) {
                for (Link link : links) {
                    if (link.getAttachedInterface() == iface && link.getStatus() != CLOSED) {
                        try {
                            link.interfaceLost();
                            closed++;
                        } catch (RuntimeException e) {
                            log.error("Error closing link {} after interface {} detached", link, iface, e);
                        }
                    }
                }
            }
            activeLinks.removeIf(link -> link.getStatus() == CLOSED);
            pendingLinks.removeIf(link -> link.getStatus() == CLOSED);
            if (closed > 0) {
                log.info("Closed {} link(s) attached to detached interface {}", closed, iface.getInterfaceName());
            }
        });
    }

    public void sharedConnectionDisappeared() {
        for (Link activeLink : activeLinks) {
            activeLink.teardown();
        }

        for (Link pendingLink : pendingLinks) {
            pendingLink.teardown();
        }

        announceTable.clear();
        destinationTable.clear();
        reverseTable.clear();
        linkTable.clear();
        heldAnnounces.clear();
        announceHandlers.clear();
        tunnels.clear();
    }

    public void sharedConnectionReappeared() {
        if (owner.isConnectedToSharedInstance()) {
            for (Destination registeredDestination : destinations) {
                if (registeredDestination.getType() == SINGLE) {
                    registeredDestination.announce(true);
                }
            }
        }
    }

    public void dropAnnounceQueues() {
        for (ConnectionInterface anInterface : interfaces) {
            if (isNotEmpty(anInterface.getAnnounceQueue())) {
                var na = anInterface.getAnnounceQueue().size();
                if (na > 0) {
                    var naStr = String.format("%s announce", na);
                    try {
                        anInterface.getAnnounceQueue().clear();
                    } catch (Exception e) {
                        //ignore
                    }
                    log.debug("Dropped {} on {}", naStr, interfaces);
                }
            }
        }
    }

    /**
     * Re-balances the recorded path to a link's destination when its proof
     * arrives over a different number of hops than expected.
     * <p>
     * Mirrors {@code RNS/Transport.py:2680-2711}. The proof signature is
     * validated first — the hop count is attacker-influenceable, so an unsigned
     * hop count must never be allowed to rewrite the path table. Re-balancing
     * happens at most once per link.
     */
    private void rebalanceLinkPath(final Link link, final Packet packet) {
        log.debug("Unbalanced link path ({}/{}) detected on link {}, validating signature for re-balancing",
                packet.getHops(), link.getExpectedHops(), link);

        try {
            var baseLength = SIGLENGTH / 8 + ECPUBSIZE / 2;
            var dataLength = getLength(packet.getData());
            if (dataLength != baseLength && dataLength != baseLength + LINK_MTU_SIZE) {
                return;
            }

            var mode = io.reticulum.link.Link.modeFromLpPacket(packet.getData());
            if (mode != link.getMode()) {
                throw new IllegalStateException("Invalid link mode " + mode + " in link request proof");
            }

            byte[] signallingBytes = new byte[0];
            var packetData = packet.getData();
            if (dataLength == baseLength + LINK_MTU_SIZE) {
                var confirmedMtu = io.reticulum.link.Link.mtuFromLpPacket(packetData);
                signallingBytes = io.reticulum.link.Link.signallingBytes(
                        nonNull(confirmedMtu) ? confirmedMtu : MTU, mode);
                packetData = subarray(packetData, 0, baseLength);
            }

            var peerPubBytes = subarray(packetData, SIGLENGTH / 8, baseLength);
            var peerSigPubBytes = subarray(
                    link.getDestination().getIdentity().getPublicKey(), ECPUBSIZE / 2, ECPUBSIZE);
            var signedData = concatArrays(link.getLinkId(), peerPubBytes, peerSigPubBytes, signallingBytes);
            var signature = subarray(packetData, 0, SIGLENGTH / 8);

            if (isFalse(link.getDestination().getIdentity().validate(signature, signedData))) {
                log.debug("Aborting path re-balancing at link terminus for {} on link {} due to invalid signature",
                        encodeHexString(link.getDestination().getHash()), link);

                return;
            }

            if (nonNull(link.getRebalanced())) {
                return;
            }

            log.debug("Re-balancing path to {} at link terminus ({}->{})",
                    encodeHexString(link.getDestination().getHash()), link.getExpectedHops(), packet.getHops());
            link.setRebalanced(Instant.now());
            link.setExpectedHops(packet.getHops());

            var pathEntry = destinationTable.get(encodeHexString(link.getDestination().getHash()));
            if (nonNull(pathEntry)) {
                pathEntry.setHops(packet.getHops());
                log.debug("Path table re-balanced for {}", encodeHexString(link.getDestination().getHash()));
            }
        } catch (Exception e) {
            log.debug("Error while validating link request proof for path re-balancing at link terminus", e);
        }
    }

    /**
     * Orders interfaces by descending gravity, then descending bitrate, so the
     * most preferred interface is considered first. Mirrors
     * {@code Transport.prioritize_interfaces} (RNS/Transport.py:564).
     */
    public void prioritizeInterfaces() {
        try {
            var sorted = interfaces.stream()
                    .sorted(Comparator
                            .comparingInt(ConnectionInterface::getGravity).reversed()
                            .thenComparing(Comparator.comparingInt(
                                    (ConnectionInterface i) -> requireNonNullElse(i.getBitrate(), 0)).reversed()))
                    .collect(java.util.stream.Collectors.toList());

            interfaces.clear();
            interfaces.addAll(sorted);
        } catch (Exception e) {
            log.error("Could not prioritize interfaces", e);
        }
    }

    /**
     * Emission timestamp encoded in an announce random blob
     * ({@code RNS/Transport.py:3725}).
     *
     * @param randomBlob the announce random blob to decode
     * @return the emission timestamp in epoch seconds
     */
    public static long timebaseFromRandomBlob(byte[] randomBlob) {
        var timebase = 0L;
        for (int i = 5; i < 10; i++) {
            timebase = (timebase << 8) | (randomBlob[i] & 0xFF);
        }

        return timebase;
    }

    /**
     * Most recent emission timestamp across a set of random blobs — the age of
     * the freshest announce behind a path table entry.
     *
     * @param randomBlobs the announce random blobs to decode
     * @return the freshest emission timestamp in epoch seconds, or 0 if the list
     *         is empty
     */
    public static long timebaseFromRandomBlobs(List<byte[]> randomBlobs) {
        var timebase = 0L;
        for (var randomBlob : randomBlobs) {
            timebase = Math.max(timebase, timebaseFromRandomBlob(randomBlob));
        }

        return timebase;
    }

    public long announceEmitted(Packet packet) {
        var randomBlob = ArrayUtils.subarray(
                packet.getData(),
                KEYSIZE / 8 + NAME_HASH_LENGTH / 8,
                KEYSIZE / 8 + NAME_HASH_LENGTH / 8 + 10
        );

        return new BigInteger(ArrayUtils.subarray(randomBlob, 5, 10)).longValue();
    }

    public void registerDestination(Destination destination) {
        destination.setMtu(MTU);
        if (destination.getDirection() == IN) {
            for (Destination registeredDestination : destinations) {
                if (Arrays.equals(destination.getHash(), registeredDestination.getHash())) {
                    throw new IllegalStateException("Attempt to register an already registered destination.");
                }
            }

            destinations.add(destination);

            if (owner.isConnectedToSharedInstance()) {
                if (destination.getType() == SINGLE) {
                    newSingleThreadScheduledExecutor()
                                    .scheduleWithFixedDelay(
                                            () -> destination.announce(true),
                                            0, 250, MILLISECONDS
                                    );
                }
            }
        }
    }

    /**
     * @param destinationHash A single-descriptor identity address
     * @return The number of hops to the specified destination, or ``RNS.Transport.PATHFINDER_M`` if the number of hops is unknown.
     */
    public int hopsTo(byte[] destinationHash) {
        return Optional.ofNullable(destinationTable.get(encodeHexString(destinationHash)))
                .map(Hops::getPathLength)
                .orElse(PATHFINDER_M);
    }

    public void registerLink(@NonNull Link link) {
        log.trace("Registering link {}", link);
        if (link.isInitiator()) {
            pendingLinks.add(link);
        } else {
            activeLinks.add(link);
        }
    }

    public void activateLink(@NonNull Link link) {
        log.trace("Activating link {}", link);
        if (pendingLinks.contains(link)) {
            if (link.getStatus() != ACTIVE) {
                throw new IllegalStateException("Invalid link state for link activation: " + link.getStatus());
            }
            pendingLinks.remove(link);
            activeLinks.add(link);
            link.setStatus(ACTIVE);
        } else {
            log.error("Attempted to activate a link that was not in the pending table");
        }
    }

    public void cacheRequest(byte[] packetHash, Link destination) {
        var cachedPacket = getCachedPacket(packetHash);
        if (nonNull(cachedPacket)) {
            //The packet was found in the local cache, replay it to the Transport instance.
            inbound(cachedPacket.getRaw(), cachedPacket.getReceivingInterface());
        } else {
            //The packet is not in the local cache, query the network.
            new Packet(destination, packetHash, CACHE_REQUEST).send();
        }
    }

    public void cacheRequest(byte[] packetHash, Destination destination) {
        var cachedPacket = getCachedPacket(packetHash);
        if (nonNull(cachedPacket)) {
            //The packet was found in the local cache, replay it to the Transport instance.
            inbound(cachedPacket.getRaw(), cachedPacket.getReceivingInterface());
        } else {
            //The packet is not in the local cache, query the network.
            new Packet(destination, packetHash, CACHE_REQUEST).send();
        }
    }

    /**
     * Registers an announce handler.
     *
     * @param announceHandler Must be an object with an <strong>aspect_filter</strong> attribute
     *                        and a <strong>receivedAnnounce(destinationHash, announcedIdentity, app_data)</strong>
     *                        or <strong>received_announce(destinationHash, announcedIdentity, app_data, announcePacketHash)</strong>
     *                        or <strong>received_announce(destination_hash, announced_identity, app_data, announce_packet_hash, is_path_response)</strong>
     *                        callable. Can optionally have a
     *                        <strong>receivePathResponses</strong> attribute set to {@code true},
     *                        to also receive all path responses, in addition to live announces.
     */
    public void registerAnnounceHandler(AnnounceHandler announceHandler) {
        announceHandlers.add(announceHandler);
    }

    public void deregisterAnnounceHandler(AnnounceHandler announceHandler) {
        announceHandlers.remove(announceHandler);
    }

    private void transmit(final ConnectionInterface iface, final byte[] raw) {
        try {
            if (nonNull(iface.getIdentity())) {
                //Calculate packet access code
                var signed = iface.getIdentity().sign(raw);
                var ifac = subarray(signed, signed.length - iface.getIfacSize(), signed.length);

                //Generate mask
                var mask = hkdf(getLength(raw) + iface.getIfacSize(), ifac, iface.getIfacKey(), null);

                //Set IFAC flag
                var dataPacket = DataPacketConverter.fromBytes(raw);
                dataPacket.getHeader().getFlags().setAccessCodes(true);
                dataPacket.setIfac(ifac);

                var newRaw = DataPacketConverter.toBytes(dataPacket);
                var maskedRaw = new byte[newRaw.length];
                for (int i = 0; i < newRaw.length; i++) {
                    if (i == 0) {
                        //Mask first header byte, but make sure the IFAC flag is still set
                        maskedRaw[i] = (byte) (newRaw[i] ^ mask[i] | 0x80);
                    } else if (i == 1 || i > iface.getIfacSize() + 1) {
                        //Mask second header byte and payload
                        maskedRaw[i] = (byte) (newRaw[i] ^ mask[i]);
                    } else {
                        //Don't mask the IFAC itself
                        maskedRaw[i] = newRaw[i];
                    }
                }

                //Send it
                iface.processOutgoing(maskedRaw);
            } else {
                iface.processOutgoing(raw);
            }
        } catch (Exception e) {
            log.error("Error while transmitting on {}.", iface.getInterfaceName(), e);
        }
    }

    private void pathRequestHandler(byte[] data, Packet packet) {
        try {
            // Account the inbound request before doing anything with it, so the
            // ingress rate reflects the offered load rather than the accepted
            // load (RNS/Transport.py:1858).
            if (nonNull(packet.getReceivingInterface())) {
                packet.getReceivingInterface().receivedPathRequest();
            }

            final int dl = TRUNCATED_HASHLENGTH / 8;
            final int prLength = 3 * dl;                                  // dst | tid | tag
            final int prStampedLength = prLength + 2 + STAMPLENGTH;       // + ext header + stamp

            // The reference rejects anything larger than the stamped layout before
            // parsing (RNS/Transport.py:2174), instead of truncating it.
            if (getLength(data) > prStampedLength) {
                if (nonNull(packet.getReceivingInterface())) {
                    packet.getReceivingInterface().protocolViolation(
                            "Excessive path request size of " + getLength(data) + " bytes");
                }
                return;
            }

            if (getLength(data) >= dl) {
                var destinationHash = subarray(data, 0, dl);

                byte[] requestTransportInstance;
                byte[] tagBytes;
                byte[] extPayload = null;

                if (getLength(data) == prStampedLength) {
                    // Stamped RNS 1.6.0+ format: dst_hash | tid | tag | ext_payload
                    requestTransportInstance = subarray(data, dl, dl * 2);
                    tagBytes = subarray(data, dl * 2, dl * 3);
                    extPayload = subarray(data, dl * 3, data.length);
                } else {
                    // Legacy formats (pre-1.6.0). These carry no stamp.
                    requestTransportInstance = getLength(data) > dl * 2
                            ? subarray(data, dl, dl * 2)
                            : null;
                    if (getLength(data) > dl * 2) {
                        tagBytes = subarray(data, dl * 2, data.length);
                        if (tagBytes.length > dl) {
                            tagBytes = subarray(tagBytes, 0, dl);
                            if (nonNull(packet.getReceivingInterface())) {
                                packet.getReceivingInterface().protocolViolation("Excessive path request tag size");
                            }
                        }
                    } else if (getLength(data) > dl) {
                        tagBytes = subarray(data, dl, data.length);
                    } else {
                        tagBytes = null;
                    }
                }

                if (nonNull(tagBytes)) {
                    if (STAMPS_ENABLED) {
                        boolean stampOk = nonNull(extPayload) && validatePrStamp(extPayload, destinationHash, tagBytes);
                        if (!stampOk && STAMPS_ENFORCED) {
                            log.debug("Dropping path request for {} with missing or invalid stamp",
                                    encodeHexString(destinationHash));
                            return;
                        }
                    }

                    var uniqueTag = concatArrays(destinationHash, tagBytes);
                    if (discoveryPrTags.stream().noneMatch(bytes -> Arrays.equals(bytes, uniqueTag))) {
                        discoveryPrTags.add(uniqueTag);

                        pathRequest(
                                destinationHash,
                                fromLocalClient(packet),
                                packet.getReceivingInterface(),
                                requestTransportInstance,
                                tagBytes
                        );
                    } else {
                        log.debug("Ignoring duplicate path request for {} with tag {}",
                                encodeHexString(destinationHash), encodeHexString(uniqueTag));
                    }
                } else {
                    // A path request with no tag cannot be de-duplicated, so the
                    // reference treats it as a protocol violation rather than merely
                    // ignoring it (RNS/Transport.py:1840).
                    log.debug("Ignoring tagless path request for {}.", encodeHexString(destinationHash));
                    if (nonNull(packet.getReceivingInterface())) {
                        packet.getReceivingInterface().protocolViolation("Tagless path request");
                    }
                }
            }
        } catch (Exception e) {
            log.error("Error while handling path request.", e);
        }
    }

    /**
     * Validates a path request ext payload. The stamp is bound to
     * {@code destination_hash || tag} and must meet the default path request
     * cost (RNS/Transport.py:4224-4230).
     */
    private boolean validatePrStamp(byte[] extPayload, byte[] destinationHash, byte[] tag) {
        if (isNull(extPayload) || extPayload.length < 2 + STAMPLENGTH) {
            return false;
        }
        if ((extPayload[0] & 0xFF) != EXTPAYLOADMARKER) {
            return false;
        }
        byte[] stamp = subarray(extPayload, 2, 2 + STAMPLENGTH);
        var material = concatArrays(destinationHash, tag);
        var workblock = Stamp.stampWorkblock(material, 0);
        return Stamp.stampValid(stamp, PR_COST, workblock);
    }

    private void pathRequest(
            byte[] destinationHash,
            boolean isFromLocalClient,
            ConnectionInterface attachedInterface,
            byte[] requestorTransportId,
            byte[] tag
    ) {
        var shouldSearchForUnknown = false;
        var shouldIngressLimit = false;
        // When set, recursive path requests only go out on interfaces in these
        // modes (RNS/Transport.py:3429-3433).
        List<InterfaceMode> searchModeFilter = null;

        if (nonNull(attachedInterface)) {
            shouldIngressLimit = attachedInterface.shouldIngressLimitPr();
            if (owner.isTransportEnabled()) {
                if (attachedInterface.isRecursivePrs()) {
                    shouldSearchForUnknown = true;
                } else if (DISCOVER_PATHS_FOR.contains(attachedInterface.getMode())) {
                    shouldSearchForUnknown = true;
                } else if (attachedInterface.getMode() == MODE_BOUNDARY) {
                    shouldSearchForUnknown = true;
                    searchModeFilter = BOUNDARY_SEARCH_MODES;
                }
            }
        }

        log.debug("Path request for {} on {}", encodeHexString(destinationHash), attachedInterface);

        if (isFalse(localClientInterfaces.isEmpty())) {
            if (destinationTable.containsKey(encodeHexString(destinationHash))) {
                var destinationInterface = destinationTable.get(encodeHexString(destinationHash)).getInterface();

                if (isLocalClientInterface(destinationInterface)) {
                    pendingLocalPathRequests.put(
                            encodeHexString(destinationHash),
                            attachedInterface
                    );
                }
            }
        }

        var localDestination = destinations.stream()
                .filter(destination -> Arrays.equals(destination.getHash(), destinationHash))
                .findFirst()
                .orElse(null);
        if (nonNull(localDestination)) {
            localDestination.announce(true, tag, attachedInterface);

            log.debug("Answering path request for {} on {}, destination is local to this system",
                    encodeHexString(destinationHash), attachedInterface);
        } else if (
                (getOwner().isTransportEnabled() || isFromLocalClient)
                        && destinationTable.containsKey(encodeHexString(destinationHash))
        ) {
            var destinationEntry = destinationTable.get(encodeHexString(destinationHash));
            // The reference reads the announce back from its packet cache, keyed by
            // the announce's packet hash (RNS/Transport.py:3460). Here the path table
            // entry holds the announce packet itself; the packet cache is keyed by
            // packet hash and announces are not written to it on reception, so a
            // lookup by destination hash always missed and no path request for a
            // non-local destination was ever answered.
            var packet = destinationEntry.getPacket();
            var nextHop = destinationEntry.getVia();
            var receivedFrom = destinationEntry.getInterface();

            if (isNull(packet)) {
                log.debug("No announce packet in the path table entry while answering path request for {}",
                        encodeHexString(destinationHash));
            } else if (attachedInterface.getMode() == MODE_ROAMING && Objects.equals(attachedInterface, receivedFrom)) {
                log.debug("Not answering path request on roaming-mode interface, since next hop is on same roaming-mode interface");
            } else {
                if (nonNull(requestorTransportId) && Arrays.equals(requestorTransportId, nextHop)) {
                    // TODO: Find a bandwidth efficient way to invalidate our
                    // known path on this signal. The obvious way of signing
                    // path requests with transport instance keys is quite
                    // inefficient. There is probably a better way. Doing
                    // path invalidation here would decrease the network
                    // convergence time. Maybe just drop it?
                    log.debug("Not answering path request for {}, since next hop is the requestor", encodeHexString(destinationHash));
                } else {
                    log.debug("Answering path request for {} on {}, path is known",
                            encodeHexString(destinationHash), attachedInterface);

                    var now = Instant.now();
                    var retries = PATHFINDER_R;
                    var localRebroadcasts = 0;
                    var blockRebroadcasts = true;
                    var announceHops = destinationEntry.getHops();
                    //var retransmitTimeout = isFromLocalClient ? now : now.plusMillis(PATH_REQUEST_GRACE);
                    var retransmitTimeout = now;

                    if (isFromLocalClient) {
                        retransmitTimeout = now;
                    } else {
                        if (isLocalClientInterface(nextHopInterface(destinationHash))) {
                            log.trace("Path request destination {} is on a local client interface, rebroadcasting immediately");
                            retransmitTimeout = now;
                        } else {
                            retransmitTimeout = now.plusMillis(PATH_REQUEST_GRACE);

                            // If we are answering on a roaming-mode interface, wait a
                            // little longer, to allow potential more well-connected
                            // peers to answer first.
                            if (attachedInterface.getMode() == MODE_ROAMING) {
                                retransmitTimeout = retransmitTimeout.plusMillis(PATH_REQUEST_RG);
                            }
                        }
                    }

                    // This handles an edge case where a peer sends a past
                    // request for a destination just after an announce for
                    // said destination has arrived, but before it has been
                    // rebroadcast locally. In such a case the actual announce
                    // is temporarily held, and then reinserted when the path
                    // request has been served to the peer.
                    if (announceTable.containsKey(encodeHexString(destinationHash))) {
                        var heldEntry = announceTable.get(encodeHexString(destinationHash));
                        heldAnnounces.put(encodeHexString(destinationHash), heldEntry);
                    }

                    announceTable.put(
                            encodeHexString(destinationHash),
                            AnnounceEntry.builder()
                                    .timestamp(now)
                                    .retransmitTimeout(retransmitTimeout)
                                    .retries(retries)
                                    .transportId(packet.getTransportId())
                                    .hops(announceHops)
                                    .localRebroadcasts(localRebroadcasts)
                                    .blockRebroadcasts(blockRebroadcasts)
                                    .packet(packet)
                                    .attachedInterface(attachedInterface)
                                    .build()
                    );
                }
            }
        } else if (isFromLocalClient) {
            //Forward path request on all interfaces except the local client
            log.debug("Forwarding path request from local client for {} on {} to all other interfaces",
                    encodeHexString(destinationHash), attachedInterface);
            var requestTag = getRandomHash();
            for (ConnectionInterface connectionInterface : interfaces) {
                if (isFalse(Objects.equals(connectionInterface, attachedInterface))) {
                    requestPath(destinationHash, connectionInterface, requestTag, false);
                }
            }
        } else if (shouldSearchForUnknown) {
            // Batch onto a request already in flight rather than starting a second
            // search — but record this requester too, or it never receives the path
            // response when the announce arrives (RNS/Transport.py:3563-3572).
            //
            // The reference holds discovery_pr_lock across the whole read-modify-
            // write. A plain get-then-put is not enough here: two peers routinely
            // ask in the same millisecond on different interface threads, both see
            // an empty table, and the second put discards the first requester. So
            // claim the slot with putIfAbsent and let the loser batch onto the
            // winner's entry.
            var waiting = discoveryPathRequests.get(encodeHexString(destinationHash));
            if (nonNull(waiting)) {
                batchOntoWaitingPathRequest(waiting, destinationHash, attachedInterface);

            } else {
                // Abort the recursive path request if the receiving interface has a
                // path request burst active (RNS/Transport.py:3547).
                if (shouldIngressLimit) {
                    log.debug("Not sending recursive path request for {} due to active ingress limiting on {}",
                            encodeHexString(destinationHash), attachedInterface);

                    return;
                }

                //Forward path request on all interfaces except the requestor interface
                log.debug("Attempting to discover unknown path to {} on behalf of path request on {}",
                        encodeHexString(destinationHash), attachedInterface);

                var newEntry = PathRequestEntry.builder()
                        .destinationHash(destinationHash)
                        .timeout(Instant.now().plusSeconds(PATH_REQUEST_TIMEOUT))
                        .requestingInterfaces(new CopyOnWriteArrayList<>())
                        .build();
                newEntry.addRequestingInterface(attachedInterface);

                var raced = discoveryPathRequests.putIfAbsent(encodeHexString(destinationHash), newEntry);
                if (nonNull(raced)) {
                    // Another interface thread claimed it between the get above and
                    // here. Join theirs and leave the fan-out to them.
                    batchOntoWaitingPathRequest(raced, destinationHash, attachedInterface);

                    return;
                }

                for (ConnectionInterface connectionInterface : interfaces) {
                    if (nonNull(searchModeFilter)
                            && isFalse(searchModeFilter.contains(connectionInterface.getMode()))) {
                        continue;
                    }
                    if (isFalse(connectionInterface.isOnline())) {
                        continue;
                    }
                    if (isFalse(Objects.equals(connectionInterface, attachedInterface))) {
                        //Use the previously extracted tag from this path request
                        // on the new path requests as well, to avoid potential loops
                        requestPath(destinationHash, connectionInterface, tag, true);
                    }
                }
            }
        } else if (isFalse(isFromLocalClient) && localClientInterfaces.size() > 0) {
            //Forward the path request on all local client interfaces
            log.debug("Forwarding path request for {} on {} to local clients", encodeHexString(destinationHash), attachedInterface);
            for (ConnectionInterface connectionInterface : localClientInterfaces) {
                requestPath(destinationHash, connectionInterface, null, false);
            }
        } else {
            log.debug("Ignoring path request for {} on {}, no path known", encodeHexString(destinationHash), attachedInterface);
        }
    }

    /**
     * Check if the path to a destination exists.
     * Note: if not, a call to requestPath(desitinationHash) may be able to retrieve it from the network.
     * 
     * @param destinationHash path hash
     * @return True/false depending on whether any route towards given node can currently be determined by checking routing tables etc..
     */
    public Boolean hasPath(@NonNull byte[] destinationHash) {
        return destinationTable.containsKey(encodeHexString(destinationHash));
    }

    /**
     * Public version of the method requestPath.
     * 
     * @param destinationHash hash
     */
    public void requestPath(@NonNull byte[] destinationHash) {
        requestPath(destinationHash, null, null, false);
    }

    /**
     * Requests a path to the destination and blocks until it is available or the
     * default {@code PATH_REQUEST_TIMEOUT} elapses.
     *
     * @param destinationHash the destination to find a path to
     * @return true if a path is available
     */
    public boolean awaitPath(@NonNull byte[] destinationHash) {
        return awaitPath(destinationHash, null, null);
    }

    /**
     * Requests a path to the destination from the network and blocks until the
     * path is available, or the timeout is reached.
     *
     * @param destinationHash the destination to find a path to
     * @param timeoutMs       timeout in <b>milliseconds</b>, or null for
     *                        {@code PATH_REQUEST_TIMEOUT}
     * @param onInterface     if given, the path request is sent only on this
     *                        interface. Reticulum normally handles this itself
     *                        and callers should leave it null.
     * @return true if a path to the destination is available
     */
    public boolean awaitPath(@NonNull byte[] destinationHash, Long timeoutMs, ConnectionInterface onInterface) {
        if (hasPath(destinationHash)) {
            return true;
        }

        var deadline = Instant.now().plusMillis(
                isNull(timeoutMs) ? PATH_REQUEST_TIMEOUT * 1_000L : timeoutMs);

        requestPath(destinationHash, onInterface, null, false);

        while (isFalse(hasPath(destinationHash)) && Instant.now().isBefore(deadline)) {
            try {
                Thread.sleep(AWAIT_PATH_POLL_INTERVAL);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();

                return hasPath(destinationHash);
            }
        }

        return hasPath(destinationHash);
    }

    /**
     * Requests a path to the destination from the network. If
     * another reachable peer on the network knows a path, it
     * will announce it.
     *
     * @param destinationHash non null
     * @param onInterface     default is null. If specified, the path request will only be sent on this interface.
     *                        In normal use, Reticulum handles this automatically, and this parameter should not be used
     * @param tag             default is null
     * @param recursive       default is false
     */
    private void requestPath(
            @NonNull byte[] destinationHash,
            ConnectionInterface onInterface,
            byte[] tag,
            boolean recursive
    ) {
        // A recursive request must not push an already-saturated interface
        // further over its egress budget (RNS/Transport.py:3286-3288).
        if (nonNull(onInterface) && recursive && onInterface.shouldEgressLimitPr()) {
            log.trace("Blocking recursive path request on {} due to active egress limiting",
                    onInterface.getInterfaceName());

            return;
        }

        // Reference truncates any supplied tag to one truncated-hash length
        // (RNS/Transport.py request_path). A 32-byte tag would otherwise make
        // the packet indistinguishable from the stamped 64-byte layout.
        var requestTag = Objects.requireNonNullElseGet(tag, IdentityUtils::getRandomHash);
        if (requestTag.length > TRUNCATED_HASHLENGTH / 8) {
            requestTag = subarray(requestTag, 0, TRUNCATED_HASHLENGTH / 8);
        }
        // From RNS 1.6.0 path requests always carry the requesting transport ID.
        var pathRequestData = concatArrays(destinationHash, identity.getHash(), requestTag);

        // Append a stamped ext payload when path request stamping is enabled
        // (RNS/Transport.py:3915-3935). The stamp is bound to dst_hash || tag.
        // Mining itself runs on the shared pool; the inbound I/O path only
        // waits — bounded unless enforcement is on, in which case the stamp is
        // required and we wait for it, cancelling emission only if generation
        // actually fails (RNS/Transport.py:3915 behaviour).
        if (STAMP_PRS) {
            var stampMaterial = concatArrays(destinationHash, requestTag);
            long stampDeadline = STAMPS_ENFORCED ? Long.MAX_VALUE : System.currentTimeMillis() + 250L;
            var stampResult = Stamp.generateStamp(stampMaterial, PR_VALUE, 0, STAMPLENGTH, stampDeadline);
            if (nonNull(stampResult.stamp)) {
                pathRequestData = concatArrays(
                        pathRequestData,
                        new byte[]{(byte) EXTPAYLOADMARKER, 0x00},
                        stampResult.stamp
                );
            } else if (STAMPS_ENFORCED) {
                log.warn("Could not generate path request stamp for {}, path request emission cancelled",
                        encodeHexString(destinationHash));
                return;
            }
        }

        var pathRequestDst = new Destination(null, OUT, PLAIN, APP_NAME, "path", "request");
        var packet = new Packet(pathRequestDst, pathRequestData, DATA, BROADCAST, HEADER_1, onInterface);

        if (nonNull(onInterface) && recursive) {
            var queuedAnnounces = isNotEmpty(onInterface.getAnnounceQueue());
            if (queuedAnnounces) {
                log.debug("Blocking recursive path request on {}  due to queued announces", onInterface);
                return;
            } else {
                var now = Instant.now();
                if (now.isBefore(onInterface.getAnnounceAllowedAt())) {
                    log.debug("Blocking recursive path request on {} due to active announce cap", onInterface);
                    return;
                } else {
                    var txTime = (pathRequestData.length + HEADER_MINSIZE) * 8 / onInterface.getBitrate();
                    var waitTime = (long) (txTime / onInterface.getAnnounceCap());
                    onInterface.setAnnounceAllowedAt(now.plusSeconds(waitTime));
                }
            }
        }

        packet.send();
        // Account the outgoing request so egress limiting has something to
        // measure (RNS/Transport.py:1601).
        if (nonNull(onInterface)) {
            onInterface.sentPathRequest();
        } else {
            interfaces.forEach(ConnectionInterface::sentPathRequest);
        }
        pathRequests.put(encodeHexString(destinationHash), Instant.now());
    }

    /**
     * Whether an answer to a path request for this destination is still expected.
     * Entries of {@code pathRequests} are not removed, so their age is checked here.
     */
    private boolean isPathRequestPending(byte[] destinationHash) {
        var destinationHashHex = encodeHexString(destinationHash);
        if (discoveryPathRequests.containsKey(destinationHashHex)) {
            return true;
        }

        var requestedAt = pathRequests.get(destinationHashHex);
        return nonNull(requestedAt)
                && Instant.now().isBefore(requestedAt.plusSeconds(PATH_REQUEST_GATE_TIMEOUT));
    }

    private void tunnelSynthesizeHandler(byte[] data, Packet packet) {
        try {
            var expectedLength = (KEYSIZE + HASHLENGTH + TRUNCATED_HASHLENGTH + SIGLENGTH) / 8;
            if (getLength(data) == expectedLength) {
                var publicKey = subarray(data, 0, KEYSIZE / 8);
                var interfaceHash = subarray(data, KEYSIZE / 8, (KEYSIZE + HASHLENGTH) / 8);
                var tunnelIdData = concatArrays(publicKey, interfaceHash);
                var tunnelId = fullHash(tunnelIdData);
                var randomHash = subarray(data, (KEYSIZE + HASHLENGTH) / 8, (KEYSIZE + HASHLENGTH + TRUNCATED_HASHLENGTH) / 8);

                var signature = subarray(data, (KEYSIZE + HASHLENGTH + TRUNCATED_HASHLENGTH) / 8, expectedLength);
                var signedData = concatArrays(tunnelIdData, randomHash);

                var remoteTransportIdentity = new Identity(false);
                remoteTransportIdentity.loadPublicKey(publicKey);

                if (remoteTransportIdentity.validate(signature, signedData)) {
                    handleTunnel(tunnelId, packet.getReceivingInterface());
                }
            }
        } catch (Exception e) {
            log.error("An error occurred while validating tunnel establishment packet.", e);
        }
    }

    @SneakyThrows
    private void handleTunnel(byte[] tunnelId, ConnectionInterface iface) {
        var expires = Instant.now().plusSeconds(DESTINATION_TIMEOUT);
        Map<String, Hops> paths = new HashMap<>();
        if (isFalse(tunnels.containsKey(encodeHexString(tunnelId)))) {
            log.debug("Tunnel endpoint {} established.", encodeHexString(tunnelId));
            iface.setTunnelId(tunnelId);
            tunnels.put(
                    encodeHexString(tunnelId),
                    Tunnel.builder()
                            .tunnelId(tunnelId)
                            .expires(expires)
                            .tunnelPaths(paths)
                            .anInterface(iface)
                            .build()
            );
        } else {
            log.debug("Tunnel endpoint {} reappeared. Restoring paths...", encodeHexString(tunnelId));
            var tunnelEntry = tunnels.get(encodeHexString(tunnelId));
            tunnelEntry.setAnInterface(iface);
            tunnelEntry.setExpires(expires);
            iface.setTunnelId(tunnelId);
            paths = tunnelEntry.getTunnelPaths();

            var deprecatedPaths = new LinkedList<byte[]>();
            for (Map.Entry<String, Hops> entry : paths.entrySet()) {
                var destinationHash = decodeHex(entry.getKey());
                var pathEntry = entry.getValue();
                var packet = pathEntry.getPacket();
                var announceHops = pathEntry.getHops();
                expires = pathEntry.getExpires();

                var shouldAdd = false;
                if (destinationTable.containsKey(encodeHexString(destinationHash))) {
                    var oldEntry = destinationTable.get(encodeHexString(destinationHash));
                    var oldHops = oldEntry.getHops();
                    var oldExpires = oldEntry.getExpires();
                    if (announceHops < oldHops || Instant.now().isAfter(oldExpires)) {
                        shouldAdd = true;
                    } else {
                        log.debug("Did not restore path to {} because a newer path with fewer hops exist", encodeHexString(packet.getDestinationHash()));
                    }
                } else {
                    if (Instant.now().isBefore(expires)) {
                        shouldAdd = true;
                    } else {
                        log.debug("Did not restore path to {} because it has expired", encodeHexString(packet.getDestinationHash()));
                    }
                }

                if (shouldAdd) {
                    destinationTable.put(
                            encodeHexString(destinationHash),
                            pathEntry.toBuilder()
                                    .timestamp(Instant.now())
                                    .anInterface(iface)
                                    .build()
                    );

                    log.debug(
                            "Restored path to {} is now {} hops away via {}",
                            encodeHexString(packet.getDestinationHash()),
                            announceHops,
                            encodeHexString(pathEntry.getVia())
                    );
                } else {
                    deprecatedPaths.add(destinationHash);
                }
            }

            for (byte[] deprecatedPath : deprecatedPaths) {
                log.debug("Removing path to {} from tunnel {}", encodeHexString(deprecatedPath), encodeHexString(tunnelId));
                paths.remove(encodeHexString(deprecatedPath));
            }
        }
    }

    @SneakyThrows
    private void jobs() {
        List<Packet> outgoing = new LinkedList<>();
        List<Runnable> deferredReceiptChecks = new ArrayList<>();
        Map<String, ConnectionInterface> pathRequestList = new HashMap<>();
        ConnectionInterface blockedIf = null;

        //if (jobsLock.tryLock()) {
        if (jobsLock.tryLock(3, TimeUnit.SECONDS)) {
            var jobsLockAcquiredAt = System.currentTimeMillis();
            try {
                long _t = System.currentTimeMillis();
                //Process active and pending link lists
                if (Instant.now().isAfter(linksLastChecked.get().plusMillis(LINKS_CHECK_INTERVAL))) {
                    for (Link link : pendingLinks) {
                        if (link.getStatus() == CLOSED) {
                            // If we are not a Transport Instance, finding a pending link
                            // that was never activated will trigger an expiry of the path
                            // to the destination, and an attempt to rediscover the path.
                            if (isFalse(owner.isTransportEnabled())) {
                                expirePath(link.getDestination().getHash());

                                // If we are connected to a shared instance, it will take
                                // care of sending out a new path request. If not, we will
                                // send one directly.
                                if (isFalse(owner.isConnectedToSharedInstance())) {
                                    var lastPathRequest = Instant.EPOCH;
                                    if (pathRequests.containsKey(encodeHexString(link.getDestination().getHash()))) {
                                        lastPathRequest = pathRequests.get(encodeHexString(link.getDestination().getHash()));
                                    }

                                    if (Duration.between(lastPathRequest, Instant.now()).toSeconds() > PATH_REQUEST_MI) {
                                        log.debug("Trying to rediscover path for {} since an attempted link was never established",
                                                encodeHexString(link.getDestination().getHash()));
                                        if (pathRequestList.keySet().stream().noneMatch(bytes -> StringUtils.equals(bytes, encodeHexString(link.getDestination().getHash())))) {
                                            blockedIf = null;
                                            pathRequestList.put(encodeHexString(link.getDestination().getHash()), blockedIf);
                                        }
                                    }
                                }
                            }
                            pendingLinks.remove(link);
                        }
                    }

                    activeLinks.removeIf(link -> link.getStatus() == CLOSED);

                    linksLastChecked.set(Instant.now());
                }
                long _linksMs = System.currentTimeMillis() - _t; _t = System.currentTimeMillis();

                //Process receipts list for timed-out packets
                if (Instant.now().isAfter(receiptsLastChecked.get().plusMillis(RECEIPTS_CHECK_INTERVAL))) {
                    while (receipts.size() > MAX_RECEIPTS) {
                        var culledReceipt = receipts.remove(0);
                        culledReceipt.setTimeout(-1);
                        // Defer checkTimeout(): it can fire the packet delivery callback → channel.lock,
                        // causing ABBA with outbound() which holds channel.lock and spins for jobsLock.
                        deferredReceiptChecks.add(culledReceipt::checkTimeout);
                    }

                    // CopyOnWriteArrayList for-each iterates a snapshot; capture each receipt
                    // explicitly for the deferred lambda so checkTimeout() runs after jobsLock released.
                    for (PacketReceipt receipt : receipts) {
                        PacketReceipt capturedReceipt = receipt;
                        deferredReceiptChecks.add(() -> {
                            capturedReceipt.checkTimeout();
                            if (capturedReceipt.getStatus() != PacketReceiptStatus.SENT) {
                                receipts.remove(capturedReceipt);
                            }
                        });
                    }

                    receiptsLastChecked.set(Instant.now());
                }
                long _receiptsMs = System.currentTimeMillis() - _t; _t = System.currentTimeMillis();

                // Process announces needing retransmission
                if (Instant.now().isAfter(announcesLastChecked.get().plusMillis(ANNOUNCES_CHECK_INTERVAL))) {
                    var completedAnnounces = new HashSet<String>();
                    for (String destinationHashString : announceTable.keySet()) {
                        var announceEntry = announceTable.get(destinationHashString);
                        if (announceEntry.getRetries() > PATHFINDER_R) {
                            log.debug("Completed announce processing for {}, retry limit reached", destinationHashString);
                            completedAnnounces.add(destinationHashString);
                        } else {
                            if (Instant.now().isAfter(announceEntry.getRetransmitTimeout())) {
                                announceEntry.setRetransmitTimeout(Instant.now().plusSeconds(PATHFINDER_G).plusMillis(PATHFINDER_RW));
                                announceEntry.setRetries(announceEntry.getRetries() + 1);
                                var packet = announceEntry.getPacket();
                                var blockRebroadcasts = announceEntry.isBlockRebroadcasts();
                                var attachedInterface = announceEntry.getAttachedInterface();
                                var announceContext = blockRebroadcasts ? PATH_RESPONSE : NONE;
                                var announceData = packet.getData();
                                var announceIdentity = recall(packet.getDestinationHash());
                                var announceDestination = new Destination(announceIdentity, OUT, SINGLE, "unknown", "unknown");
                                announceDestination.setHash(packet.getDestinationHash());
                                announceDestination.setHexHash(encodeHexString(announceDestination.getHash()));

                                var newPacket = new Packet(
                                        announceDestination,
                                        announceData,
                                        ANNOUNCE,
                                        announceContext,
                                        HEADER_2,
                                        TRANSPORT,
                                        identity.getHash(),
                                        attachedInterface
                                );
                                newPacket.setHops(announceEntry.getHops());

                                if (blockRebroadcasts) {
                                    log.debug("Rebroadcasting announce as path response for {} with hop count {}",
                                            announceDestination.getHexHash(), newPacket.getHops());
                                } else {
                                    log.debug("Rebroadcasting announce for {} with hop count {}",
                                            announceDestination.getHexHash(), newPacket.getHops());
                                }

                                outgoing.add(newPacket);

                                // This handles an edge case where a peer sends a past
                                // request for a destination just after an announce for
                                // said destination has arrived, but before it has been
                                // rebroadcast locally. In such a case the actual announce
                                // is temporarily held, and then reinserted when the path
                                // request has been served to the peer.
                                for (String destinationHashHex : heldAnnounces.keySet()) {
                                    announceTable.put(destinationHashHex, heldAnnounces.remove(destinationHashHex));
                                    log.debug("Reinserting held announce into table");
                                }
                            }
                        }
                    }

                    for (String destinationHash : completedAnnounces) {
                        announceTable.remove(destinationHash);
                    }

                    announcesLastChecked.set(Instant.now());
                }
                long _announcesMs = System.currentTimeMillis() - _t; _t = System.currentTimeMillis();

                //Cull the packet hashlist if it has reached its max size
                // The packet hashlist is an in-memory-only dedup window (never persisted).
                // Persisting it previously drove jreticulum.db into multi-GB territory, and a
                // DB-backed trim read 1M Nitrite records while holding jobsLock (60+ seconds,
                // blocking all traffic). Since packet-dedup works in a rolling window (not a
                // full multi-day history), a simple in-memory
                // clear is sufficient and matches Python RNS behaviour (in-memory only).
                // Rotate at half the maximum, as the reference does
                // (RNS/Transport.py:832-834): the current window becomes the previous
                // one and a fresh one starts, so the two together still cover a full
                // HASHLIST_MAXSIZE of history and no duplicate slips through at the
                // boundary. Peak memory is the same as one full-size window.
                if (packetHashList.size() > HASHLIST_MAXSIZE / 2) {
                    log.debug("Rotating packet dedup window at {} entries", packetHashList.size());
                    packetHashListPrev = packetHashList;
                    packetHashList = ConcurrentHashMap.newKeySet();
                }

                //Cull the path request tags list if it has reached its max size
                if (discoveryPrTags.size() > MAX_PR_TAGS) {
                    // Copy the tail into an independent list BEFORE clearing.
                    // subList() returns a live view into the backing CopyOnWriteArrayList;
                    // clear() then invalidates the view and the subsequent addAll(view)
                    // throws ConcurrentModificationException, aborting the whole jobs() run.
                    var keep = new ArrayList<>(discoveryPrTags.subList(
                            discoveryPrTags.size() - MAX_PR_TAGS,
                            discoveryPrTags.size() - 1));
                    discoveryPrTags.clear();
                    discoveryPrTags.addAll(keep);
                }

                if (Instant.now().isAfter(tablesLastCulled.get().plusMillis(TABLES_CULL_INTERVAL))) {
                    //Remove unneeded path state entries
                    var stalePathStates = new LinkedList<String>();
                    for (String hashString : pathStates.keySet()) {
                        if (isFalse(destinationTable.containsKey(hashString))) {
                            stalePathStates.add(hashString);
                        }
                    }
                    //Cull the reverse table according to timeout
                    List<String> staleReverseEntries = new LinkedList<>();
                    for (String truncatedPacketHashHex : reverseTable.keySet()) {
                        var reverseEntry = reverseTable.get(truncatedPacketHashHex);
                        if (Instant.now().isAfter(reverseEntry.getTimestamp().plusSeconds(REVERSE_TIMEOUT))) {
                            staleReverseEntries.add(truncatedPacketHashHex);
                        }
                    }

                    //Cull the link table according to timeout
                    List<String> staleLinks = new LinkedList<>();
                    for (String linkIdHex : linkTable.keySet()) {
                        var linkEntry = linkTable.get(linkIdHex);

                        if (linkEntry.isValidated()) {
                            if (Instant.now().isAfter(linkEntry.getTimestamp().plusSeconds(LINK_TIMEOUT))) {
                                staleLinks.add(linkIdHex);
                            } else if (isFalse(interfaces.contains(linkEntry.getNextHopInterface()))) {
                                staleLinks.add(linkIdHex);
                            } else if (isFalse(interfaces.contains(linkEntry.getReceivingInterface()))) {
                                staleLinks.add(linkIdHex);
                            }
                        } else {
                            if (Instant.now().isAfter(linkEntry.getProofTimestamp())) {
                                staleLinks.add(linkIdHex);

                                var lastPathRequest = pathRequests.getOrDefault(
                                        encodeHexString(linkEntry.getDestinationHash()),
                                        Instant.EPOCH
                                );

                                var lrTakenHops = linkEntry.getHops();

                                var pathRequestThrottle = Duration.between(lastPathRequest, Instant.now()).toSeconds() < PATH_REQUEST_MI;
                                var pathRequestConditions = false;

                                // If the path has been invalidated between the time of
                                // making the link request and now, try to rediscover it
                                if (isFalse(destinationTable.containsKey(encodeHexString(linkEntry.getDestinationHash())))) {
                                    log.debug("Trying to rediscover path for {} since an attempted link was never established, and path is now missing",
                                            encodeHexString(linkEntry.getDestinationHash()));
                                    pathRequestConditions = true;
                                }

                                // If this link request was originated from a local client
                                // attempt to rediscover a path to the destination, if this
                                // has not already happened recently.
                                else if (isFalse(pathRequestThrottle && lrTakenHops == 0)) {
                                    log.debug("Trying to rediscover path for {} since an attempted local client link was never established",
                                            encodeHexString(linkEntry.getDestinationHash()));
                                    pathRequestConditions = true;
                                }

                                // If the link destination was previously only 1 hop
                                // away, this likely means that it was local to one
                                // of our interfaces, and that it roamed somewhere else.
                                // In that case, try to discover a new path.
                                else if (isFalse(pathRequestThrottle && hopsTo(linkEntry.getDestinationHash()) == 1)) {
                                    log.debug("Trying to rediscover path for {}  since an attempted link was never established, and destination was previously local to an interface on this instance",
                                            encodeHexString(linkEntry.getDestinationHash()));
                                    pathRequestConditions = true;
                                    blockedIf = linkEntry.getReceivingInterface();
                                }

                                // If the link initiator is only 1 hop away,
                                // this likely means that network topology has
                                // changed. In that case, we try to discover a new path,
                                // and mark the old one as potentially unresponsive.
                                else if (isFalse(pathRequestThrottle && lrTakenHops == 1)) {
                                    log.debug("Trying to rediscover path for {} since an attempted link was never established, and link initiator is local to an interface on this instance",
                                            encodeHexString(linkEntry.getDestinationHash()));
                                    pathRequestConditions = true;
                                    blockedIf = linkEntry.getReceivingInterface();

                                    if (getOwner().isTransportEnabled()) {
                                        if (linkEntry.getReceivingInterface().getMode() != MODE_BOUNDARY) {
                                            markPathUnresponsive(linkEntry.getDestinationHash());
                                        }
                                    }
                                }

                                if (pathRequestConditions) {
                                    pathRequestList.putIfAbsent(encodeHexString(linkEntry.getDestinationHash()), blockedIf);

                                    if (isFalse(owner.isTransportEnabled())) {
                                        // Drop current path if we are not a transport instance, to
                                        // allow using higher-hop count paths or reused announces
                                        // from newly adjacent transport instances.
                                        expirePath(linkEntry.getDestinationHash());
                                    }
                                }
                            }
                        }
                    }

                    //Cull the path table
                    List<String> stalePaths = new LinkedList<>();
                    for (String destinationHashHex : destinationTable.keySet()) {
                        var destinationEntry = destinationTable.get(destinationHashHex);
                        var attachedInterface = destinationEntry.getInterface();

                        Instant destinationExpiry;
                        if (nonNull(attachedInterface) && attachedInterface.getMode() == MODE_ACCESS_POINT) {
                            destinationExpiry = destinationEntry.getTimestamp().plusSeconds(AP_PATH_TIME);
                        } else if (nonNull(attachedInterface) && attachedInterface.getMode() == MODE_ROAMING) {
                            destinationExpiry = destinationEntry.getTimestamp().plusSeconds(ROAMING_PATH_TIME);
                        } else {
                            destinationExpiry = destinationEntry.getTimestamp().plusSeconds(DESTINATION_TIMEOUT);
                        }

                        if (Instant.now().isAfter(destinationExpiry)) {
                            stalePaths.add(destinationHashHex);
                            log.debug("Path to {} timed out and was removed", destinationHashHex);
                        } else if (isFalse(interfaces.contains(attachedInterface))) {
                            stalePaths.add(destinationHashHex);
                            log.debug("Path to {} was removed since the attached interface no longer exists", destinationHashHex);
                        }
                    }

                    //Cull the pending discovery path requests table
                    List<String> staleDiscoveryPathRequests = new LinkedList<>();
                    for (String destinationHashHex : discoveryPathRequests.keySet()) {
                        var entry = discoveryPathRequests.get(destinationHashHex);

                        if (Instant.now().isAfter(entry.getTimeout())) {
                            staleDiscoveryPathRequests.add(destinationHashHex);
                            log.debug("Waiting path request for {} timed out and was removed", destinationHashHex);
                        }
                    }

                    //Cull the tunnel table
                    List<String> staleTunnels = new LinkedList<>();
                    var ti = 0;
                    for (String tunnelIdHex : tunnels.keySet()) {
                        var tunnelEntry = tunnels.get(tunnelIdHex);

                        var expires = tunnelEntry.getExpires();
                        if (Instant.now().isAfter(expires)) {
                            staleTunnels.add(tunnelIdHex);
                            log.debug("Tunnel {} timed out and was removed", tunnelIdHex);
                        } else {
                            List<String> staleTunnelPaths = new LinkedList<>();
                            var tunnelPaths = tunnelEntry.getTunnelPaths();
                            for (String tunnelPath : tunnelPaths.keySet()) {
                                var tunnelPathEntry = tunnelPaths.get(tunnelPath);

                                if (Instant.now().isAfter(tunnelPathEntry.getTimestamp().plusSeconds(DESTINATION_TIMEOUT))) {
                                    staleTunnelPaths.add(tunnelPath);
                                    log.debug("Tunnel path to {} timed out and was removed", tunnelPath);
                                }
                            }

                            for (String staleTunnelPath : staleTunnelPaths) {
                                tunnelPaths.remove(staleTunnelPath);
                                ti++;
                            }
                        }
                    }

                    if (ti > 0) {
                        log.debug("Removed {} tunnel paths", ti);
                    }

                    try {
                        staleReverseEntries.forEach(reverseTable::remove);
                        if (isFalse(staleReverseEntries.isEmpty())) {
                            log.debug("Released {} reverse table entries", staleReverseEntries.size());
                        }
                    } catch (IllegalMonitorStateException e) {
                        log.error("IllegalMonitorStateException while removing staleLinks from reverseTable");
                    }

                    try {
                        staleLinks.forEach(linkTable::remove);
                        if (isFalse(staleLinks.isEmpty())) {
                            log.debug("Released {} links", staleLinks.size());
                        }
                    } catch (IllegalMonitorStateException e) {
                        log.error("IllegalMonitorStateException while removing staleLinks from linkTable");
                    }

                    try {
                        stalePaths.forEach(destinationTable::remove);
                        if (isFalse(stalePaths.isEmpty())) {
                            log.debug("Removed {} waiting path requests", stalePaths.size());
                        }
                    } catch (IllegalMonitorStateException e) {
                        log.error("IllegalMonitorStateException while removing staleLinks from destinationTable");
                    }

                    staleDiscoveryPathRequests.forEach(discoveryPathRequests::remove);
                    if (isFalse(staleDiscoveryPathRequests.isEmpty())) {
                        log.debug("Removed {} waiting path requests", staleDiscoveryPathRequests.size());
                    }

                    staleTunnels.forEach(tunnels::remove);
                    if (isFalse(staleTunnels.isEmpty())) {
                        log.debug("Removed {} tunnels", staleTunnels.size());
                    }

                    var i = 0;
                    for (String destinationHash : stalePathStates) {
                        pathStates.remove(destinationHash);
                        i++;
                    }

                    if (i > 0) {
                        if (i == 1) {
                            log.debug("Removed {} path state entry", i);
                        } else {
                            log.debug("Removed {} path state entries", i);
                        }
                    }

                    tablesLastCulled.set(Instant.now());
                }
                long _cullMs = System.currentTimeMillis() - _t; _t = System.currentTimeMillis();

                // Expire timed blackhole entries
                var expiredBlackholes = new LinkedList<String>();
                var now = Instant.now();
                for (Map.Entry<String, BlackholeEntry> bhEntry : blackholedIdentities.entrySet()) {
                    if (bhEntry.getValue().getUntil() != null && now.isAfter(bhEntry.getValue().getUntil())) {
                        expiredBlackholes.add(bhEntry.getKey());
                    }
                }
                if (isFalse(expiredBlackholes.isEmpty())) {
                    expiredBlackholes.forEach(blackholedIdentities::remove);
                    log.debug("Expired {} timed blackhole entries", expiredBlackholes.size());
                    persistBlacklist();
                }

                if (Instant.now().isAfter(interfaceLastJobs.get().plusSeconds(interfaceJobsInterval.get().toSeconds()))) {
                    prioritizeInterfaces();
                    for (ConnectionInterface anInterface : interfaces) {
                        // Evaluating the limit here advances the burst state machine
                        // even when no traffic is arriving, which is what lets a burst
                        // release once a storm stops (RNS/Transport.py:1151-1154).
                        anInterface.shouldIngressLimit();
                        anInterface.shouldIngressLimitPr();
                        anInterface.processHeldAnnounces();
                    }
                    interfaceLastJobs.set(Instant.now());
                }
                long _ifaceMs = System.currentTimeMillis() - _t;
                long _totalMs = System.currentTimeMillis() - jobsLockAcquiredAt;
                if (_totalMs > 200) {
                    log.warn("jobs() slow sections: links={}ms receipts={}ms announces={}ms cull={}ms iface={}ms total={}ms",
                            _linksMs, _receiptsMs, _announcesMs, _cullMs, _ifaceMs, _totalMs);
                }

            } catch (Exception e) {
                log.error("An exception occurred while running Transport jobs.", e);
            } finally {
                // Unlock BEFORE logging: log.warn() allocates (string format + autoboxing) and can
                // itself throw OutOfMemoryError under heap pressure, which would skip unlock() and
                // leak the lock forever. Capture timing into primitives first, release the lock,
                // then log.
                long jobsHeldMs = System.currentTimeMillis() - jobsLockAcquiredAt;
                try {
                    jobsLock.unlock();
                } catch (IllegalMonitorStateException e) {
                    log.warn("jobsLock unlock failed (not held by current thread)", e);
                }
                if (jobsHeldMs > 200) {
                    log.warn("jobs() held jobsLock for {}ms (thread={})", jobsHeldMs, Thread.currentThread().getName());
                }
            }
        } else {
            //Transport jobs were locked, do nothing
        }

        outgoing.forEach(Packet::send);

        // Flush deferred receipt checks AFTER releasing jobsLock to prevent ABBA deadlock:
        // checkTimeout() can fire packet delivery callback → channel.lock; if jobsLock were still
        // held, and another thread held channel.lock spinning for jobsLock, we would deadlock.
        for (Runnable r : deferredReceiptChecks) {
            try { r.run(); } catch (Exception e) { log.error("Error in deferred receipt check", e); }
        }

        for (String destinationHashString : pathRequestList.keySet()) {
            blockedIf = pathRequestList.get(destinationHashString);
            if (isNull(blockedIf)) {
                requestPath(decodeHex(destinationHashString), null, null, false);
            } else {
                for (ConnectionInterface anInterface : interfaces) {
                    if (isFalse(Objects.equals(anInterface, blockedIf))) {
//                        log.debug("Transmitting path request on {}", anInterface);
                        requestPath(decodeHex(destinationHashString), anInterface, null, false);
                    } else {
//                        log.debug("Blocking path request on {}", anInterface);
                    }
                }
            }
        }
    }

    public boolean markPathResponsive(byte[] destinationHash) {
        if (destinationTable.containsKey(encodeHexString(destinationHash))) {
            pathStates.put(encodeHexString(destinationHash), STATE_RESPONSIVE);
            return true;
        }

        return false;
    }

    public boolean markPathUnknownState(byte[] destinationHash) {
        if (destinationTable.containsKey(encodeHexString(destinationHash))) {
            pathStates.put(encodeHexString(destinationHash), STATE_UNKNOWN);
            return true;
        }

        return false;
    }

    public boolean markPathUnresponsive(byte[] destinationHash) {
        if (destinationTable.containsKey(encodeHexString(destinationHash))) {
            pathStates.put(encodeHexString(destinationHash), STATE_UNRESPONSIVE);
            return true;
        }

        return false;
    }

    private boolean pathIsUnresponsive(byte[] destinationHash) {
        if (pathStates.containsKey(encodeHexString(destinationHash))) {
            return pathStates.get(encodeHexString(destinationHash)) == STATE_UNRESPONSIVE;
        }

        return false;
    }

    /**
     * @param anInterface
     * @return proof timeout in seconds
     */
    private long extraLinkProofTimeout(ConnectionInterface anInterface) {
        if (nonNull(anInterface)) {
            return (1 / anInterface.getBitrate() * 8) * MTU;
        }

        return 0;
    }

    public boolean expirePath(byte[] destinationHash) {
        if (destinationTable.containsKey(encodeHexString(destinationHash))) {
            var entry = destinationTable.get(encodeHexString(destinationHash));
            entry.setTimestamp(Instant.EPOCH);
            tablesLastCulled.set(Instant.EPOCH);

            return true;
        }

        return false;
    }

    /**
     * Add an identity hash to the blackhole table, preventing its announces and
     * path table entries from being processed.
     *
     * @param identityHash  truncated identity hash (16 bytes)
     * @param until         optional expiry; {@code null} means never expires
     * @param reason        optional human-readable reason
     */
    public void blackholeIdentity(byte[] identityHash, Instant until, String reason) {
        var key = encodeHexString(identityHash);
        var entry = new BlackholeEntry(encodeHexString(identity.getHash()), until, reason);
        blackholedIdentities.put(key, entry);
        log.debug("Blackholed identity {}{}", key, reason != null ? " (" + reason + ")" : "");
        persistBlacklist();
        removeBlackholedPaths();
    }

    /**
     * Remove an identity hash from the blackhole table.
     *
     * @param identityHash  truncated identity hash (16 bytes)
     */
    public void unblackholeIdentity(byte[] identityHash) {
        var key = encodeHexString(identityHash);
        if (blackholedIdentities.remove(key) != null) {
            log.debug("Removed {} from blackhole table", key);
            persistBlacklist();
        }
    }

    /**
     * Persist all locally-sourced blackhole entries to
     * {@code {storagepath}/blackhole/local} as a msgpack-encoded list of maps.
     */
    @SneakyThrows
    private void persistBlacklist() {
        var blackholePath = owner.getStoragePath().resolve("blackhole");
        java.nio.file.Files.createDirectories(blackholePath);
        var filePath = blackholePath.resolve("local");

        var localSource = encodeHexString(identity.getHash());
        var list = new ArrayList<Map<String, Object>>();
        for (Map.Entry<String, BlackholeEntry> e : blackholedIdentities.entrySet()) {
            if (localSource.equals(e.getValue().getSource())) {
                var m = new HashMap<String, Object>();
                m.put("identity_hash", e.getKey());
                m.put("source", e.getValue().getSource());
                m.put("until", e.getValue().getUntil() != null ? e.getValue().getUntil().getEpochSecond() : null);
                m.put("reason", e.getValue().getReason());
                list.add(m);
            }
        }

        var mapper = new MessagePackMapper();
        var tmp = filePath.getParent().resolve(filePath.getFileName() + ".tmp");
        java.nio.file.Files.write(tmp, mapper.writeValueAsBytes(list));
        java.nio.file.Files.move(tmp, filePath, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        log.debug("Persisted {} blackhole entries to storage", list.size());
    }

    /**
     * Load locally-persisted blackhole entries from storage at startup.
     * Called from {@link #init()}.
     */
    @SneakyThrows
    private void reloadBlacklist() {
        var filePath = owner.getStoragePath().resolve("blackhole").resolve("local");
        if (java.nio.file.Files.notExists(filePath)) {
            return;
        }
        try {
            var mapper = new MessagePackMapper();
            var data = java.nio.file.Files.readAllBytes(filePath);
            var list = mapper.readValue(data, new TypeReference<List<Map<String, Object>>>() {});
            for (Map<String, Object> m : list) {
                var key = (String) m.get("identity_hash");
                var source = (String) m.get("source");
                Instant until = null;
                if (m.get("until") instanceof Number) {
                    until = Instant.ofEpochSecond(((Number) m.get("until")).longValue());
                }
                var reason = m.get("reason") instanceof String ? (String) m.get("reason") : null;
                blackholedIdentities.put(key, new BlackholeEntry(source, until, reason));
            }
            log.debug("Loaded {} blackhole entries from storage", list.size());
        } catch (Exception e) {
            log.warn("Failed to load blackhole list from storage", e);
        }
    }

    /**
     * Expire all destination-table paths whose identity is currently blackholed.
     */
    private void removeBlackholedPaths() {
        for (String destinationHashHex : destinationTable.keySet()) {
            try {
                var destinationHashBytes = decodeHex(destinationHashHex);
                var knownIdentity = recall(destinationHashBytes);
                if (knownIdentity != null) {
                    var identityHex = encodeHexString(knownIdentity.getHash());
                    if (blackholedIdentities.containsKey(identityHex)) {
                        expirePath(destinationHashBytes);
                        log.debug("Expired path to blackholed identity {} (destination {})", identityHex, destinationHashHex);
                    }
                }
            } catch (Exception e) {
                // decodeHex or identity recall failure — skip
            }
        }
    }

    public synchronized void synthesizeTunnel(@NonNull final ConnectionInterface iface) {
        var interfaceHash = iface.getHash();
        var publicKey = identity.getPublicKey();
        var randomHash = getRandomHash();

        var tunnelIdData = concatArrays(publicKey, interfaceHash);
        var tunnelId = fullHash(tunnelIdData);

        var signedData = concatArrays(tunnelIdData, randomHash);
        var signature = identity.sign(signedData);

        var data = concatArrays(signedData, signature);

        var tnlSnthDst = new Destination(null, OUT, PLAIN, APP_NAME, "tunnel", "synthesize");

        var packet = new Packet(tnlSnthDst, data, DATA, BROADCAST, HEADER_1, iface);
        packet.send();

        iface.setWantsTunnel(false);
    }
}
