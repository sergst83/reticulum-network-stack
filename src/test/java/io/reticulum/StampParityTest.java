package io.reticulum;

import io.reticulum.cryptography.Stamp;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the Java stamp implementation to values produced by Python RNS 1.6.2
 * ({@code RNS/Stamps.py}). Any divergence here breaks announce, path request
 * and link request interoperability with the reference implementation.
 */
class StampParityTest {

    @Test
    @DisplayName("cost fixed-point conversion matches RNS.Stamps.cost_to_bytes")
    void costBytesParity() {
        assertArrayEquals(new byte[]{0x0c, (byte) 0x80}, Stamp.costToBytes(12.5));
        assertArrayEquals(new byte[]{0x0f, (byte) 0xcd}, Stamp.costToBytes(15.8));
        assertArrayEquals(new byte[]{0x17, (byte) 0x80}, Stamp.costToBytes(23.5));
        assertArrayEquals(new byte[]{0x19, 0x00}, Stamp.costToBytes(25.0));
        assertArrayEquals(new byte[]{0x00, 0x00}, Stamp.costToBytes(0));

        assertEquals(3200, Stamp.costToFp(12.5));
        assertEquals(6400, Stamp.costToFp(25.0));
        assertEquals(12.5, Stamp.costFromBytes(new byte[]{0x0c, (byte) 0x80}), 1e-9);
    }

    @Test
    @DisplayName("target_from_cost matches RNS.Stamps.target_from_cost")
    void targetParity() {
        assertEquals(
                new BigInteger("10000000000000000000000000000000000000000000000000000000000000000", 16),
                Stamp.targetFromCost(0));
        assertEquals(
                new BigInteger("b504f333c0000000000000000000000000000000000000000000000000000", 16),
                Stamp.targetFromCost(12.5));
        assertEquals(
                new BigInteger("8000000000000000000000000000000000000000000000000000000000", 16),
                Stamp.targetFromCost(25.0));
    }

    @Test
    @DisplayName("stamp_value / stamp_valid match RNS.Stamps")
    void valueParity() {
        byte[] workblock = "hello world".getBytes();

        byte[] ascending = new byte[14];
        for (int i = 0; i < ascending.length; i++) {
            ascending[i] = (byte) i;
        }

        assertEquals(0.23828125, Stamp.stampValue(workblock, ascending), 1e-12);
        assertEquals(4.4453125, Stamp.stampValue(workblock, new byte[14]), 1e-12);
        assertEquals(0.13671875, Stamp.stampValue(workblock, filled(14, (byte) 0xFF)), 1e-12);

        assertFalse(Stamp.stampValid(ascending, 12.5, workblock));
        assertFalse(Stamp.stampValid(ascending, 25.0, workblock));
    }

    @Test
    @DisplayName("generated detached stamp satisfies its cost")
    void generateStampRoundTrip() {
        byte[] material = "announce-material".getBytes();
        var result = Stamp.generateStamp(material, 5.0, 0, 14);

        assertNotNull(result.stamp);
        assertEquals(14, result.stamp.length);
        assertTrue(Stamp.stampValid(result.stamp, 5.0, material));
        assertTrue(result.value >= 5.0, "generated value " + result.value + " below requested cost");
    }

    @Test
    @DisplayName("generated stamped key satisfies its cost")
    void generateStampedKeyRoundTrip() {
        byte[] material = "link-request-material".getBytes();
        var key = Stamp.generateStampedKey(material, 5.0);

        assertNotNull(key);
        assertTrue(Stamp.stampValid(key.publicBytes, 5.0, material));
    }

    @Test
    @DisplayName("quantize_cost and the cap boundary match RNS.Stamps")
    void quantizeAndCapParity() {
        assertEquals(23.5, Stamp.quantizeCost(23.5), 1e-12);
        assertEquals(25.0, Stamp.quantizeCost(25.0), 1e-12);
        assertEquals(15.80078125, Stamp.quantizeCost(15.8), 1e-12);
        assertEquals(12.5, Stamp.quantizeCost(12.5), 1e-12);
        assertEquals(100.0, Stamp.quantizeCost(100.0), 1e-12);
        assertEquals(100.0, Stamp.quantizeCost(100.5), 1e-12);

        // 100.5 clamps to the 100-cost cap: target is 2^156.
        assertEquals(
                new BigInteger("1000000000000000000000000000000000000000", 16),
                Stamp.targetFromCost(100.5));
    }

