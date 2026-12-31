package io.reticulum.constant;

import io.reticulum.interfaces.InterfaceMode;
import io.reticulum.stamp.StampConfig;

import java.util.List;

import static io.reticulum.constant.LinkConstant.STALE_TIME;
import static io.reticulum.interfaces.InterfaceMode.MODE_ACCESS_POINT;
import static io.reticulum.interfaces.InterfaceMode.MODE_BOUNDARY;
import static io.reticulum.interfaces.InterfaceMode.MODE_GATEWAY;
import static io.reticulum.interfaces.InterfaceMode.MODE_INTERNAL;
import static io.reticulum.interfaces.InterfaceMode.MODE_ROAMING;

public class TransportConstant {

    public static final List<InterfaceMode> DISCOVER_PATHS_FOR =
            List.of(MODE_ACCESS_POINT, MODE_GATEWAY, MODE_ROAMING, MODE_INTERNAL);

    /**
     * Interface modes a boundary-mode path request may be recursed onto.
     * Mirrors {@code Interface.BOUNDARY_SEARCH_MODES}.
     */
    public static final List<InterfaceMode> BOUNDARY_SEARCH_MODES = List.of(MODE_BOUNDARY, MODE_GATEWAY);

    public static final byte REACHABILITY_UNREACHABLE = 0x00;
    public static final byte REACHABILITY_DIRECT = 0x01;
    public static final byte REACHABILITY_TRANSPORT = 0x02;

    public static final String APP_NAME = "rnstransport";

    public static final long JOB_INTERVAL = 250; //ms

    /**
     * Maximum amount of hops that Reticulum will transport a packet.
     */
    public static final int PATHFINDER_M = 128;       // Max hops

    public static final int PATHFINDER_R = 1;          // Retransmit retries
    public static final int PATHFINDER_G = 5;         // Retry grace period
    public static final long PATHFINDER_RW = 500;      // Random window for announce rebroadcast
    public static final int PATHFINDER_E = 60 * 60 * 24 * 7; // Path expiration of one week
    public static final int AP_PATH_TIME = 60 * 60 * 24;  // Path expiration of one day for Access Point paths
    public static final int ROAMING_PATH_TIME = 60 * 60 * 6;   // Path expiration of 6 hours for Roaming paths

    // TODO: Calculate an optimal number for this in
    // various situations
    public static final int LOCAL_REBROADCASTS_MAX = 2;        // How many local rebroadcasts of an announce is allowed

    public static final int PATH_REQUEST_TIMEOUT = 15;        // Default timuout for client path requests in seconds
    /**
     * milliseconds
     */
    public static final long PATH_REQUEST_GRACE = 400;     // Grace time before a path announcement is made, allows directly reachable peers to respond first
    public static final long PATH_REQUEST_RG = 1500;     // Extra grace time [ms] for roaming-mode interfaces to allow more suitable peers to respond first
    public static final int PATH_REQUEST_MI = 20;       // Minimum interval in seconds for automated path requests
    /**
     * Seconds after a path request during which an announce for the requested destination
     * counts as its answer and is exempt from ingress limiting.
     */
    public static final int PATH_REQUEST_GATE_TIMEOUT = 45;
    /** Poll interval [ms] while awaiting a path in Transport.awaitPath. */
    public static final long AWAIT_PATH_POLL_INTERVAL = 50;

    /**
     * Whether a link proof arriving over an unexpected hop count may re-balance
     * the recorded path. Mirrors {@code Transport.ALLOW_LINK_PATH_REBALANCE}.
     */
    public static final boolean ALLOW_LINK_PATH_REBALANCE = true;
    /** Default interface gravity. */
    public static final int DEFAULT_GRAVITY = 0;
    public static final long LINK_TIMEOUT = (long) (STALE_TIME * 1.25);
    public static final int REVERSE_TIMEOUT = 3 * 60;      // Reverse table entries removed after 3 minutes (3 minutes from Python RNS 1.6.x; 1.5.5 still used 8 minutes)
    public static final int DESTINATION_TIMEOUT = 60 * 60 * 24 * 7;   // Destination table entries are removed if unused for one week
    public static final int MAX_RECEIPTS = 1024;   // Maximum number of receipts to keep track of
    public static final int MAX_RATE_TIMESTAMPS = 16;  // Maximum number of announce timestamps to keep per destination
    public static final int LOCAL_CLIENT_CACHE_MAXSIZE = 512; //
    public static final long LINKS_CHECK_INTERVAL = 1000; //ms
    public static final long RECEIPTS_CHECK_INTERVAL = 1000; //ms
    public static final long ANNOUNCES_CHECK_INTERVAL = 1000; //ms
    public static final int HASHLIST_MAXSIZE = 1000000;
    public static final int MAX_PR_TAGS = 32_000;
    public static final long TABLES_CULL_INTERVAL = 5_000; //ms

    /** Linger time for never-used paths on non-leaf transport instances. */
    // Python RNS 1.6.2: UNUSED_PATH_LINGER = 60*60*1.75 (seconds)
    public static final long UNUSED_PATH_LINGER = (long) (60 * 60 * 1.75); // 1.75 hours (6300s)
    /** Linger time for never-used paths on leaf (non-transport) instances. */
    public static final long UNUSED_PATH_LINGER_LEAF = 60 * 12; // 12 minutes
    /** Linger time for pathless and never-used destinations. */
    public static final long UNUSED_DESTINATION_LINGER = 60 * 6; // 6 minutes

