package io.github.tomusin.voyager.core.plmxml;

import io.github.tomusin.voyager.core.Matrix4x4f;

/**
 * The matrix and vector text PLMXML files use, read and written back.
 *
 * <p>PLMXML writes a 4x4 transform as sixteen numbers in <b>row</b> order, so the translation sits in
 * the last four. Voyager stores transforms column-major with the translation at slots 12 to 14
 * (see {@link Matrix4x4f}), so the two orders are transposes of each other and the swap happens
 * here, at the file boundary, and nowhere else in the codebase.</p>
 *
 * <p>Two spellings of the number list are accepted, because both appear in the schema: whitespace
 * separated ({@code <Transform>} element text) and comma separated with a <b>trailing comma</b>
 * ({@code partGlobalMatrix}, {@code childTransform}). A trailing comma is also written back, so a
 * file Voyager read and wrote again still reads as PLMXML to somebody else's parser.</p>
 */
public final class PlmxmlTransforms {

    private PlmxmlTransforms() {
    }

    /**
     * Reads sixteen numbers in row order into Voyager's column-major matrix.
     *
     * <p>Separators may be whitespace, commas, or both, and a trailing comma is allowed. Fewer or
     * more than sixteen numbers, or a number that is not a number, is reported as
     * {@link PlmxmlParseException} with the offending text, because a half-read placement would put
     * the part somewhere plausible and quietly wrong.</p>
     */
    public static Matrix4x4f matrix(String text) {
        String[] parts = split(text);
        if (parts.length != 16) {
            throw new PlmxmlParseException("Eine Transformation braucht 16 Zahlen, gefunden wurden "
                    + parts.length + ": \"" + trimForMessage(text) + "\"");
        }
        float[] rowMajor = new float[16];
        for (int i = 0; i < 16; i++) {
            rowMajor[i] = number(parts[i], text);
        }
        // parts[4*row + col] is the element at that row and column; storage slot is 4*col + row.
        float[] storage = new float[16];
        for (int row = 0; row < 4; row++) {
            for (int col = 0; col < 4; col++) {
                storage[4 * col + row] = rowMajor[4 * row + col];
            }
        }
        return Matrix4x4f.fromStorage(storage);
    }

    /**
     * Writes the matrix back as sixteen row-order numbers separated by commas, with the trailing
     * comma the schema wants. This is the spelling of an attribute value such as
     * {@code partGlobalMatrix}.
     */
    public static String matrixText(Matrix4x4f matrix) {
        return join(matrix, ",");
    }

    /**
     * The same matrix in the spelling a {@code <Transform>} element uses: sixteen row-order numbers
     * separated by single spaces, no trailing comma.
     *
     * <p>The two spellings are not interchangeable in practice. A file that reads its own
     * {@code <Transform>} text with a whitespace split stops at the first comma, so Voyager writes
     * each matrix back the way it arrived; {@link PlmxmlDocument} keeps the original text whenever
     * the matrix itself did not change.</p>
     */
    public static String matrixTextSpaced(Matrix4x4f matrix) {
        return join(matrix, " ");
    }

    private static String join(Matrix4x4f matrix, String separator) {
        float[] storage = matrix.storage();
        StringBuilder text = new StringBuilder(160);
        for (int row = 0; row < 4; row++) {
            for (int col = 0; col < 4; col++) {
                if (text.length() > 0) {
                    text.append(separator);
                }
                text.append(real(storage[4 * col + row]));
            }
        }
        return separator.equals(",") ? text.append(',').toString() : text.toString();
    }

    /**
     * Reads a three-component vector from the same kind of number list. Fewer than three components
     * is an error; extra ones are ignored, which is what the schema's longer lists mean in practice.
     */
    public static float[] vector(String text, int expected) {
        String[] parts = split(text);
        if (parts.length < expected) {
            throw new PlmxmlParseException("Erwartet wurden " + expected + " Zahlen, gefunden wurden "
                    + parts.length + ": \"" + trimForMessage(text) + "\"");
        }
        float[] values = new float[expected];
        for (int i = 0; i < expected; i++) {
            values[i] = number(parts[i], text);
        }
        return values;
    }

    /**
     * A number as PLMXML writes one: plain decimal, no exponent, enough digits that reading the text
     * back gives the same float. {@link Float#toString(float)} already round-trips exactly; it is
     * only rewritten when it would pick scientific notation, which a few readers choke on.
     */
    public static String real(float value) {
        String text = Float.toString(value);
        int exponent = text.indexOf('E');
        if (exponent < 0) {
            return text;
        }
        double expanded = value;
        String plain = String.format(java.util.Locale.ROOT, "%.10f", expanded);
        // Keep the exact value: the plain form is only a spelling, so it is checked before use.
        return Float.parseFloat(plain) == value ? plain : text;
    }

    private static String[] split(String text) {
        if (text == null || text.isBlank()) {
            return new String[0];
        }
        return text.trim().split("[,\\s]+");
    }

    private static float number(String token, String text) {
        try {
            return Float.parseFloat(token);
        } catch (NumberFormatException e) {
            throw new PlmxmlParseException("\"" + token + "\" ist keine Zahl in \""
                    + trimForMessage(text) + "\"", e);
        }
    }

    private static String trimForMessage(String text) {
        if (text == null) {
            return "";
        }
        String flat = text.trim().replaceAll("\\s+", " ");
        return flat.length() <= 120 ? flat : flat.substring(0, 120) + "...";
    }
}
