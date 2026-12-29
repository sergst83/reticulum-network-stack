package io.reticulum.cryptography;

import io.reticulum.utils.IdentityUtils;

import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static io.reticulum.constant.TransportConstant.STAMP_COST_CAP;

/**
 * Proof-of-work stamps (Python RNS 1.6.2 compatible).
 *
 * <p>Port of the fixed-point cost/value scheme and the stamp validation/generation
 * primitives from {@code RNS/Stamps.py}. The algorithm and the authoritative
 * mantissa table (TAB) are reproduced verbatim so that stamps generated and
 * validated here are numerically identical to the reference implementation.</p>
 *
 * <p>Two flavours exist on the wire:</p>
 * <ul>
 *   <li><b>Detached stamps</b> ({@link #generateStamp}) — a short random blob
 *       (14 bytes for announces and path requests) whose SHA-256 together with a
 *       workblock meets the target.</li>
 *   <li><b>Key stamps</b> ({@link #generateStampedKey}) — a freshly generated
 *       X25519 public key used directly as the stamp for link requests.</li>
 * </ul>
 */
public final class Stamp {

    /** Detached stamp size used by interface discovery. */
    public static final int STAMP_SIZE = 32;
    /** Detached stamp size used by announces, path requests and destination stamps. */
    public static final int STAMPLENGTH = 14;

    public static final int WORKBLOCK_EXPAND_CHUNK = 256;
    public static final int WORKBLOCK_EXPAND_ROUNDS = 0;

    public static final int MANTISSA_BITS = 33;
    public static final int COST_FP_BITS = 8;
    public static final int COST_FP = 1 << COST_FP_BITS; // 256