    @Test
    @DisplayName("stamp_workblock expansion matches RNS.Stamps for expand_rounds > 0")
    void workblockExpansionParity() {
        byte[] material = "workblock-material".getBytes();

        // Reference values from RNS.Stamps.stamp_workblock(..., expand_rounds=N).
        String rounds1 = ""
                + "8e1bda4417561f9bcd851f2c79eecd7f870bdb13321ff6a1c6eb9e2fc400e3bf"
                + "327cc08025b959c68dc4a05c8241ed2c1baa43b346b18f6e3a10583082423765"
                + "ca3c282aacc7eebb06769c908f0e5a03a7f3e06ad200c53f6b7d40c3b05048fc"
                + "a5e1238f9ee30850428607c0d81a8e919d4dac35c4e584420755ad7a4f36039c"
                + "c2c4889ddb609f38e0b5d3578a561af0d3159a0c58a7744780f57bdc95edf17b"
                + "01fd4c76b93f799f2f300cf6c2ae1fb7db3ab0bb83f7059e0c37160f5232c52b"
                + "ad94722ea7103b5b79605ad54ebaeca81cde8e1c0aa09cd471f731fbfc4592a2"
                + "c3e342f337648bb1b4f60738c7a09889e76b56b7f2e9e9f3ce2fabd890504408";

        assertEquals(rounds1, hex(Stamp.stampWorkblock(material, 1)));
        // Round 2 is the round-1 chunk followed by a second chunk.
        assertTrue(hex(Stamp.stampWorkblock(material, 2)).startsWith(rounds1));
    }

    @Test
    @DisplayName("a stamp valid for one material is rejected for another")
    void stampBindsToMaterial() {
        byte[] material = "material-a".getBytes();
        var result = Stamp.generateStamp(material, 6.0, 0, 14);

        assertTrue(Stamp.stampValid(result.stamp, 6.0, material));
        assertFalse(Stamp.stampValid(result.stamp, 6.0, "material-b".getBytes()));
        // A cost above the achieved value must fail.
        assertFalse(Stamp.stampValid(result.stamp, 60.0, material));
    }

    @Test
    @DisplayName("default announce difficulty is generated and validates at DESTINATION_COST")
    void defaultDifficultyRoundTrip() {
        // Exercises the real RNS 1.6.2 defaults (value 25.0 mined, cost 23.5
        // required). This is the exact difficulty production peers use.
        byte[] material = "default-announce-material".getBytes();
        long start = System.nanoTime();
        var result = Stamp.generateStamp(
                material,
                io.reticulum.constant.TransportConstant.DESTINATION_VALUE,
                0,
                Stamp.STAMPLENGTH);
        long millis = (System.nanoTime() - start) / 1_000_000;

        assertNotNull(result.stamp);
        assertTrue(
                Stamp.stampValid(
                        result.stamp,
                        io.reticulum.constant.TransportConstant.DESTINATION_COST,
                        material),
                "default-difficulty stamp did not validate after " + millis + " ms");
        assertTrue(result.value >= io.reticulum.constant.TransportConstant.DESTINATION_VALUE,
                "value " + result.value + " below target after " + millis + " ms");
    }

    @Test
    @DisplayName("a path-request stamp deadline in the past is refused, a future one is served")
    void stampDeadlineSemantics() {
        // Any cost whose target is below 2^256 requires real work and exercises
        // findStamp's deadline path; 15.8 is PR_VALUE's default (~2^16 hashes,
        // a few milliseconds), so a 250 ms future deadline is reliable even on
        // a slow or loaded machine. The past-deadline case must deterministically
        // return a null stamp: findStamp short-circuits an already-elapsed
        // deadline before submitting workers so a racing miner can never win.
        double miningCost = 15.8;
        byte[] material = "path-request-material".getBytes();

        // The regression: Transport.requestPath passed a raw `250L` deadline that
        // findStamp compares against System.currentTimeMillis(), so the deadline
        // had always elapsed and the stamp (and the path request) was dropped.
        var pastResult = Stamp.generateStamp(material, miningCost, 0, 14, 250L);
        assertNull(pastResult.stamp, "a stamp deadline in the past must yield no stamp");

        // A deadline 250 ms in the future is served: the path request keeps its
        // stamp (or falls back to an unstamped request when enforcement is off)
        // instead of being cancelled.
        var futureResult = Stamp.generateStamp(material, miningCost, 0, 14, System.currentTimeMillis() + 250L);
        assertNotNull(futureResult.stamp, "a future stamp deadline must yield a stamp");
    }

    @Test
    @DisplayName("findStamp returns no stamp once the pool is shut down")
    void findStampAfterShutdown() {
        Stamp.shutdownExecutor();
        try {
            byte[] material = "post-shutdown-material".getBytes();
            var result = Stamp.generateStamp(material, 5.0, 0, 14, Long.MAX_VALUE);
            assertNull(result.stamp, "no stamp should be mined after the executor shut down");
        } finally {
            Stamp.resetForTest();
        }
    }

    private static String hex(byte[] bytes) {
        return org.apache.commons.codec.binary.Hex.encodeHexString(bytes);
    }

    private static byte[] filled(int length, byte value) {
        byte[] out = new byte[length];
        java.util.Arrays.fill(out, value);
        return out;
    }
}
