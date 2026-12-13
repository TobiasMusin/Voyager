package io.github.tomusin.voyager.core.codec;

/**
 * The JT check-value hash, as transcribed in the hashing annex of the JT open
 * specification.
 *
 * <p>
 * Every compressed attribute array and the topological symbol stream carry a
 * check word next to the data. A reader is free to ignore them, but the
 * specification warns that strict consumers refuse to draw a shape whose stored
 * hash does not match, so a writer has to fill real values rather than zeros.
 *
 * <p>
 * The core is Bob Jenkins' lookup2: three 32-bit accumulators fed three words
 * at a time, then a length mix, a short tail, and a final mix whose third
 * accumulator is the result. All arithmetic wraps.
 */
public final class JtHash {

    private static final int GOLDEN_RATIO = 0x9E3779B9;

    private JtHash() {
    }

    /**
     * The hash of a run of 32-bit words, continued from {@code seed}. Used for
     * the coordinate arrays, the normal arrays, and most symbol streams.
     */
    public static int hash32(int[] words, int seed) {
        int a = GOLDEN_RATIO;
        int b = GOLDEN_RATIO;
        int c = seed;
        int index = 0;
        while (words.length - index >= 3) {
            a += words[index];
            b += words[index + 1];
            c += words[index + 2];
            index += 3;
            int[] mixed = mix(a, b, c);
            a = mixed[0];
            b = mixed[1];
            c = mixed[2];
        }
        c += words.length;
        int remaining = words.length - index;
        if (remaining == 2) {
            b += words[index + 1];
        }
        if (remaining >= 1) {
            a += words[index];
        }
        return mix(a, b, c)[2];
    }

    /**
     * The hash of a run of 16-bit words, continued from {@code seed}. The
     * specification prescribes this half-width variant for the vertex flags of
     * the topology, the only symbol stream it hashes at 16 bits.
     */
    public static int hash16(int[] values, int seed) {
        int a = GOLDEN_RATIO;
        int b = GOLDEN_RATIO;
        int c = seed;
        int index = 0;
        while (values.length - index >= 6) {
            a += pair(values[index], values[index + 1]);
            b += pair(values[index + 2], values[index + 3]);
            c += pair(values[index + 4], values[index + 5]);
            index += 6;
            int[] mixed = mix(a, b, c);
            a = mixed[0];
            b = mixed[1];
            c = mixed[2];
        }
        c += values.length;
        // The tail is a fall-through switch in the specification, so a short run
        // fills the accumulators from the bottom and the fifth value lands in
        // the high half of c.
        switch (values.length - index) {
            case 5 -> {
                c += values[index + 4] << 16;
                b += values[index + 3] << 16;
                b += values[index + 2];
                a += values[index + 1] << 16;
                a += values[index];
            }
            case 4 -> {
                b += values[index + 3] << 16;
                b += values[index + 2];
                a += values[index + 1] << 16;
                a += values[index];
            }
            case 3 -> {
                b += values[index + 2];
                a += values[index + 1] << 16;
                a += values[index];
            }
            case 2 -> {
                a += values[index + 1] << 16;
                a += values[index];
            }
            case 1 -> a += values[index];
            default -> {
            }
        }
        return mix(a, b, c)[2];
    }

    /**
     * The check value of a raw floating-point attribute: the IEEE-754 bit
     * patterns of one axis feed the hash as one run, axes in turn.
     *
     * <p>
     * The specification's pseudocode for this array hashes one value at a time
     * even for the raw mode. Real files do not: hashing whole axes in turn
     * reproduces the stored check word of every raw-float shape examined, while
     * the per-value reading never does. The annex's per-value loop is only
     * equivalent for the quantized mode, where the values are already one array
     * per axis.
     *
     * @param planar      the components stored planar, {@code [x…, y…, z…]}
     * @param recordCount the number of records in the array
     */
    public static int hashRawFloats(float[] planar, int recordCount) {
        int hash = 0;
        int[] words = new int[recordCount];
        for (int component = 0; component < 3; component++) {
            int base = component * recordCount;
            for (int record = 0; record < recordCount; record++) {
                words[record] = Float.floatToRawIntBits(planar[base + record]);
            }
            hash = hash32(words, hash);
        }
        return hash;
    }

    private static int pair(int low, int high) {
        return low | (high << 16);
    }

    private static int[] mix(int a, int b, int c) {
        a -= b;
        a -= c;
        a ^= c >>> 13;
        b -= c;
        b -= a;
        b ^= a << 8;
        c -= a;
        c -= b;
        c ^= b >>> 13;
        a -= b;
        a -= c;
        a ^= c >>> 12;
        b -= c;
        b -= a;
        b ^= a << 16;
        c -= a;
        c -= b;
        c ^= b >>> 5;
        a -= b;
        a -= c;
        a ^= c >>> 3;
        b -= c;
        b -= a;
        b ^= a << 10;
        c -= a;
        c -= b;
        c ^= b >>> 15;
        return new int[] { a, b, c };
    }
}
