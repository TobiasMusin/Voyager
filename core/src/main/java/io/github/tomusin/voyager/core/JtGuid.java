package io.github.tomusin.voyager.core;

import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.zip.CRC32;

/**
 * The text form of a JT GUID, and a way to mint one when a scene has never had any.
 *
 * <p>A JT GUID prints as {@code {XXXXXXXX-XXXX-XXXX-XX-XX-XX-XX-XX-XX-XX-XX}}: three hex groups
 * followed by eight two-digit bytes. {@link JtWriter} writes the three groups as numbers in the
 * file's byte order and the eight bytes verbatim, which is what makes a GUID written here come back
 * unchanged through {@link JtReader}.</p>
 *
 * <p>A scene that was imported rather than read from JT has no GUIDs at all, so exporting it has to
 * invent them. {@link #deterministic(String, int)} derives one from a stable identity string, which
 * keeps two exports of the same scene byte-identical &mdash; worth having when the output is diffed
 * or benchmarked.</p>
 */
public final class JtGuid {

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    private JtGuid() {
    }

    /**
     * Is this text a GUID in the form {@link JtWriter} can write?
     *
     * @param guid text to test, may be {@code null}
     * @return {@code true} when the text parses
     */
    public static boolean isValid(String guid) {
        if (guid == null) {
            return false;
        }
        String body = guid;
        if (body.startsWith("{") && body.endsWith("}")) {
            body = body.substring(1, body.length() - 1);
        }
        String[] parts = body.split("-");
        if (parts.length != 11) {
            return false;
        }
        if (!isHex(parts[0], 8) || !isHex(parts[1], 4) || !isHex(parts[2], 4)) {
            return false;
        }
        for (int i = 3; i < 11; i++) {
            if (!isHex(parts[i], 2)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isHex(String part, int width) {
        if (part.length() != width) {
            return false;
        }
        for (int i = 0; i < width; i++) {
            if (Character.digit(part.charAt(i), 16) < 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * Derives a GUID from an identity string.
     *
     * <p>The same identity always gives the same GUID; a one-character change moves every field.
     * {@code salt} keeps two things named after the same identity apart, for instance a shape
     * segment and the node that points at it.</p>
     *
     * @param identity stable name for the thing, never {@code null}
     * @param salt     discriminator, normally the kind of object being named
     * @return the GUID in the form {@link JtWriter} writes
     */
    public static String deterministic(String identity, int salt) {
        CRC32 crc = new CRC32();
        crc.update(identity.getBytes(StandardCharsets.UTF_8));
        long value = crc.getValue();
        int[] words = new int[11];
        for (int i = 0; i < words.length; i++) {
            value = mix(value + (i + 1L) * 0x9E3779B97F4A7C15L + salt);
            words[i] = (int) value;
        }
        StringBuilder out = new StringBuilder(38);
        out.append('{');
        appendHex(out, words[0], 8);
        out.append('-');
        appendHex(out, words[1], 4);
        out.append('-');
        appendHex(out, words[2], 4);
        for (int i = 3; i < words.length; i++) {
            out.append('-');
            appendHex(out, words[i], 2);
        }
        return out.append('}').toString().toUpperCase(Locale.ROOT);
    }

    /**
     * Renders a GUID as the sixteen bytes a file stores.
     *
     * @param guid  the GUID in the canonical form
     * @param order the byte order of the file being written
     */
    static byte[] toByteArray(String guid, ByteOrder order) {
        byte[] target = new byte[16];
        JtWriter.writeGuid(target, 0, guid, order);
        return target;
    }

    /**
     * Mixes a 64-bit value the way a hash does, so no field of the result survives a change to the
     * identity.
     */
    private static long mix(long value) {
        long z = (value ^ (value >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static void appendHex(StringBuilder out, int value, int width) {
        for (int shift = (width - 1) * 4; shift >= 0; shift -= 4) {
            out.append(HEX[(value >>> shift) & 0xF]);
        }
    }
}
