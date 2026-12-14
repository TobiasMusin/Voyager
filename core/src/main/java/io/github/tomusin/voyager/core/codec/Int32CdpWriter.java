package io.github.tomusin.voyager.core.codec;

import java.io.ByteArrayOutputStream;

/**
 * Writer for the Int32 compressed data packet that carries every symbol stream of a topologically
 * compressed shape.
 *
 * <p>This is the exact inverse of what {@link TopologicallyCompressedRepDataRecord} reads: an
 * {@code I32} value count, a codec byte, an {@code I32} code-text bit length, then the code text
 * packed as little-endian words consumed most-significant-bit first. Only the mark-2 bitlength
 * codec is written, because it is the codec every producer in the corpus uses and the only one
 * whose framing is unambiguous in the format description.
 *
 * <p>The mark-2 codec has two framings. JT 10.x names its range with nibble chains; earlier files
 * name each range bound with a six-bit width followed by a signed field of that width, and fall
 * back to a per-run field width when the range does not fit a signed {@code I32}. {@link #write}
 * selects between them from the file's major version, because a package written in one framing is
 * read as noise in the other.
 */
public final class Int32CdpWriter {

    /** Codec identifier of the mark-2 bitlength CODEC. */
    private static final int CODEC_BITLENGTH2 = 1;
    /** Predictor that stores the values themselves. */
    public static final int PREDICTOR_NULL = 0;
    /** Predictor that stores each value minus its predecessor from the fifth value on. */
    public static final int PREDICTOR_LAG1 = 1;

    private Int32CdpWriter() {
    }

    /**
     * Appends one packet for {@code values}, framed for the given JT major version.
     *
     * @param predictor {@link #PREDICTOR_NULL} to store the values, or {@link #PREDICTOR_LAG1} to
     *                  store each value minus its predecessor; the reader undoes the predictor
     *                  only from the fifth value on, so the first four are stored verbatim.
     * @param majorVersion major version of the file being written, which selects the code-text
     *                     framing the reader will use.
     */
    public static void write(ByteArrayOutputStream out, int[] values, int predictor, int majorVersion) {
        writeI32(out, values.length);
        if (values.length == 0) {
            // An empty package is nothing but its count word: the reader stops there and never
            // looks at a codec byte.
            return;
        }
        int[] stored = predictor == PREDICTOR_LAG1 ? lag1Residuals(values) : values;
        out.write(CODEC_BITLENGTH2);
        BitWriter bits = new BitWriter();
        if (majorVersion >= 10) {
            writeFixedRangeV10(bits, stored);
        } else {
            writeFixedRangeV9(bits, stored);
        }
        byte[] codeText = bits.finish();
        writeI32(out, bits.bitCount());
        out.write(codeText, 0, codeText.length);
    }

    /**
     * Appends a stream the format keeps outside any codec: an {@code I32} count then the raw words.
     * This is how the attribute masks of faces with more than 64 corners are stored.
     */
    public static void writeRawWords(ByteArrayOutputStream out, int[] words) {
        writeI32(out, words.length);
        for (int word : words) {
            writeI32(out, word);
        }
    }

    /**
     * Writes the JT 10.x mark-2 code text in its fixed-range form: a range flag, the minimum and
     * maximum as nibble chains, then every value as an unsigned field as wide as the range needs.
     *
     * <p>The range is measured in two's complement, exactly as the reader counts it, so a stream
     * whose values span the whole {@code I32} range (raw IEEE-754 words, for instance) widens to 32
     * bits and is read back with the same wraparound. The variable-range branch is therefore never
     * needed at JT 10.x.
     */
    private static void writeFixedRangeV10(BitWriter bits, int[] values) {
        int min = rangeMin(values);
        int max = rangeMax(values);
        int span = max - min;
        bits.bit(false);
        bits.nibbler(min);
        bits.nibbler(max);
        int width = 32 - Integer.numberOfLeadingZeros(span);
        for (int value : values) {
            bits.u(value - min, width);
        }
    }

    /**
     * Writes the pre-JT 10.x mark-2 code text: a range flag, then each bound as a six-bit width
     * followed by a signed field of that width, then every value as an unsigned field as wide as
     * the range needs.
     *
     * <p>The reader adds the two bounds as signed ints, so a span of 2^31 or more reads as negative
     * and the reader would fill the whole package with the minimum. Such a stream goes down the
     * variable branch instead, which names its field width per run.
     */
    private static void writeFixedRangeV9(BitWriter bits, int[] values) {
        int min = rangeMin(values);
        int max = rangeMax(values);
        long span = (long) max - (long) min;
        if (span >= (1L << 31)) {
            bits.bit(true);
            writeVariableRange(bits, values, min, 64 - Long.numberOfLeadingZeros(span) + 1);
            return;
        }
        int minBits = signedBits(min);
        int maxBits = signedBits(max);
        bits.bit(false);
        bits.u(minBits, 6);
        bits.u(maxBits, 6);
        bits.i(min, minBits);
        bits.i(max, maxBits);
        if (span == 0) {
            // The reader computes a range of zero and fills the package with the minimum it read,
            // so there are no value fields to write.
            return;
        }
        int width = 64 - Long.numberOfLeadingZeros(span);
        for (int value : values) {
            bits.u(value - min, width);
        }
    }

