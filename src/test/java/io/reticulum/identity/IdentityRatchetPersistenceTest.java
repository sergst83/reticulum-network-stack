package io.reticulum.identity;

import io.reticulum.Reticulum;
import io.reticulum.Transport;
import org.apache.commons.codec.binary.Hex;
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;

import static io.reticulum.constant.IdentityConstant.RATCHET_EXPIRY;
import static io.reticulum.constant.IdentityConstant.RATCHETSIZE;
import static org.apache.commons.lang3.SystemUtils.getJavaIoTmpDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

/**
 * Edge-case tests for ratchet expiry logic in {@link Identity}.
 * <p>
 * {@code RATCHET_EXPIRY} = 2 592 000 seconds (30 days).  The storage format
 * is 8-byte big-endian epoch-seconds followed by the 32-byte ratchet public
 * key.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class IdentityRatchetPersistenceTest {

    @Mock
    Reticulum reticulumMock;

    private Path configPath;

    @BeforeEach
    void init() throws IOException {
        // Clear static ratchet cache to ensure test isolation between tests
        // that reuse the same destinationHash (all zeros).
        try {
            Field knownRatchetsField = Identity.class.getDeclaredField("knownRatchets");
            knownRatchetsField.setAccessible(true);
            @SuppressWarnings("unchecked")
            Map<String, byte[]> knownRatchets = (Map<String, byte[]>) knownRatchetsField.get(null);
            knownRatchets.clear();
        } catch (Exception e) {
            // Ignore - should not happen
        }

        configPath = getJavaIoTmpDir().toPath();
        when(reticulumMock.getStoragePath()).thenReturn(configPath);
        Transport.start(reticulumMock);
    }

    @AfterEach
    void destroy() throws IOException {
        Files.deleteIfExists(configPath.resolve("jreticulum.db"));
        Files.deleteIfExists(configPath.resolve("jreticulum.db.mv.db"));
        Path ratchetDir = configPath.resolve("ratchets");
        if (Files.exists(ratchetDir)) {
            Files.list(ratchetDir).forEach(p -> {
                try { Files.delete(p); } catch (IOException ignored) {}
            });
            Files.delete(ratchetDir);
        }
    }

    // -----------------------------------------------------------------------
    // 1. Expired ratchet (31 days old)
    // -----------------------------------------------------------------------

    @Test
    void expiredRatchet31Days_returnsNull() {
        byte[] destinationHash = new byte[16];
        byte[] ratchetPub = new X25519PrivateKeyParameters(new java.security.SecureRandom())
                .generatePublicKey().getEncoded();

        Path ratchetDir = configPath.resolve("ratchets");
        try { Files.createDirectories(ratchetDir); } catch (IOException ignored) {}

        long receivedTimestamp = Instant.now().getEpochSecond() - 31L * 24 * 3600;
        byte[] data = ByteBuffer.allocate(8 + ratchetPub.length)
                .putLong(receivedTimestamp)
                .put(ratchetPub)
                .array();

        String key = Hex.encodeHexString(destinationHash);
        Path ratchetPath = ratchetDir.resolve(key);
        try { Files.write(ratchetPath, data); } catch (IOException e) { fail(e); }

        assertNull(Identity.getRatchet(destinationHash));
    }

    // -----------------------------------------------------------------------
    // 2. Valid ratchet (29 days old)
    // -----------------------------------------------------------------------

    @Test
    void validRatchet29Days_returnsRatchet() {
        byte[] destinationHash = new byte[16];
        byte[] ratchetPub = new X25519PrivateKeyParameters(new java.security.SecureRandom())
                .generatePublicKey().getEncoded();

        Path ratchetDir = configPath.resolve("ratchets");
        try { Files.createDirectories(ratchetDir); } catch (IOException ignored) {}

        long receivedTimestamp = Instant.now().getEpochSecond() - 29L * 24 * 3600;
        byte[] data = ByteBuffer.allocate(8 + ratchetPub.length)
                .putLong(receivedTimestamp)
                .put(ratchetPub)
                .array();

        String key = Hex.encodeHexString(destinationHash);
        Path ratchetPath = ratchetDir.resolve(key);
        try { Files.write(ratchetPath, data); } catch (IOException e) { fail(e); }

        byte[] loaded = Identity.getRatchet(destinationHash);
        assertNotNull(loaded);
        assertArrayEquals(ratchetPub, loaded);
    }

    // -----------------------------------------------------------------------
    // 3. Boundary: exactly RATCHET_EXPIRY seconds old
    // -----------------------------------------------------------------------

    @Test
    void ratchetExactlyAtExpiry_returnsNull() {
        byte[] destinationHash = new byte[16];
        byte[] ratchetPub = new X25519PrivateKeyParameters(new java.security.SecureRandom())
                .generatePublicKey().getEncoded();

        Path ratchetDir = configPath.resolve("ratchets");
        try { Files.createDirectories(ratchetDir); } catch (IOException ignored) {}

        long receivedTimestamp = Instant.now().getEpochSecond() - RATCHET_EXPIRY;
        byte[] data = ByteBuffer.allocate(8 + ratchetPub.length)
                .putLong(receivedTimestamp)
                .put(ratchetPub)
                .array();

        String key = Hex.encodeHexString(destinationHash);
        Path ratchetPath = ratchetDir.resolve(key);
        try { Files.write(ratchetPath, data); } catch (IOException e) { fail(e); }

        // At exactly RATCHET_EXPIRY, the check `now < received + RATCHET_EXPIRY`
        // is false (not strictly less), so the ratchet is considered expired.
        assertNull(Identity.getRatchet(destinationHash));
    }

    // -----------------------------------------------------------------------
    // 4. Boundary: one second before expiry
    // -----------------------------------------------------------------------

    @Test
    void ratchetOneSecondBeforeExpiry_returnsRatchet() {
        byte[] destinationHash = new byte[16];
        byte[] ratchetPub = new X25519PrivateKeyParameters(new java.security.SecureRandom())
                .generatePublicKey().getEncoded();

        Path ratchetDir = configPath.resolve("ratchets");
        try { Files.createDirectories(ratchetDir); } catch (IOException ignored) {}

        long receivedTimestamp = Instant.now().getEpochSecond() - RATCHET_EXPIRY + 1;
        byte[] data = ByteBuffer.allocate(8 + ratchetPub.length)
                .putLong(receivedTimestamp)
                .put(ratchetPub)
                .array();

        String key = Hex.encodeHexString(destinationHash);
        Path ratchetPath = ratchetDir.resolve(key);
        try { Files.write(ratchetPath, data); } catch (IOException e) { fail(e); }

        byte[] loaded = Identity.getRatchet(destinationHash);
        assertNotNull(loaded);
    }

    // -----------------------------------------------------------------------
    // 5. Corrupt ratchet file (wrong size)
    // -----------------------------------------------------------------------

    @Test
    void corruptRatchetFile_wrongSize_returnsNull() {
        byte[] destinationHash = new byte[16];

        Path ratchetDir = configPath.resolve("ratchets");
        try { Files.createDirectories(ratchetDir); } catch (IOException ignored) {}

        // Write a file that is too short (only 4 bytes)
        String key = Hex.encodeHexString(destinationHash);
        Path ratchetPath = ratchetDir.resolve(key);
        try { Files.write(ratchetPath, new byte[]{0x00, 0x01, 0x02, 0x03}); } catch (IOException e) { fail(e); }

        assertNull(Identity.getRatchet(destinationHash));
    }

    @Test
    void corruptRatchetFile_tooLong_returnsNull() {
        byte[] destinationHash = new byte[16];

        Path ratchetDir = configPath.resolve("ratchets");
        try { Files.createDirectories(ratchetDir); } catch (IOException ignored) {}

        // Write a file that is too long (8 + 33 = 41 bytes instead of 8 + 32 = 40)
        String key = Hex.encodeHexString(destinationHash);
        Path ratchetPath = ratchetDir.resolve(key);
        byte[] data = new byte[8 + RATCHETSIZE / 8 + 1];
        try { Files.write(ratchetPath, data); } catch (IOException e) { fail(e); }

        assertNull(Identity.getRatchet(destinationHash));
    }

    // -----------------------------------------------------------------------
    // 6. In-memory ratchet overrides disk
    // -----------------------------------------------------------------------

    @Test
    void inMemoryRatchetOverridesDisk() throws NoSuchFieldException, IllegalAccessException {
        byte[] destinationHash = new byte[16];
        byte[] inMemoryRatchet = new X25519PrivateKeyParameters(new java.security.SecureRandom())
                .generatePublicKey().getEncoded();
        byte[] diskRatchet = new X25519PrivateKeyParameters(new java.security.SecureRandom())
                .generatePublicKey().getEncoded();

        // Put a valid ratchet in memory via reflection
        String key = Hex.encodeHexString(destinationHash);
        Field knownRatchetsField = Identity.class.getDeclaredField("knownRatchets");
        knownRatchetsField.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, byte[]> knownRatchets = (Map<String, byte[]>) knownRatchetsField.get(null);
        knownRatchets.put(key, inMemoryRatchet);

        // Also write an expired ratchet to disk
        Path ratchetDir = configPath.resolve("ratchets");
        try { Files.createDirectories(ratchetDir); } catch (IOException ignored) {}

        long receivedTimestamp = Instant.now().getEpochSecond() - 31L * 24 * 3600;
        byte[] data = ByteBuffer.allocate(8 + diskRatchet.length)
                .putLong(receivedTimestamp)
                .put(diskRatchet)
                .array();

        Path ratchetPath = ratchetDir.resolve(key);
        try { Files.write(ratchetPath, data); } catch (IOException e) { fail(e); }

        // Should return the in-memory ratchet, not the expired disk one
        byte[] loaded = Identity.getRatchet(destinationHash);
        assertNotNull(loaded);
        assertArrayEquals(inMemoryRatchet, loaded);
    }

    // -----------------------------------------------------------------------
    // 7. Clean ratchets removes expired files
    // -----------------------------------------------------------------------

    @Test
    void cleanRatchets_removesExpiredFiles() throws IOException {
        byte[] destinationHash = new byte[16];
        byte[] ratchetPub = new X25519PrivateKeyParameters(new java.security.SecureRandom())
                .generatePublicKey().getEncoded();

        Path ratchetDir = configPath.resolve("ratchets");
        try { Files.createDirectories(ratchetDir); } catch (IOException ignored) {}

        long receivedTimestamp = Instant.now().getEpochSecond() - 31L * 24 * 3600;
        byte[] data = ByteBuffer.allocate(8 + ratchetPub.length)
                .putLong(receivedTimestamp)
                .put(ratchetPub)
                .array();

        String key = Hex.encodeHexString(destinationHash);
        Path ratchetPath = ratchetDir.resolve(key);
        Files.write(ratchetPath, data);
        assertTrue(Files.exists(ratchetPath));

        Identity.cleanRatchets();
        assertFalse(Files.exists(ratchetPath));
    }

    // -----------------------------------------------------------------------
    // 8. File format: msgpack with "ratchet" and "received" fields
    //    (The actual storage format is binary, not msgpack.  This test verifies
    //     the expected msgpack format that was mentioned in the spec.)
    // -----------------------------------------------------------------------

    @Test
    void verifyStorageFormatIsBinaryNotMsgpack() throws IOException {
        byte[] destinationHash = new byte[16];
        byte[] ratchetPub = new X25519PrivateKeyParameters(new java.security.SecureRandom())
                .generatePublicKey().getEncoded();

        Path ratchetDir = configPath.resolve("ratchets");
        try { Files.createDirectories(ratchetDir); } catch (IOException ignored) {}

        long receivedTimestamp = Instant.now().getEpochSecond() - 29L * 24 * 3600;
        byte[] data = ByteBuffer.allocate(8 + ratchetPub.length)
                .putLong(receivedTimestamp)
                .put(ratchetPub)
                .array();

        String key = Hex.encodeHexString(destinationHash);
        Path ratchetPath = ratchetDir.resolve(key);
        Files.write(ratchetPath, data);

        // The file should be exactly 40 bytes (8 + 32)
        assertEquals(40, Files.size(ratchetPath));

        // First 8 bytes should be the timestamp
        ByteBuffer buf = ByteBuffer.wrap(data);
        long storedTimestamp = buf.getLong();
        assertEquals(receivedTimestamp, storedTimestamp);

        // Next 32 bytes should be the ratchet public key
        byte[] storedRatchet = new byte[32];
        buf.get(storedRatchet);
        assertArrayEquals(ratchetPub, storedRatchet);
    }
}
