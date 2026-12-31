package io.reticulum.storage;

import io.reticulum.identity.Identity;
import io.reticulum.identity.IdentityKnownDestination.DestinationData;
import io.reticulum.storage.converter.DestinationDataConverter;
import io.reticulum.storage.converter.DestinationTableConverter;
import io.reticulum.storage.converter.HopEntityConverter;
import io.reticulum.storage.converter.PacketCacheConverter;
import io.reticulum.storage.converter.PacketHashConverter;
import io.reticulum.storage.converter.TransportIdentityConverter;
import io.reticulum.storage.converter.TunnelEntityConverter;
import io.reticulum.storage.decorator.DestinationDataDecorator;
import io.reticulum.storage.entity.DestinationTable;
import io.reticulum.storage.entity.PacketCache;
import io.reticulum.storage.entity.PacketHash;
import io.reticulum.storage.entity.TransportIdentity;
import io.reticulum.storage.entity.TunnelEntity;
import lombok.AccessLevel;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.dizitart.no2.Nitrite;
import org.dizitart.no2.common.mapper.SimpleNitriteMapper;
import org.dizitart.no2.exceptions.NitriteException;
import org.dizitart.no2.exceptions.NitriteIOException;
import org.dizitart.no2.mvstore.MVStoreModule;
import org.h2.mvstore.DataUtils;
import org.h2.mvstore.MVStoreException;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Consumer;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;
import static java.util.function.Function.identity;
import static org.apache.commons.lang3.BooleanUtils.isFalse;
import static java.util.stream.Collectors.toMap;
import static org.dizitart.no2.common.util.Iterables.setOf;

