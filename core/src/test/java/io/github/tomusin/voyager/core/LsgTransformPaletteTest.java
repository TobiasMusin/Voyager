package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.codec.GeometricTransformAttributeElementRecord;
import io.github.tomusin.voyager.utils.BitByteBuffer;

/**
 * A rewritten transform element has to keep whatever the original element declared after its matrix
 * slots. The shared base attribute data fields V2 &mdash; a four-byte palette index &mdash; are part
 * of the element whenever the element's base attribute version byte says two, independently of the
 * file version, so dropping them leaves the copied header promising four bytes that are never
 * written: the reader then swallows the next element's length word as the palette index.
 *
 * <p>No bundled fixture carries a transform element with base version 2, so the element is built
 * here byte for byte and pushed through the synthesizer's writer.</p>
 */
class LsgTransformPaletteTest {

    /** Size of the logical element header that precedes an element body. */
    private static final int ELEMENT_HEADER_BYTES = 25;

    /** GUID of the geometric transform attribute element. */
    private static final String TRANSFORM_GUID = "{10DD1083-2AC8-11D1-9B-6B-00-80-C7-BB-59-97}";

    /** Presence mask with the four lowest slots set, so the element writes only four matrix slots. */
    private static final int PARTIAL_MASK = 0x000F;

    /**
     * A base version 2 element keeps its palette index even though the rewrite replaces every slot
     * and widens the mask to all sixteen slots.
     */
    @Test
    void rewrittenElementKeepsThePaletteIndexOfABaseVersionTwoElement() {
        byte[] original = transformElement(2, PARTIAL_MASK, -1);
        Matrix4x4f moved = Matrix4x4f.translation(1.5f, -2f, 3.25f);

        LsgSegmentSynthesizer.Out out = new LsgSegmentSynthesizer.Out(128, ByteOrder.LITTLE_ENDIAN);
        LsgSegmentSynthesizer.writeTransformElement(out, original, 0, original.length - 4, 7, moved, 1, true, 10);
        byte[] rewritten = out.toByteArray();

        GeometricTransformAttributeElementRecord record = decode(rewritten);
        assertEquals(2, record.baseAttributeDataRecord().versionNumber());
        assertNotNull(record.baseAttributeDataFieldsV2Record(), "the palette index has to survive the rewrite");
        assertEquals(0xFFFF_FFFFL, record.baseAttributeDataFieldsV2Record().paletteIndex(),
                () -> "palette index was " + record.baseAttributeDataFieldsV2Record().paletteIndex());
        assertMatrixClose(moved, record.transform());
        // The declared length has to cover the palette word, otherwise the next element starts early.
        assertEquals(rewritten.length, record.jtEndIndex(), "the element length under-runs its own fields");
    }

    /** A palette index other than the fallback entry has to be copied rather than reset. */
    @Test
    void rewrittenElementCopiesANonDefaultPaletteIndex() {
        byte[] original = transformElement(2, PARTIAL_MASK, 41);

        LsgSegmentSynthesizer.Out out = new LsgSegmentSynthesizer.Out(128, ByteOrder.LITTLE_ENDIAN);
        LsgSegmentSynthesizer.writeTransformElement(out, original, 0, original.length - 4, 7,
                Matrix4x4f.translation(0f, 0f, 0f), 1, true, 10);

        GeometricTransformAttributeElementRecord record = decode(out.toByteArray());
        assertEquals(41L, record.baseAttributeDataFieldsV2Record().paletteIndex());
    }

    /**
     * A base version 1 element has no palette index at all. Appending one would push every following
     * element four bytes out of place, so the rewrite has to stop after the last slot.
     */
    @Test
    void rewrittenElementWithoutAPaletteIndexStaysWithoutOne() {
        byte[] original = transformElement(1, PARTIAL_MASK, 0);

        LsgSegmentSynthesizer.Out out = new LsgSegmentSynthesizer.Out(128, ByteOrder.LITTLE_ENDIAN);
        LsgSegmentSynthesizer.writeTransformElement(out, original, 0, original.length - 4, 7,
                Matrix4x4f.translation(4f, 5f, 6f), 1, true, 10);
        byte[] rewritten = out.toByteArray();

        GeometricTransformAttributeElementRecord record = decode(rewritten);
        assertNull(record.baseAttributeDataFieldsV2Record(), "base version 1 elements have no palette index");
        // Four slots became sixteen, so the element grew by exactly twelve slots' worth of doubles.
        assertEquals(original.length + (16 - Integer.bitCount(PARTIAL_MASK)) * 8, rewritten.length);
        assertEquals(rewritten.length, record.jtEndIndex());
    }

    /**
     * Builds a JT 10.x transform element: header, base attribute data with the given version, the
     * element version, the presence mask, one {@code f64} per set mask bit, and the palette index
     * only when the base version is two.
     */
    private static byte[] transformElement(int baseVersion, int mask, int paletteIndex) {
        int slots = Integer.bitCount(mask);
        int bodyBytes = 1 + 9 + 1 + 2 + slots * 8 + (baseVersion >= 2 ? 4 : 0);
        ByteBuffer buf = ByteBuffer.allocate(ELEMENT_HEADER_BYTES + bodyBytes).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(ELEMENT_HEADER_BYTES + bodyBytes - 4);
        writeGuid(buf, TRANSFORM_GUID);
        buf.put((byte) 2);
        buf.putInt(7);
        buf.put((byte) baseVersion);
        buf.put((byte) 0);
        buf.putInt(0);
        buf.putInt(0);
        buf.put((byte) 1);
        buf.putShort((short) mask);
        for (int slot = 0; slot < slots; slot++) {
            buf.putDouble(slot + 1);
        }
        if (baseVersion >= 2) {
            buf.putInt(paletteIndex);
        }
        return buf.array();
    }

    /** Decodes an element body the way the reader does, with the header sitting directly before it. */
    private static GeometricTransformAttributeElementRecord decode(byte[] element) {
        BitByteBuffer buffer = new BitByteBuffer(ByteBuffer.wrap(element).order(ByteOrder.LITTLE_ENDIAN));
        buffer.setMajorVersion(10);
        return GeometricTransformAttributeElementRecord.fromByteBuffer(buffer, ELEMENT_HEADER_BYTES);
    }

    private static void writeGuid(ByteBuffer buf, String guid) {
        String[] parts = guid.replace("{", "").replace("}", "").split("-");
        buf.putInt(Integer.parseUnsignedInt(parts[0], 16));
        buf.putShort((short) Integer.parseUnsignedInt(parts[1], 16));
        buf.putShort((short) Integer.parseUnsignedInt(parts[2], 16));
        for (int i = 3; i < parts.length; i++) {
            buf.put((byte) Integer.parseUnsignedInt(parts[i], 16));
        }
    }

    private static void assertMatrixClose(Matrix4x4f expected, Matrix4x4f actual) {
        float[] want = expected.storage();
        float[] got = actual.storage();
        for (int i = 0; i < want.length; i++) {
            assertEquals(want[i], got[i], 1e-6f, "matrix slot " + i + " differs");
        }
    }
}