    // TAB[f] = floor(2^33 * 2^(f/256)), f = 0..255.
    // Authoritative values from RNS/Stamps.py. Do not regenerate or recompute.
    // TAB_DIGEST = 55ba3ce1df224895b0dfdc102eb4359fc2f5a7efefee68df0cc90c8a8ac24f48
    private static final long[] TAB = new long[]{
        0x200000000L, 0x201635f4bL, 0x202c7b53fL, 0x2042d0287L, 0x2059347ceL, 0x206fa85c2L, 0x20862bd0dL,
        0x209cbee5eL, 0x20b361a62L, 0x20ca141c7L, 0x20e0d653bL, 0x20f7a856eL, 0x210e8a30eL, 0x21257beccL,
        0x213c7d958L, 0x21538f363L, 0x216ab0d9fL, 0x2181e28bcL, 0x21992456eL, 0x21b076467L, 0x21c7d865aL,
        0x21df4abfbL, 0x21f6cd5ffL, 0x220e6051aL, 0x222603a02L, 0x223db756bL, 0x22557b80dL, 0x226d5029eL,
        0x2285355d5L, 0x229d2b269L, 0x22b531914L, 0x22cd48a8eL, 0x22e57078fL, 0x22fda90d2L, 0x2315f2711L,
        0x232e4cb06L, 0x2346b7d6dL, 0x235f33f02L, 0x2377c1080L, 0x23905f2a5L, 0x23a90e62dL, 0x23c1cebd6L,
        0x23daa045fL, 0x23f383087L, 0x240c7710cL, 0x24257c6afL, 0x243e9322fL, 0x2457bb44fL, 0x2470f4dceL,
        0x248a3ff70L, 0x24a39c9f6L, 0x24bd0ae23L, 0x24d68acbcL, 0x24f01c683L, 0x2509bfc3eL, 0x252374eb2L,
        0x253d3bea3L, 0x255714cdaL, 0x2570ffa1bL, 0x258afc72eL, 0x25a50b4dcL, 0x25bf2c3ecL, 0x25d95f527L,
        0x25f3a4957L, 0x260dfc146L, 0x262865dbdL, 0x2642e1f89L, 0x265d70775L, 0x26781164cL, 0x2692c4cdcL,
        0x26ad8abf2L, 0x26c86345bL, 0x26e34e6e7L, 0x26fe4c463L, 0x27195cda0L, 0x27348036eL, 0x274fb669cL,
        0x276aff7fdL, 0x27865b862L, 0x27a1ca89dL, 0x27bd4c982L, 0x27d8e1be3L, 0x27f48a095L, 0x28104586cL,
        0x282c1443eL, 0x2847f64e1L, 0x2863ebb2aL, 0x287ff47f0L, 0x289c10c0cL, 0x28b840854L, 0x28d483da3L,
        0x28f0dacd1L, 0x290d456b8L, 0x2929c3c32L, 0x294655e1aL, 0x2962fbd4dL, 0x297fb5aa6L, 0x299c83702L,
        0x29b96533fL, 0x29d65b03bL, 0x29f364ed3L, 0x2a1082fe8L, 0x2a2db5459L, 0x2a4afbd07L, 0x2a6856ad3L,
        0x2a85c5e9eL, 0x2aa34994bL, 0x2ac0e1bbdL, 0x2ade8e6d6L, 0x2afc4fb7cL, 0x2b1a25a92L, 0x2b38104ffL,
        0x2b560fba9L, 0x2b7423f75L, 0x2b924d14bL, 0x2bb08b213L, 0x2bcede2b5L, 0x2bed4641bL, 0x2c0bc372eL,
        0x2c2a55cd9L, 0x2c48fd607L, 0x2c67ba3a3L, 0x2c868c699L, 0x2ca573fd7L, 0x2cc47104aL, 0x2ce3838e1L,
        0x2d02aba89L, 0x2d21e9633L, 0x2d413cccfL, 0x2d60a5f4eL, 0x2d8024ea1L, 0x2d9fb9bbaL, 0x2dbf6478cL,
        0x2ddf2530bL, 0x2dfefbf2aL, 0x2e1ee8cdeL, 0x2e3eebd1dL, 0x2e5f050ddL, 0x2e7f34914L, 0x2e9f7a6baL,
        0x2ebfd6ac8L, 0x2ee049635L, 0x2f00d29fbL, 0x2f2172715L, 0x2f4228e7dL, 0x2f62f612eL, 0x2f83da026L,
        0x2fa4d4c5fL, 0x2fc5e66d9L, 0x2fe70f092L, 0x30084ea87L, 0x3029a55baL, 0x304b13329L, 0x306c983d7L,
        0x308e348c4L, 0x30afe82f3L, 0x30d1b3368L, 0x30f395b26L, 0x31158fb31L, 0x3137a148fL, 0x3159ca845L,
        0x317c0b75aL, 0x319e642d6L, 0x31c0d4bc1L, 0x31e35d322L, 0x3205fda05L, 0x3228b6172L, 0x324b86a75L,
        0x326e6f619L, 0x32917056bL, 0x32b489979L, 0x32d7bb34eL, 0x32fb053fbL, 0x331e67c8fL, 0x3341e2e19L,
        0x3365769aaL, 0x338923054L, 0x33ace8329L, 0x33d0c633cL, 0x33f4bd1a0L, 0x3418ccf6bL, 0x343cf5db1L,
        0x346137d89L, 0x348593008L, 0x34aa07647L, 0x34ce9515eL, 0x34f33c266L, 0x3517fca78L, 0x353cd6aafL,
        0x3561ca426L, 0x3586d77faL, 0x35abfe747L, 0x35d13f32bL, 0x35f699cc4L, 0x361c0e531L, 0x36419cd93L,
        0x366745709L, 0x368d082b6L, 0x36b2e51bcL, 0x36d8dc53eL, 0x36feede5fL, 0x372519e44L, 0x374b60614L,
        0x3771c16f3L, 0x37983d209L, 0x37bed387eL, 0x37e584b7aL, 0x380c50c28L, 0x383337bb0L, 0x385a39b3fL,
        0x388156bffL, 0x38a88ef1fL, 0x38cfe25caL, 0x38f751131L, 0x391edb280L, 0x394680aeaL, 0x396e41b9dL,
        0x39961e5cdL, 0x39be16aabL, 0x39e62ab6bL, 0x3a0e5a940L, 0x3a36a6561L, 0x3a5f0e101L, 0x3a8791d59L,
        0x3ab031b9fL, 0x3ad8edd0cL, 0x3b01c62d9L, 0x3b2abae3fL, 0x3b53cc07bL, 0x3b7cf9ac7L, 0x3ba643e60L,
        0x3bcfaac83L, 0x3bf92e66fL, 0x3c22ced63L, 0x3c4c8c29eL, 0x3c7666762L, 0x3ca05dcf1L, 0x3cca7248cL,
        0x3cf4a3f78L, 0x3d1ef2ef9L, 0x3d495f454L, 0x3d73e90cfL, 0x3d9e905b1L, 0x3dc955443L, 0x3df437dccL,
        0x3e1f38396L, 0x3e4a566edL, 0x3e759291bL, 0x3ea0ecb6dL, 0x3ecc64f31L, 0x3ef7fb5b3L, 0x3f23b0044L,
        0x3f4f83033L, 0x3f7b746d2L, 0x3fa784571L, 0x3fd3b2d65L,
    };

