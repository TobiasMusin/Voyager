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
 */
final class Int32CdpWriter {

    /** Codec identifier of the mark-2 bitlength CODEC. */
    private static final int CODEC_BITLENGTH2 = 1;
    /** Predictor that stores the values themselves. */
    static final int PREDICTOR_NULL = 0;
    /** Predictor that stores each value minus its predecessor from the fifth value on. */
    static final int PREDICTOR_LAG1 = 1;

    private Int32CdpWriter() {
    }

    /**
     * Appends one packet for {@code values}.
     *
     * @param predictor {@link #PREDICTOR_NULL} to store the values, or {@link #PREDICTOR_LAG1} to
     *                  store each value minus its predecessor; the reader undoes the predictor
     *                  only from the fifth value on, so the first four are stored verbatim.
     */
    static void write(ByteArrayOutputStream out, int[] values, int predictor) {
        writeI32(out, values.length);
        if (values.length == 0) {
            // An empty package is nothing but its count word: the reader stops there and never
            // looks at a codec byte.
            return;
        }
        int[] stored = predictor == PREDICTOR_LAG1 ? lag1Residuals(values) : values;
        out.write(CODEC_BITLENGTH2);
        BitWriter bits = new BitWriter();
        writeFixedRange(bits, stored);
        byte[] codeText = bits.finish();
        writeI32(out, bits.bitCount());
        out.write(codeText, 0, codeText.length);
    }

    /**
     * Appends a stream the format keeps outside any codec: an {@code I32} count then the raw words.
     * This is how the attribute masks of faces with more than 64 corners are stored.
     */
    static void writeRawWords(ByteArrayOutputStream out, int[] words) {
        writeI32(out, words.length);
        for (int word : words) {
            writeI32(out, word);
        }
    }

    /**
     * Writes the mark-2 code text in its fixed-range form: a range flag, the minimum and maximum
     * as nibble chains, then every value as an unsigned field as wide as the range needs.
     *
     * <p>The variable-range branch exists only for values whose span does not fit in a signed
     * {@code I32}. Topology symbols are small counts, and the raw coordinate words are stored as
     * lag-1 differences, which keeps their span inside that bound; a stream that would exceed it is
     * rejected rather than silently mis-encoded.
     */
    private static void writeFixedRange(BitWriter bits, int[] values) {
        int min = values[0];
        int max = values[0];
        for (int value : values) {
            if (value < min) {
                min = value;
            }
            if (value > max) {
                max = value;
            }
            if (Integer.toUnsignedLong(max - min) > Integer.MAX_VALUE) {
                throw new IllegalArgumentException(
                        "Code text range " + min + " to " + max + " does not fit the fixed-range form");
            }
        }
        int span = max - min;
        bits.bit(false);
        bits.nibbler(min);
        bits.nibbler(max);
        int width = span == 0 ? 0 : 32 - Integer.numberOfLeadingZeros(span);
        for (int value : values) {
            bits.u(value - min, width);
        }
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
