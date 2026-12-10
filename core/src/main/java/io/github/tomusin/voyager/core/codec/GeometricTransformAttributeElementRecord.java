package io.github.tomusin.voyager.core.codec;

import io.github.tomusin.voyager.core.Matrix4x4f;
import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadNodesFromBufferUtils;

/**
 * JT Geometric Transform Attribute Element (GUID {@code {10DD1083-2AC8-11D1-9B-6B-00-80-C7-BB-59-97}}).
 *
 * <p>The element stores a 4x4 matrix sparsely: a 16-bit presence mask says which of the sixteen
 * matrix slots are written, and only those slots follow, in slot order. Unwritten slots keep the
 * identity value, so an element with an empty mask is an identity transform. Slots are stored
 * column-major, which is the layout {@link Matrix4x4f} already uses.
 *
 * <p>Version numbers are two bytes up to JT 9.x and one byte from JT 10.0 on; the {@code f64}
 * matrix slots are used from JT 9.5 on. JT 10.x additionally pads the element with a four-byte
 * trailer, which is why {@link #jtEndIndex()} reports the end of the element rather than the end of
 * the last matrix slot.
 */
public record GeometricTransformAttributeElementRecord(
        BaseAttributeDataRecord baseAttributeDataRecord,
        int versionNumber,
        int storedFlags,
        Matrix4x4f transform,
        int jtEndIndex) implements BufferDeserializable {

    /** Number of matrix slots in the presence mask. */
    private static final int MATRIX_SLOTS = 16;

    /** Size of the logical element header preceding the element body. */
    private static final int ELEMENT_HEADER_BYTES = 25;

    public static GeometricTransformAttributeElementRecord fromByteBuffer(BitByteBuffer buffer, int startIndex) {
        BaseAttributeDataRecord baseAttribute = BaseAttributeDataRecord.fromByteBuffer(buffer, startIndex);
        int cursor = baseAttribute.jtEndIndex();

        int versionWidth = ReadNodesFromBufferUtils.versionWidth(buffer);
        int versionNumber = ReadNodesFromBufferUtils.readElementVersion(buffer, cursor);
        cursor += versionWidth;

        int storedFlags = buffer.getUnsignedShort(cursor);
        cursor += 2;

        // From JT 9.5 on the matrix is stored in double precision; older files use single precision.
        boolean wide = buffer.getMajorVersion() > 8;
        int slotSize = wide ? 8 : 4;

        float[] matrix = identityMatrix();
        int mask = 0x8000;
        for (int slot = 0; slot < MATRIX_SLOTS; slot++) {
            if ((storedFlags & mask) != 0) {
                matrix[slot] = wide ? (float) buffer.getDouble(cursor) : buffer.getFloat(cursor);
                cursor += slotSize;
            }
            mask >>>= 1;
        }

        // JT 10.x pads the element with a four-byte trailer after the matrix slots, so report the
        // end of the element rather than the end of the last slot. The logical element header sits
        // directly before the body and carries the element length.
        int elementHeaderStart = startIndex - ELEMENT_HEADER_BYTES;
        int elementEnd = cursor;
        if (elementHeaderStart >= 0) {
            int declaredEnd = elementHeaderStart + buffer.getInt(elementHeaderStart) + 4;
            if (declaredEnd >= cursor && declaredEnd <= buffer.capacity()) {
                elementEnd = declaredEnd;
            }
        }

        return new GeometricTransformAttributeElementRecord(
                baseAttribute,
                versionNumber,
                storedFlags,
                toMatrix(matrix),
                elementEnd);
    }

    private static float[] identityMatrix() {
        float[] matrix = new float[MATRIX_SLOTS];
        matrix[0] = 1f;
        matrix[5] = 1f;
        matrix[10] = 1f;
        matrix[15] = 1f;
        return matrix;
    }

    private static Matrix4x4f toMatrix(float[] m) {
        return new Matrix4x4f(m[0], m[1], m[2], m[3], m[4], m[5], m[6], m[7],
                m[8], m[9], m[10], m[11], m[12], m[13], m[14], m[15]);
    }
}