    private static final SecureRandom RANDOM = new SecureRandom();

    static {
        if (TAB.length != COST_FP) {
            throw new IllegalStateException("Stamp TAB invariant violated: " + TAB.length);
        }
    }

    private Stamp() {
    }

    // ── Cost fixed-point representation ───────────────────────────────────────

    public static int costToFp(double cost) {
        long v = Math.round(cost * COST_FP);
        if (v < 0) {
            v = 0;
        }
        long cap = (long) STAMP_COST_CAP * COST_FP;
        if (v > cap) {
            v = cap;
        }
        return (int) v;
    }

    public static byte[] fpToBytes(int fp) {
        return new byte[]{(byte) ((fp >> COST_FP_BITS) & 0xFF), (byte) (fp & 0xFF)};
    }

    public static byte[] costToBytes(double cost) {
        return fpToBytes(costToFp(cost));
    }

    public static int fpFromBytes(byte[] b) {
        return ((b[0] & 0xFF) << COST_FP_BITS) | (b[1] & 0xFF);
    }

    public static double costFromFp(int fp) {
        return ((double) fp) / COST_FP;
    }

    public static double costFromBytes(byte[] b) {
        return costFromFp(fpFromBytes(b));
    }

    public static double quantizeCost(double cost) {
        return costFromFp(costToFp(cost));
    }