    /**
     * Writes the pre-JT 10.x variable-range code text: a mean, the widths of the change and run
     * fields, then the field width in steps and one run of values per {@code I32} at most.
     *
     * <p>A change field of {@code changeBits} bits continues the run when it holds the extreme of
     * its range, so the width is approached in steps of three and closed by a change of at most
     * two. The mean is the minimum and the residuals are offsets from it, so the width has to leave
     * room for a sign bit — except at the full 32 bits, where the reader takes the raw difference
     * and adds it with wraparound.
     */
    private static void writeVariableRange(BitWriter bits, int[] values, int min, int spanWidth) {
        final int changeBits = 3;
        final int runBits = 3;
        /** The largest change that ends a run rather than continuing it. */
        final int lastStep = 2;
        /** The largest run length a run field of {@code runBits} bits can name. */
        final int maxRun = (1 << runBits) - 1;

        int fieldWidth = Math.min(spanWidth, 32);
        bits.i(min, 32);
        bits.u(changeBits, changeBits);
        bits.u(runBits, runBits);

        int remaining = fieldWidth;
        while (remaining > lastStep) {
            bits.i(3, changeBits);
            remaining -= 3;
        }
        bits.i(remaining, changeBits);

        int position = 0;
        while (position < values.length) {
            int run = Math.min(values.length - position, maxRun);
            bits.u(run, runBits);
            for (int index = 0; index < run; index++) {
                bits.u(values[position + index] - min, fieldWidth);
            }
            position += run;
        }
    }

    private static int rangeMin(int[] values) {
        int min = values[0];
        for (int value : values) {
            if (value < min) {
                min = value;
            }
        }
        return min;
    }

    private static int rangeMax(int[] values) {
        int max = values[0];
        for (int value : values) {
            if (value > max) {
                max = value;
            }
        }
        return max;
    }

    /**
     * The smallest bit count a signed field of that many bits reads {@code value} back for. Zero
     * bits is legal and reads as zero.
     */
    private static int signedBits(int value) {
        if (value == 0) {
            return 0;
        }
        for (int width = 1; width <= 32; width++) {
            long half = 1L << (width - 1);
            if (value >= -half && value < half) {
                return width;
            }
        }
        return 32;
    }

    static int[] lag1Residuals(int[] values) {
        int[] residuals = new int[values.length];
        for (int index = 0; index < values.length; index++) {
            residuals[index] = index < 4 ? values[index] : values[index] - values[index - 1];
        }
        return residuals;
    }

    static void writeI32(ByteArrayOutputStream out, int value) {
        out.write(value & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 24) & 0xFF);
    }

    /**
     * Most-significant-bit-first sink for one code text.
     *
     * <p>The reader takes a package's bits out of the most significant bit of the first word, so the
     * first bit written here becomes that word's most significant bit and the final word is padded
     * at the bottom.
     */
    static final class BitWriter {
        private byte[] bits = new byte[64];
        private int count;

        void bit(boolean value) {
            if (count == bits.length) {
                byte[] grown = new byte[bits.length * 2];
                System.arraycopy(bits, 0, grown, 0, count);
                bits = grown;
            }
            bits[count++] = (byte) (value ? 1 : 0);
        }

        /** Writes the low {@code width} bits of {@code value}, most significant bit first. */
        void u(int value, int width) {
            for (int shift = width - 1; shift >= 0; shift--) {
                bit(((value >>> shift) & 1) != 0);
            }
        }

        /**
         * Writes {@code value} as a signed field {@code width} bits wide. The reader sign-extends
         * the field, so writing the two's-complement bits is all that is needed.
         */
        void i(int value, int width) {
            u(value, width);
        }

        /**
         * Writes {@code value} as the nibble chain the reader's nibbler reads: least significant
         * nibble first, each nibble followed by a bit that continues the chain.
         */
        void nibbler(int value) {
            int nibbles = nibblesFor(value);
            for (int index = 0; index < nibbles; index++) {
                u((value >>> (4 * index)) & 0xF, 4);
                bit(index + 1 < nibbles);
            }
        }

        int bitCount() {
            return count;
        }

        /** Packs the collected bits into little-endian words, each chunk left-aligned in its word. */
        byte[] finish() {
            int words = (count + 31) / 32;
            byte[] out = new byte[words * 4];
            int bitIndex = 0;
            for (int word = 0; word < words; word++) {
                int chunk = Math.min(32, count - bitIndex);
                int value = 0;
                for (int bit = 0; bit < chunk; bit++) {
                    value = (value << 1) | bits[bitIndex + bit];
                }
                value <<= 32 - chunk;
                int base = word * 4;
                out[base] = (byte) (value & 0xFF);
                out[base + 1] = (byte) ((value >>> 8) & 0xFF);
                out[base + 2] = (byte) ((value >>> 16) & 0xFF);
                out[base + 3] = (byte) ((value >>> 24) & 0xFF);
                bitIndex += chunk;
            }
            return out;
        }

        /**
         * Number of nibbles needed for {@code value}: the smallest count whose signed nibble field
         * still holds it, at least one.
         */
        private static int nibblesFor(int value) {
            for (int nibbles = 1; nibbles <= 8; nibbles++) {
                long half = 1L << (4L * nibbles - 1);
                if (value >= -half && value < half) {
                    return nibbles;
                }
            }
            return 8;
        }
    }
}
