package io.github.tomusin.voyager.core.codec;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * The check-value hash has to reproduce what real writers store, so it is pinned
 * against check words taken from published JT data.
 */
class JtHashTest {

    /**
     * A quantized coordinate array, one code array per axis, hashes to the check
     * word the file carries next to the array.
     */
    @Test
    void aQuantizedCoordinateArrayHashesToItsStoredCheckWord() {
        int[][] codes = {
                { 511, 511, 511, 0, 0, 0, 0, 511 },
                { 0, 511, 0, 0, 511, 0, 511, 511 },
                { 0, 0, 511, 0, 0, 511, 511, 511 },
        };
        int hash = 0;
        for (int[] component : codes) {
            hash = JtHash.hash32(component, hash);
        }
        assertEquals(0xAADA64C9, hash);
    }

    /**
     * The whole symbol stream of a published topology, in the prescribed order,
     * hashes to the composite check word the file carries. This pins the order
     * of the chain and the 16-bit width of the vertex-flag step.
     */
    @Test
    void theSymbolStreamHashesToItsStoredCompositeCheckWord() {
        int[][] degrees = {
                { 5, 4, 5, 4, 5, 3 },
                { 6, 4 },
                new int[0], new int[0], new int[0], new int[0], new int[0], new int[0],
        };
        int[][] masks = {
                new int[0],
                { 7 },
                { 7, 13, 7 },
                { 22, 26, 21 },
                { 21 },
                new int[0], new int[0], new int[0],
        };
        int[] valences = new int[12];
        java.util.Arrays.fill(valences, 3);
        int[] groups = { 0, 4, 1, 1, 4, 3, 5, 3, 2, 5, 2, 0 };
        int[] flags = new int[12];

        int hash = 0;
        for (int[] context : degrees) {
            hash = JtHash.hash32(context, hash);
        }
        hash = JtHash.hash32(valences, hash);
        hash = JtHash.hash32(groups, hash);
        hash = JtHash.hash16(flags, hash);
        for (int context = 0; context < 7; context++) {
            hash = JtHash.hash32(masks[context], hash);
        }
        hash = JtHash.hash32(masks[7], hash);
        // The high half of the context-7 masks, then the second auxiliary stream
        // that a pre-10.x file stores, then the wide masks and the split streams.
        hash = JtHash.hash32(new int[0], hash);
        hash = JtHash.hash32(new int[0], hash);
        hash = JtHash.hash32(new int[0], hash);
        hash = JtHash.hash32(new int[0], hash);
        hash = JtHash.hash32(new int[0], hash);
        assertEquals(0x1DE796A1, hash);
    }

    /**
     * Hashing an empty stream is not a no-op: it still mixes the length of zero
     * into the chain, so a writer cannot skip a stream it happens to leave empty.
     */
    @Test
    void anEmptyStreamStillAdvancesTheChain() {
        assertNotEquals(0, JtHash.hash32(new int[0], 0),
                () -> "an empty stream must still mix a length of zero into the chain");
        assertEquals(0xBD49D10D, JtHash.hash32(new int[0], 0));
        assertEquals(0x3DF641A9, JtHash.hash32(new int[0], 0x12345678));
    }

    /**
     * A raw floating-point attribute hashes its axes as whole runs. The
     * specification's pseudocode reads as one value at a time, which does not
     * reproduce the check word of any raw-float shape examined in the wild.
     */
    @Test
    void rawFloatAxesHashAsWholeRuns() {
        float[] planar = { 1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f };
        int expected = 0;
        expected = JtHash.hash32(new int[] { Float.floatToRawIntBits(1.0f),
                Float.floatToRawIntBits(2.0f) }, expected);
        expected = JtHash.hash32(new int[] { Float.floatToRawIntBits(3.0f),
                Float.floatToRawIntBits(4.0f) }, expected);
        expected = JtHash.hash32(new int[] { Float.floatToRawIntBits(5.0f),
                Float.floatToRawIntBits(6.0f) }, expected);
        assertEquals(expected, JtHash.hashRawFloats(planar, 2));
    }

    /**
     * The 16-bit variant packs two values per 32-bit word, low half first, so a
     * run whose length is not a multiple of six has to be filled from the bottom.
     */
    @Test
    void theHalfWidthHashPacksTwoValuesPerWord() {
        // Two half-width values fill one 32-bit word, low half first, so swapping
        // a pair inside that word changes the result.
        assertNotEquals(JtHash.hash16(new int[] { 1, 2 }, 0), JtHash.hash16(new int[] { 2, 1 }, 0));
        // Seven values are three full words plus one leftover, and the count mixed
        // into the chain is the number of half-width values rather than the number
        // of words, so pre-packing the values into words is not the same hash.
        assertEquals(0xC397905A, JtHash.hash16(new int[] { 1, 2, 3, 4, 5, 6, 7 }, 0));
        assertNotEquals(JtHash.hash32(new int[] { 1 | (2 << 16), 3 | (4 << 16), 5 | (6 << 16), 7 }, 0),
                JtHash.hash16(new int[] { 1, 2, 3, 4, 5, 6, 7 }, 0));
    }
}