    /** Binary-search upper bound ({@code bisect_right}) over the TAB. */
    private static int bisectRight(long value) {
        int lo = 0;
        int hi = TAB.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (value < TAB[mid]) {
                hi = mid;
            } else {
                lo = mid + 1;
            }
        }
        return lo;
    }

    /** The numeric target a SHA-256 product must not exceed for a given fixed-point cost. */
    public static BigInteger targetFromFp(int fp) {
        if (fp < 0 || fp > STAMP_COST_CAP * COST_FP) {
            throw new IllegalArgumentException("Invalid fixed-point cost: " + fp);
        }
        int total = 256 * COST_FP - fp;
        int i = total / COST_FP;
        int f = total % COST_FP;
        BigInteger mantissa = BigInteger.valueOf(TAB[f]);
        // (TAB[f] << i) >> MANTISSA_BITS
        return mantissa.shiftLeft(i).shiftRight(MANTISSA_BITS);
    }

    public static BigInteger targetFromCost(double cost) {
        return targetFromFp(costToFp(cost));
    }

    // ── Value / validation ────────────────────────────────────────────────────

    /**
     * Returns the stamp value, in the 0.0–256.0 fixed-point range, for the given
     * workblock and stamp. Port of {@code RNS.Stamps.stamp_value}.
     */
    public static double stampValue(byte[] workblock, byte[] stamp) {
        return valueFromProduct(fullHashOrEmpty(workblock, stamp));
    }

    private static double valueFromProduct(byte[] product) {
        BigInteger hn = new BigInteger(1, product);
        if (hn.signum() == 0) {
            return 256.0;
        }
        int nb = MANTISSA_BITS + 1;
        int bl = hn.bitLength();
        int lz = 256 - bl;

        long mn;
        if (bl > nb) {
            mn = hn.shiftRight(bl - nb).longValue();
        } else {
            mn = hn.shiftLeft(nb - bl).longValue();
        }

        int valueFp = ((lz + 1) << COST_FP_BITS) - bisectRight(mn);
        return costFromFp(valueFp);
    }

    public static boolean stampValid(byte[] stamp, double targetCost, byte[] workblock) {
        BigInteger target = targetFromFp(costToFp(targetCost));
        byte[] product = fullHashOrEmpty(workblock, stamp);
        return new BigInteger(1, product).compareTo(target) <= 0;
    }

    private static byte[] fullHashOrEmpty(byte[] workblock, byte[] stamp) {
        if (workblock == null || workblock.length == 0) {
            return IdentityUtils.fullHash(stamp == null ? new byte[0] : stamp);
        }
        return IdentityUtils.fullHash(IdentityUtils.concatArrays(workblock, stamp));
    }

    // ── Workblock ─────────────────────────────────────────────────────────────

    /**
     * Port of {@code RNS.Stamps._stamp_workblock}. All default RNS 1.6.2 paths
     * use {@code expand_rounds=0}, in which case the material is returned as-is.
     */
    public static byte[] stampWorkblock(byte[] material, int expandRounds) {
        if (expandRounds <= 0) {
            return material;
        }
        byte[] workblock = new byte[0];
        for (int n = 0; n < expandRounds; n++) {
            byte[] pn = msgpackInt(n);
            byte[] salt = IdentityUtils.fullHash(IdentityUtils.concatArrays(material, pn));
            byte[] chunk = IdentityUtils.hkdf(WORKBLOCK_EXPAND_CHUNK, material, salt, null);
            workblock = IdentityUtils.concatArrays(workblock, chunk);
        }
        return workblock;
    }

    private static byte[] msgpackInt(int n) {
        if (n >= 0 && n < 0x80) {
            return new byte[]{(byte) n};
        }
        if (n <= 0xFF) {
            return new byte[]{(byte) 0xCC, (byte) n};
        }
        if (n <= 0xFFFF) {
            return new byte[]{(byte) 0xCD, (byte) (n >> 8), (byte) n};
        }
        return new byte[]{(byte) 0xCE, (byte) (n >> 24), (byte) (n >> 16), (byte) (n >> 8), (byte) n};
    }

    // ── Generation ────────────────────────────────────────────────────────────

    /** Result of detached stamp generation. */
    public static final class StampResult {
        public final byte[] stamp;
        public final double value;

        public StampResult(byte[] stamp, double value) {
            this.stamp = stamp;
            this.value = value;
        }
    }

    /** Shared bounded pool for stamp mining — stops the per-call worker-thread
     *  churn (up to 8 fresh threads per stamp) and moves mining off the
     *  caller's thread. Daemon workers, named threads, bounded queue with
     *  abort-on-saturation: callers wait for a slot instead of mining on the
     *  calling thread, so an inbound I/O path with a short deadline never
     *  blocks past it and never mines itself. */
    private static final Object executorLock = new Object();
    private static ExecutorService stampExecutor;
    private static volatile boolean executorShutdown;

    static ExecutorService stampExecutor() {
        synchronized (executorLock) {
            if (executorShutdown) {
                return null;
            }
            if (stampExecutor == null) {
                int maxThreads = Math.max(1, Math.min(Runtime.getRuntime().availableProcessors(), 8));
                ThreadFactory factory = r -> {
                    Thread t = new Thread(r, "stamp-gen-pooled");
                    t.setDaemon(true);
                    return t;
                };
                stampExecutor = new ThreadPoolExecutor(
                        maxThreads, maxThreads, 0L, TimeUnit.MILLISECONDS,
                        new LinkedBlockingQueue<>(128), factory,
                        new ThreadPoolExecutor.AbortPolicy());
            }
            return stampExecutor;
        }
    }

    /** Idempotent pool teardown from the node exit path / {@code Reticulum.stop()}. */
    public static void shutdownExecutor() {
        ExecutorService pool;
        synchronized (executorLock) {
            pool = stampExecutor;
            stampExecutor = null;
            executorShutdown = true;
        }
        if (pool != null) {
            pool.shutdownNow();
        }
    }

    /** Test-only re-arm: clears the shutdown flag and drops the pooled workers. */
    public static void resetForTest() {
        synchronized (executorLock) {
            executorShutdown = false;
            ExecutorService pool = stampExecutor;
            stampExecutor = null;
            if (pool != null) {
                pool.shutdownNow();
            }
        }
    }

    public static StampResult generateStamp(byte[] material, double stampCost, int expandRounds, int size) {
        return generateStamp(material, stampCost, expandRounds, size, Long.MAX_VALUE);
    }

    /**
     * Generates a stamp whose hash together with the workblock meets the
     * target, mining on the shared pool instead of the caller's thread.
     *
     * @param deadlineMillis if a stamp is not found before this deadline the
     *                        result carries a {@code null} stamp; forwarders
     *                        on the inbound I/O path pass a short deadline and
     *                        fall back to an unstamped path request when
     *                        enforcement is off, so the event loop waits but
     *                        never mines. {@link Long#MAX_VALUE} means no
     *                        deadline (announce stamps, stamped link keys).
     */
    public static StampResult generateStamp(byte[] material, double stampCost, int expandRounds, int size, long deadlineMillis) {
        if (stampCost < 0 || stampCost > STAMP_COST_CAP) {
            throw new IllegalArgumentException("Invalid stamp cost, cannot generate: " + stampCost);
        }
        if (size <= 0) {
            size = STAMP_SIZE;
        }
        byte[] workblock = stampWorkblock(material, expandRounds);
        BigInteger target = targetFromFp(costToFp(stampCost));
        byte[] stamp = findStamp(workblock, target, size, deadlineMillis);
        if (stamp == null) {
            return new StampResult(null, 0.0);
        }
        return new StampResult(stamp, stampValue(workblock, stamp));
    }

    public static StampResult generateStamp(byte[] material, double stampCost) {
        return generateStamp(material, stampCost, WORKBLOCK_EXPAND_ROUNDS, STAMP_SIZE);
    }

    /**
     * Searches for a random stamp whose hash together with the workblock meets
     * the target, on the shared bounded stamp executor ({@link #stampExecutor})
     * instead of spawning up to eight fresh threads per call. The miners run as
     * daemon pool threads named {@code stamp-gen-pooled}; main waits until a
     * stamp is found, the deadline passes or the caller interrupts.
     *
     * <p>{@code deadlineMillis} of {@link Long#MAX_VALUE} means no deadline
     * (announce stamps, link-request stamped keys). Callers that forward a
     * stamp on the inbound I/O path pass a short deadline and fall back to an
     * unstamped packet when enforcement is off, so the event loop is blocked
     * waiting, never mining.
     */
    private static byte[] findStamp(byte[] workblock, BigInteger target, int size, long deadlineMillis) {
        // Target equal to or above 2^256 accepts every product; no search needed,
        // so a trivial target is answered without consulting the deadline.
        byte[] targetBytes = toFixed32(target);
        if (targetBytes == null) {
            byte[] stamp = new byte[size];
            RANDOM.nextBytes(stamp);
            return stamp;
        }

        // The deadline is an absolute wall-clock value. If it has already elapsed
        // there is no point submitting workers: returning a stamp a racing worker
        // happened to find after the deadline would break the "no stamp past the
        // deadline" contract (StampParityTest.stampDeadlineSemantics).
        if (System.currentTimeMillis() >= deadlineMillis) {
            return null;
        }

        // After the pool has been torn down (Reticulum.exit path) no new mining
        // work is accepted; callers get a null stamp immediately instead of
        // recreating the pool and waiting on a deadline that never elapses.
        if (executorShutdown) {
            return null;
        }

        final AtomicReference<StampHit> found = new AtomicReference<>();
        final AtomicBoolean stop = new AtomicBoolean(false);

        int workers = Math.max(1, Math.min(Runtime.getRuntime().availableProcessors(), 8));
        ExecutorService pool = stampExecutor();
        if (pool == null) {
            return null;
        }
        Runnable miner = () -> {
            MessageDigest digest = newSha256();
            byte[] stamp = new byte[size];
            byte[] product = new byte[32];
            ThreadLocalRandom rnd = ThreadLocalRandom.current();
            while (!stop.get() && !Thread.currentThread().isInterrupted()) {
                rnd.nextBytes(stamp);
                digest.reset();
                digest.update(workblock);
                digest.update(stamp);
                try {
                    digest.digest(product, 0, 32);
                } catch (java.security.DigestException e) {
                    throw new IllegalStateException("Failed to compute stamp hash", e);
                }
                if (lessThanOrEqual(product, targetBytes)) {
                    if (found.compareAndSet(null, new StampHit(stamp.clone(), System.currentTimeMillis()))) {
                        stop.set(true);
                    }
                }
            }
        };
        for (int w = 0; w < workers; w++) {
            if (!submitMiner(pool, miner, deadlineMillis)) {
                stop.set(true);
                return null;
            }
        }

        try {
            while (found.get() == null && !Thread.currentThread().isInterrupted() && System.currentTimeMillis() < deadlineMillis && !executorShutdown) {
                Thread.sleep(100);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            // Workers exit on their next hash; the pool keeps them for the next call.
            stop.set(true);
        }

        // A stamp mined at or after the deadline is not returned: the deadline
        // is absolute and callers treat a null stamp as "none".
        StampHit hit = found.get();
        return hit != null && hit.foundAtMillis < deadlineMillis ? hit.stamp : null;
    }

    /** A mined stamp together with the wall-clock time it was found. */
    private static final class StampHit {
        final byte[] stamp;
        final long foundAtMillis;

        StampHit(byte[] stamp, long foundAtMillis) {
            this.stamp = stamp;
            this.foundAtMillis = foundAtMillis;
        }
    }

    /**
     * Submits one mining task to the bounded shared pool without ever mining
     * on the caller's thread. When the queue is full, waits for a slot up to
     * the deadline; with {@link Long#MAX_VALUE} it waits until a slot opens or
     * the pool shuts down. This keeps an inbound I/O caller bounded by its
     * deadline even under heavy concurrent stamp generation.
     *
     * @return {@code false} if no slot opened before the deadline or shutdown.
     */
    private static boolean submitMiner(ExecutorService pool, Runnable miner, long deadlineMillis) {
        while (true) {
            try {
                pool.submit(miner);
                return true;
            } catch (RejectedExecutionException e) {
                if (executorShutdown || pool.isShutdown()) {
                    return false;
                }
                long remaining = deadlineMillis - System.currentTimeMillis();
                if (remaining <= 0 || Thread.currentThread().isInterrupted()) {
                    return false;
                }
                try {
                    Thread.sleep(Math.min(10L, remaining));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
    }

    /** Fixed-size big-endian representation, or {@code null} when it exceeds 256 bits. */
    private static byte[] toFixed32(BigInteger value) {
        if (value.bitLength() > 256) {
            return null;
        }
        byte[] raw = value.toByteArray();
        if (raw.length == 32) {
            return raw;
        }
        byte[] out = new byte[32];
        if (raw.length > 32) {
            // BigInteger may prepend a sign byte; take the low 32 bytes.
            System.arraycopy(raw, raw.length - 32, out, 0, 32);
        } else {
            System.arraycopy(raw, 0, out, 32 - raw.length, raw.length);
        }
        return out;
    }

    private static boolean lessThanOrEqual(byte[] product, byte[] target) {
        for (int i = 0; i < 32; i++) {
            int a = product[i] & 0xFF;
            int b = target[i] & 0xFF;
            if (a != b) {
                return a < b;
            }
        }
        return true;
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    // ── Stamped (key-based) stamps ────────────────────────────────────────────

    /** An X25519 keypair whose public key satisfies the stamp cost for some material. */
    public static final class StampedKey {
        public final byte[] privateBytes;
        public final byte[] publicBytes;
        public final double value;

        public StampedKey(byte[] privateBytes, byte[] publicBytes, double value) {
            this.privateBytes = privateBytes;
            this.publicBytes = publicBytes;
            this.value = value;
        }
    }

    /**
     * Generates an X25519 keypair whose public key acts as the stamp for the
     * supplied material. Port of {@code RNS.Stamps.generate_stamped_key}.
     */
    public static StampedKey generateStampedKey(byte[] material, double stampCost) {
        if (material == null) {
            material = new byte[0];
        }
        if (stampCost < 0 || stampCost > STAMP_COST_CAP) {
            throw new IllegalArgumentException("Invalid stamp cost, cannot generate: " + stampCost);
        }
        return generateStampedKey(material, stampCost, Long.MAX_VALUE);
    }

    /**
     * Generates a stamped X25519 keypair with an optional round budget. Returns
     * {@code null} when the budget is exhausted without a valid key.
     */
    public static StampedKey generateStampedKey(byte[] material, double stampCost, long maxRounds) {
        byte[] materialBytes = material == null ? new byte[0] : material;
        BigInteger target = targetFromFp(costToFp(stampCost));
        MessageDigest digest = newSha256();
        byte[] product = new byte[32];
        long rounds = 0;
        while (rounds < maxRounds) {
            var prv = new org.bouncycastle.crypto.params.X25519PrivateKeyParameters(RANDOM);
            byte[] prvBytes = prv.getEncoded();
            byte[] pubBytes = prv.generatePublicKey().getEncoded();
            digest.reset();
            digest.update(materialBytes);
            digest.update(pubBytes);
            try {
                digest.digest(product, 0, 32);
            } catch (java.security.DigestException e) {
                throw new IllegalStateException("Failed to compute stamped key hash", e);
            }
            if (new BigInteger(1, product).compareTo(target) <= 0) {
                double value = valueFromProduct(product);
                return new StampedKey(prvBytes, pubBytes, value);
            }
            rounds++;
        }
        return null;
    }
}