    // Stamp / proof-of-work constants (Python RNS 1.6.2 defaults).
    /**
     * Legacy-mode escape hatch for the livetest harness. When
     * {@code RNS_STAMP_COMPAT} (or {@code reticulum.stamp.compat}) is set to
     * anything other than {@code "0"}, the whole stamp machinery is switched
     * off, exactly like the reference-side livetest shim does, so the pre-1.6
     * wire behaviour can still be exercised. Unset means stock 1.6.2
     * behaviour, and production runs never set it.
     */
        /**
     * Compat escape hatch — non-zero {@code RNS_STAMP_COMPAT} /
     * {@code reticulum.stamp.compat} switches generation and enforcement
     * off together (livetest bisect hook); unset means stock 1.6.2
     * semantics. Final: read once at class load.
     */
    public static final boolean STAMP_COMPAT = isStampCompatMode();

    /**
     * Runtime stamp policy, armed once at node start by
     * {@link StampConfig#resolve(java.util.Map)} via {@link #applyStampConfig}.
     *
     * <p>This release's defaults: generate stamps, do not enforce them, so
     * mixed 1.7.x / 1.6.x / Python-1.5.5 deployments keep talking while
     * every node gets a stamp generator. Stock 1.6.2 behaviour is one
     * config line away ({@code stamps: enforce_stamps: true});
     * {@code RNS_STAMP_COMPAT} remains the full escape hatch.
     */
    public static boolean STAMPS_ENABLED = true;
    public static boolean STAMPS_ENFORCED = false;
    public static boolean LR_STAMPS_ENFORCED = false;
    public static boolean STAMP_DESTINATIONS = true;
    public static boolean STAMP_PRS = true;
    public static boolean STAMP_LRS = true;

    /** Re-arm the six runtime flags from the resolved {@link StampConfig}. */
    public static void applyStampConfig() {
        STAMPS_ENABLED = StampConfig.isStampsEnabled();
        STAMPS_ENFORCED = StampConfig.isStampsEnforced();
        LR_STAMPS_ENFORCED = StampConfig.isLrStampsEnforced();
        STAMP_DESTINATIONS = StampConfig.isStampDestinations();
        STAMP_PRS = StampConfig.isStampPrs();
        STAMP_LRS = StampConfig.isStampLrs();
    }
    public static final boolean ALWAYS_STAMP_LRS = !STAMP_COMPAT;     // Stamp link requests even without announced cost
    public static final int STAMP_COST_CAP = 100;            // Global hard cap on stamp cost
    public static final int LINK_COST_CAP = 40;              // Global hard cap on link request cost
    public static final double DESTINATION_COST = stampDifficulty(23.5);    // Default required announce cost
    public static final double DESTINATION_VALUE = stampDifficulty(25.0);   // Default target value for emitted announces
    public static final double PR_COST = stampDifficulty(15.8);             // Default required path request cost
    public static final double PR_VALUE = stampDifficulty(15.8);            // Default target value for emitted path requests
    public static final double LR_COST = stampDifficulty(12.5);             // Default link request cost

    /**
     * Returns {@code fallback} unless the {@code RNS_STAMP_LEVEL} environment
     * variable (or {@code reticulum.stamp.level} system property) requests a
     * lower uniform stamp difficulty. The value only affects how much work is
     * required, never the wire algorithm; livetests use it so that the
     * reference's single-core Python miner does not need ~30s per announce.
     * Production runs leave it unset and get the exact RNS 1.6.2 defaults.
     */
    private static double stampDifficulty(double fallback) {
        String override = System.getProperty("reticulum.stamp.level");
        if (override == null || override.isBlank()) {
            override = System.getenv("RNS_STAMP_LEVEL");
        }
        if (override == null || override.isBlank()) {
            return fallback;
        }
        try {
            double value = Double.parseDouble(override.trim());
            return value >= 0 && value <= STAMP_COST_CAP ? value : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static boolean isStampCompatMode() {
        String override = System.getProperty("reticulum.stamp.compat");
        if (override == null || override.isBlank()) {
            override = System.getenv("RNS_STAMP_COMPAT");
        }

        return override != null && !override.isBlank() && !"0".equals(override.trim());
    }

    /**
     * Cap on the number of most-recent random blobs kept per destination in
     * {@code Hops.randomBlobs}. Without a cap the list grows monotonically —
     * one blob per unique announce heard — and is fully serialized on every
     * 12-hour {@code savePathTable()} dump, which on public transport-enabled
     * nodes has been observed to drive the Nitrite jreticulum.db file into
     * multi-gigabyte territory. 128 keeps a replay-detection window that
     * comfortably covers any realistic announce rate while bounding
     * per-destination footprint to ~1 KB.
     */
    public static final int MAX_RANDOM_BLOBS = 64;
    public static final int PERSIST_RANDOM_BLOBS = 32;   // Max random blobs to persist to disk (Python constant)

}