@Slf4j
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class Storage {

    private static volatile Storage STORAGE;

    private static final String DB_NAME = "jreticulum.db";
    private static final String CORRUPT_SUFFIX = ".corrupt";
    private static final long CLOSE_TIMEOUT_MS = 2_000;
    /** Start of the message of Nitrite's NitriteIOException when its MVStore recovery fails. */
    private static final String NITRITE_REPAIR_FAILED = "Failed to repair database";

    //collection names
    public static final String TRANSPORT_IDENTITY = "transport_identity";
    public static final String PACKET_HASH_LIST = "packet_hashlist";
    public static final String DESTINATION_TABLE = "destination_table";
    public static final String TUNNELS = "tunnels";
    public static final String PACKET_CACHE = "cache";
    public static final String KNOWN_DESTINATIONS = "known_destinations";


    private final Nitrite db;

    /** Held shared by every transaction and exclusively by {@link #close()}. */
    private final ReadWriteLock closeLock = new ReentrantReadWriteLock();
    private boolean closed; // guarded by closeLock

    /**
     * Latched once the packet cache is observed to be unavailable (e.g. the
     * underlying Nitrite/MVStore was closed after a disk-full write failure).
     * Used to log a single WARN instead of one per inbound packet — without
     * this guard a stuck store has been observed to spam thousands of
     * identical stack traces in {@code Transport.pathRequestHandler}.
     */
    private final AtomicBoolean packetCacheUnavailableLogged = new AtomicBoolean(false);

    public static Storage getInstance() {
        if (STORAGE == null) {
            throw new IllegalStateException("You have to call start method first to init storage instance");
        }

        return STORAGE;
    }

    /** A store of its own, outside the process-wide instance. For tests. */
    static Storage open(@NonNull final Path storagePath) {
        return new Storage(openOrRecover(storagePath.resolve(DB_NAME)));
    }

    /**
     * Closes the store: pending changes are written and the file is released. Without this the
     * process ended with the store open, possibly in the middle of a background write.
     * <p>
     * Waits for running transactions, but not for ever: a stuck one must not keep the process
     * from ending. Interfaces may still deliver packets afterwards; writes are then dropped and
     * the packet cache reads as empty. Safe to call more than once.
     */
    public void close() {
        try {
            if (isFalse(closeLock.writeLock().tryLock(CLOSE_TIMEOUT_MS, TimeUnit.MILLISECONDS))) {
                log.warn("Store is still being written to after {} ms, leaving it open", CLOSE_TIMEOUT_MS);
                return;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("Interrupted while waiting to close the store, leaving it open");
            return;
        }
        try {
            if (closed) {
                return;
            }
            closed = true;
            db.close();
            log.debug("Store closed");
        } catch (RuntimeException e) {
            log.error("Error while closing the store", e);
        } finally {
            closeLock.writeLock().unlock();
        }
    }

    public static Storage init(@NonNull final Path storagePath) {
        return init(storagePath, StorageOptions.defaults());
    }

    /**
     * Opens the node store with the given options.
     * <p>
     * Options only apply when the store is opened for the first time. A repeated call
     * returns the existing singleton and ignores them: the node is a process-wide
     * instance and MVStore holds a file lock (AGENTS.md, "one node per process").
     *
     * @param storagePath directory that holds {@value #DB_NAME}
     * @param options     encryption/recovery/compression settings; {@code null} means
     *                    {@link StorageOptions#defaults()} (mocked/embedded owners)
     * @return the process-wide store
     */
    public static Storage init(@NonNull final Path storagePath, final StorageOptions options) {
        var effectiveOptions = isNull(options) ? StorageOptions.defaults() : options;
        Storage storage = STORAGE;
        if (storage == null) {
            synchronized (Storage.class) {
                storage = STORAGE;
                if (storage == null) {
                    createDirectory(storagePath);
                    STORAGE = storage = new Storage(openOrRecover(storagePath.resolve(DB_NAME), effectiveOptions));
                }
            }
        }

        return storage;
    }

    /**
     * MVStore refuses to open a file in a directory that does not exist. The stack used
     * to rely on {@code Reticulum} having created {@code storage/} beforehand; embedding
     * hosts that open the store directly get the same guarantee here.
     */
    private static void createDirectory(Path storagePath) {
        try {
            Files.createDirectories(storagePath);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot create store directory " + storagePath, e);
        }
    }

    /**
     * Opens the store and reads every collection once. If the file turns out to be corrupt
     * (an OOM or power loss mid-write: "Chunk N not found"), it is moved aside to
     * {@value #DB_NAME}{@value #CORRUPT_SUFFIX} and an empty store is created. Everything in
     * it is rebuilt at runtime; only the transport identity is regenerated. Previously the
     * exception escaped the Reticulum constructor and the node ran without the mesh until
     * someone deleted the file by hand.
     * <p>
     * A store encrypted with a key the caller no longer has fails the same way: it cannot
     * be read, so it is quarantined and replaced. That is the documented recovery for a
     * lost Keystore key (ADR 0001) — one error line, then the node starts empty.
     */
    static Nitrite openOrRecover(Path dbFile) {
        return openOrRecover(dbFile, StorageOptions.defaults());
    }

    static Nitrite openOrRecover(Path dbFile, StorageOptions options) {
        Nitrite db = null;
        try {
            db = open(dbFile, options);
            readAll(db);
            return db;
        } catch (RuntimeException | AssertionError e) {
            if (isFalse(isStoreCorruption(e))) {
                throw e;
            }
            log.error("{} is corrupt or cannot be decrypted ({}); moving it aside and starting with an empty store",
                    dbFile, e.getMessage());
            closeQuietly(db);
            quarantine(dbFile);
            return open(dbFile, options);
        }
    }

    private static Nitrite open(Path dbFile, StorageOptions options) {
        var config = MVStoreModule.withConfig()
                .filePath(dbFile.toString())
                .compress(options.isCompress())
                .recoveryMode(options.isRecoveryMode());
        if (options.hasEncryption()) {
            config.encryptionKey(options.getEncryptionKey());
        }
        var storeModule = config.build();

        var documentMapper = new SimpleNitriteMapper();
        documentMapper.registerEntityConverter(new TransportIdentityConverter());
        documentMapper.registerEntityConverter(new DestinationDataConverter());
        documentMapper.registerEntityConverter(new PacketHashConverter());
        documentMapper.registerEntityConverter(new DestinationTableConverter());
        documentMapper.registerEntityConverter(new HopEntityConverter());
        documentMapper.registerEntityConverter(new PacketCacheConverter());
        documentMapper.registerEntityConverter(new TunnelEntityConverter());

        return Nitrite.builder()
                .loadModule(storeModule)
                .loadModule(() -> setOf(documentMapper))
                .openOrCreate();
    }

    /**
     * Walks every collection Transport reads, so corrupt pages are found here, where the
     * file can still be replaced, rather than later in the Reticulum constructor. The legacy
     * packet hashlist is skipped: it is only ever cleared, never read.
     */
    private static void readAll(Nitrite db) {
        db.getRepository(TransportIdentity.class).find().forEach(x -> { });
        db.getRepository(new DestinationDataDecorator()).find().forEach(x -> { });
        db.getRepository(DestinationTable.class).find().forEach(x -> { });
        db.getRepository(TunnelEntity.class).find().forEach(x -> { });
        db.getRepository(PacketCache.class).find().forEach(x -> { });
    }

    /**
     * True if {@code e} was caused by a damaged store file (not by a lock or a bug). With
     * assertions enabled, H2 reports some damage (e.g. while Nitrite tries its own recovery)
     * as an {@link AssertionError} thrown from inside H2, which counts as well.
     */
    static boolean isStoreCorruption(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof NitriteIOException && nonNull(t.getMessage())
                    && t.getMessage().startsWith(NITRITE_REPAIR_FAILED)) {
                // Nitrite found the file damaged, tried its own repair and gave up; the H2
                // exception is only in the message text, not the cause chain.
                return true;
            }
            if (t instanceof AssertionError) {
                var trace = t.getStackTrace();
                return trace.length > 0 && trace[0].getClassName().startsWith("org.h2.");
            }
            if (t instanceof MVStoreException) {
                switch (((MVStoreException) t).getErrorCode()) {
                    case DataUtils.ERROR_FILE_CORRUPT:
                    case DataUtils.ERROR_CHUNK_NOT_FOUND:
                    case DataUtils.ERROR_BLOCK_NOT_FOUND:
                    case DataUtils.ERROR_SERIALIZATION:
                        return true;
                    default:
                        return false;
                }
            }
        }
        return false;
    }

    private static void closeQuietly(Nitrite db) {
        if (db == null) {
            return;
        }
        try {
            db.close();
        } catch (RuntimeException e) {
            log.debug("Error closing corrupt store", e);
        }
    }

    /** Keeps only the latest corrupt copy, for diagnosis. */
    private static void quarantine(Path dbFile) {
        var target = dbFile.resolveSibling(DB_NAME + CORRUPT_SUFFIX);
        try {
            Files.move(dbFile, target, StandardCopyOption.REPLACE_EXISTING);
            log.warn("Corrupt store moved to {}", target);
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to move corrupt store " + dbFile + " aside", e);
        }
    }

    public Identity getIdentity() {
        var transportIdentityRepo = db.getRepository(TransportIdentity.class);

        return Optional.ofNullable(transportIdentityRepo.find().firstOrNull())
                .map(TransportIdentity::getPrivateKey)
                .map(Identity::fromBytes)
                .orElse(null);
    }

    public void saveIdentity(@NonNull final Identity identity) {
        doInTransactionWithoutResult(__ ->
                db.getRepository(TransportIdentity.class).update(
                        TransportIdentity.builder()
                                .identityHash(identity.getHexHash())
                                .privateKey(identity.getPrivateKey())
                                .build(),
                        true
                )
        );
    }

    public void saveKnownDestinations(final Collection<DestinationData> knownDestinations) {
        if (CollectionUtils.isNotEmpty(knownDestinations)) {
            doInTransactionWithoutResult(__ -> {
                var repo = db.getRepository(new DestinationDataDecorator());
                knownDestinations.forEach(destinationData -> repo.update(destinationData, true));
            });
        }
    }

    /**
     * Loads all persisted known destinations, keyed by destination hash.
     * <p>
     * The collection is upserted by {@code destinationHash}, so duplicates should not
     * exist. They have been observed in the field, though (most likely after an unclean
     * shutdown left the id index out of step with the document map), and a plain
     * {@code toMap} then threw {@code IllegalStateException: Duplicate key}, aborting the
     * whole {@code Reticulum} constructor. Duplicates are now tolerated: the newest
     * entry (by timestamp) wins and a warning is logged.
     *
     * @return map of destination hash to {@link DestinationData}, newest entry per hash wins
     */
    public Map<String, DestinationData> loadKnownDestinations() {
        var all = db.getRepository(new DestinationDataDecorator()).find().toList();
        Map<String, DestinationData> result = all.stream()
                .collect(toMap(DestinationData::getDestinationHash, identity(),
                        (a, b) -> b.getTimestamp() > a.getTimestamp() ? b : a));
        int duplicates = all.size() - result.size();
        if (duplicates > 0) {
            log.warn("Ignored {} duplicate known-destination record(s) in storage (kept newest per destination hash)",
                    duplicates);
        }
        return result;
    }

    /**
     * Clears the persisted packet hashlist collection. The packet hashlist is an
     * in-memory dedup window only (matching Python RNS) and is no longer persisted:
     * the previous {@code saveAllPacketHash()} upserted the current hashes but never
     * deleted aged-out ones, so the on-disk collection grew without bound (the union
     * of every packet hash ever seen) and drove jreticulum.db into multi-GB territory
     * on transport-enabled nodes. This drops any (possibly legacy) on-disk collection.
     */
    public void clearPacketHashList() {
        doInTransactionWithoutResult(__ -> db.getRepository(PacketHash.class).clear());
    }

    public void saveDestinationTables(Collection<DestinationTable> destinationTables) {
        if (CollectionUtils.isNotEmpty(destinationTables)) {
            doInTransactionWithoutResult(__ -> {
                var repo = db.getRepository(DestinationTable.class);
                destinationTables.forEach(destinationTable -> repo.update(destinationTable, true));
            });
        }
    }

    public Collection<DestinationTable> getDestinationTables() {
        return db.getRepository(DestinationTable.class).find().toList();
    }

    public void savePacketCache(@NonNull final PacketCache packetCache) {
        try {
            doInTransactionWithoutResult(__ -> {
                var repo = db.getRepository(PacketCache.class);
                repo.update(packetCache, true);
            });
        } catch (NitriteException e) {
            // Packet cache is optional: if the underlying store is closed (e.g.
            // disk-full write failure earlier), continue without caching rather
            // than propagating to per-packet error sites.
            logPacketCacheUnavailable(e);
        }
    }

    public PacketCache getPacketCache(@NonNull final String packetHash) {
        closeLock.readLock().lock();
        try {
            if (closed) {
                return null;
            }
            return db.getRepository(PacketCache.class)
                    .getById(packetHash);
        } catch (NitriteException e) {
            // Treat a closed/unavailable store as a cache miss. Caller already
            // handles null gracefully (Transport.getCachedPacket returns null →
            // path request continues without cached reply).
            logPacketCacheUnavailable(e);
            return null;
        } finally {
            closeLock.readLock().unlock();
        }
    }

    private void logPacketCacheUnavailable(NitriteException e) {
        if (packetCacheUnavailableLogged.compareAndSet(false, true)) {
            log.warn("Packet cache unavailable ({}: {}). Continuing without cache; further "
                            + "occurrences logged at DEBUG only.",
                    e.getClass().getSimpleName(), e.getMessage());
        } else {
            log.debug("Packet cache still unavailable: {}", e.getMessage());
        }
    }

    public void cleanPacketCache() {
        doInTransactionWithoutResult(__ -> {
            db.getRepository(PacketCache.class).clear();
        });
    }

    public void saveTunnelTable(Collection<TunnelEntity> tunnels) {
        if (CollectionUtils.isNotEmpty(tunnels)) {
            doInTransactionWithoutResult(__ -> {
                var repo = db.getRepository(TunnelEntity.class);
                tunnels.forEach(tunnelEntity -> repo.update(tunnelEntity, true));
            });
        }
    }

    public Collection<TunnelEntity> getTunnelTables() {
        return db.getRepository(TunnelEntity.class).find().toList();
    }

    /** Every write goes through here. Dropped once the store is closed. */
    private void doInTransactionWithoutResult(Consumer<Void> consumer) {
        closeLock.readLock().lock();
        try {
            if (closed) {
                log.debug("Store is closed, dropping a write");
                return;
            }
            try (var session = db.createSession()) {
                try (var transaction = session.beginTransaction()) {
                    consumer.accept(null);
                    transaction.commit();
                }
            }
        } finally {
            closeLock.readLock().unlock();
        }
    }
}
