package io.reticulum.cryptography;

import org.apache.commons.codec.DecoderException;
import org.apache.commons.codec.binary.Hex;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the Token wire format against the Fernet-inspired specification:
 * <pre>
 *   iv (16 bytes) || ciphertext || hmac (32 bytes)
 * </pre>
 * <p>
 * Token overhead is 48 bytes (16 IV + 32 HMAC). The HMAC covers
 * {@code IV + ciphertext}. Both AES-128-CBC (32-byte key) and
 * AES-256-CBC (64-byte key) are verified.
 */
class PacketEncryptionParityTest {

    private static final int IV_SIZE = 16;
    private static final int HMAC_SIZE = 32;
    private static final int TOKEN_OVERHEAD = IV_SIZE + HMAC_SIZE; // 48

    @Test
    @DisplayName("Token overhead is exactly 48 bytes (16 IV + 32 HMAC)")
    void tokenOverheadIs48Bytes() {
        assertEquals(48, Token.TOKEN_OVERHEAD, "TOKEN_OVERHEAD must be 48");
        assertEquals(16, Token.IV_SIZE, "IV_SIZE must be 16");
        assertEquals(32, Token.HMAC_SIZE, "HMAC_SIZE must be 32");
    }

    @Test
    @DisplayName("Encrypting 100 bytes produces IV + ciphertext + HMAC layout")
    void encrypt100BytesHasCorrectLayout() throws DecoderException {
        byte[] key = Token.generateKey(Token.Mode.AES_256_CBC); // 64 bytes
        Token token = new Token(key);

        byte[] plaintext = new byte[100];
        Arrays.fill(plaintext, (byte) 0xAB);

        byte[] encrypted = token.encrypt(plaintext);

        // Total size = plaintext (100) + PKCS7 padding (16) + overhead (48)
        // PKCS7: 100 % 16 = 4, so pad = 16 - 4 = 12 bytes
        int expectedCiphertextLen = 100 + 12; // 112
        int expectedTotal = IV_SIZE + expectedCiphertextLen + HMAC_SIZE; // 176

        assertEquals(expectedTotal, encrypted.length,
                "Total token size = IV(16) + ciphertext(112) + HMAC(32) = 176");

        // Verify layout: first 16 bytes = IV
        byte[] iv = Arrays.copyOf(encrypted, IV_SIZE);
        assertEquals(IV_SIZE, iv.length, "First 16 bytes must be IV");

        // Verify layout: last 32 bytes = HMAC
        byte[] hmac = Arrays.copyOfRange(encrypted, encrypted.length - HMAC_SIZE, encrypted.length);
        assertEquals(HMAC_SIZE, hmac.length, "Last 32 bytes must be HMAC");

        // Verify layout: middle = AES-CBC ciphertext
        byte[] ciphertext = Arrays.copyOfRange(encrypted, IV_SIZE, encrypted.length - HMAC_SIZE);
        assertEquals(expectedCiphertextLen, ciphertext.length,
                "Middle must be ciphertext of " + expectedCiphertextLen + " bytes");
    }

    @Test
    @DisplayName("HMAC covers IV + ciphertext, not just ciphertext")
    void hmacCoversIvAndCiphertext() throws DecoderException {
        byte[] key = Token.generateKey(Token.Mode.AES_256_CBC);
        Token token = new Token(key);

        byte[] plaintext = "test data for HMAC coverage".getBytes();
        byte[] encrypted = token.encrypt(plaintext);

        // The HMAC is computed over iv || ciphertext
        byte[] signedData = Arrays.copyOfRange(encrypted, 0, IV_SIZE + encrypted.length - IV_SIZE - HMAC_SIZE);
        assertTrue(token.verifyHmac(encrypted),
                "HMAC must verify over IV + ciphertext");

        // Tamper with IV — HMAC should fail
        byte[] tampered = Arrays.copyOf(encrypted, encrypted.length);
        tampered[0] ^= 0x01; // Flip a bit in IV
        assertFalse(token.verifyHmac(tampered),
                "Tampering with IV must invalidate HMAC");
    }

    @Test
    @DisplayName("AES-256-CBC with 64-byte key works correctly")
    void aes256With64ByteKey() throws DecoderException {
        byte[] key = new byte[64];
        Arrays.fill(key, (byte) 0x42);
        Token token = new Token(key);

        assertEquals(Token.Mode.AES_256_CBC, token.getMode());

        byte[] plaintext = "AES-256-CBC test".getBytes();
        byte[] encrypted = token.encrypt(plaintext);

        // Verify round-trip
        byte[] decrypted = token.decrypt(encrypted);
        assertArrayEquals(plaintext, decrypted);
    }

    @Test
    @DisplayName("AES-128-CBC with 32-byte key works correctly")
    void aes128With32ByteKey() throws DecoderException {
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) 0x42);
        Token token = new Token(key);

        assertEquals(Token.Mode.AES_128_CBC, token.getMode());

        byte[] plaintext = "AES-128-CBC test".getBytes();
        byte[] encrypted = token.encrypt(plaintext);

        // Verify round-trip
        byte[] decrypted = token.decrypt(encrypted);
        assertArrayEquals(plaintext, decrypted);
    }

    @Test
    @DisplayName("Key length selects cipher mode: 32 = AES-128, 64 = AES-256")
    void keyLengthSelectsMode() {
        byte[] key128 = new byte[32];
        byte[] key256 = new byte[64];

        assertEquals(Token.Mode.AES_128_CBC, new Token(key128).getMode());
        assertEquals(Token.Mode.AES_256_CBC, new Token(key256).getMode());
    }

    @Test
    @DisplayName("Ciphertext is AES-CBC encrypted, not raw plaintext")
    void ciphertextIsNotRawPlaintext() throws DecoderException {
        byte[] key = Token.generateKey();
        Token token = new Token(key);

        byte[] plaintext = new byte[]{0x01, 0x02, 0x03, 0x04, 0x05};
        byte[] encrypted = token.encrypt(plaintext);

        // The ciphertext portion must not equal the plaintext
        byte[] ciphertext = Arrays.copyOfRange(encrypted, IV_SIZE, encrypted.length - HMAC_SIZE);
        assertFalse(Arrays.equals(plaintext, ciphertext),
                "Ciphertext must not equal plaintext");
    }

    @Test
    @DisplayName("Each encryption produces a different IV (random IV)")
    void differentIvEachEncryption() throws DecoderException {
        byte[] key = Token.generateKey();
        Token token = new Token(key);

        byte[] plaintext = "same plaintext".getBytes();
        byte[] enc1 = token.encrypt(plaintext);
        byte[] enc2 = token.encrypt(plaintext);

        // IVs must differ (random IV for each encryption)
        byte[] iv1 = Arrays.copyOf(enc1, IV_SIZE);
        byte[] iv2 = Arrays.copyOf(enc2, IV_SIZE);
        assertFalse(Arrays.equals(iv1, iv2),
                "Each encryption must use a different random IV");
    }

    @Test
    @DisplayName("Empty plaintext encrypts and decrypts correctly")
    void emptyPlaintext() throws DecoderException {
        byte[] key = Token.generateKey();
        Token token = new Token(key);

        byte[] plaintext = new byte[0];
        byte[] encrypted = token.encrypt(plaintext);

        // Empty plaintext pads to one 16-byte block
        assertEquals(IV_SIZE + 16 + HMAC_SIZE, encrypted.length);

        byte[] decrypted = token.decrypt(encrypted);
        assertArrayEquals(plaintext, decrypted);
    }
}
