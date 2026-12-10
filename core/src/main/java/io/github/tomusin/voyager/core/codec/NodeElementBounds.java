package io.github.tomusin.voyager.core.codec;

import io.github.tomusin.voyager.datastructures.BBoxF32;
import io.github.tomusin.voyager.datastructures.BufferDeserializable;

/**
 * Reads the axis-aligned bounding box that a node element carries in the file itself.
 * <p>
 * Only some element types store a box, and the spec is not consistent about which space it is in: a
 * shape's box is in the shape's own space, a partition's box is explicitly untransformed. Callers
 * therefore treat these as a hint and refine them by unioning the boxes of the geometry actually
 * attached below a node.
 * <p>
 * The returned array is six floats in minX, minY, minZ, maxX, maxY, maxZ order, or null when the
 * element type stores no box.
 */
public final class NodeElementBounds {

    private NodeElementBounds() {
    }

    /** The box stored by a decoded node element, or null when it stores none. */
    public static float[] of(BufferDeserializable element) {
        if (element instanceof BaseShapeNodeElement shape) {
            return of(shape.baseShapeDataRecord());
        }
        if (element instanceof TriStripSetShapeNodeElementRecord strips) {
            return of(strips.vertexShapeDataRecord());
        }
        if (element instanceof PartitionNodeElementRecord partition) {
            return of(partition.untransformedBBox());
        }
        return null;
    }

    private static float[] of(BaseShapeDataRecord record) {
        return record == null ? null : of(record.bboxF32());
    }

    private static float[] of(VertexShapeDataRecord record) {
        return record == null ? null : of(record.baseShapeDataRecord());
    }

    private static float[] of(BBoxF32 box) {
        if (box == null || box.min() == null || box.max() == null) {
            return null;
        }
        float minX = box.min().x();
        float minY = box.min().y();
        float minZ = box.min().z();
        float maxX = box.max().x();
        float maxY = box.max().y();
        float maxZ = box.max().z();
        if (!isUsable(minX) || !isUsable(minY) || !isUsable(minZ)
                || !isUsable(maxX) || !isUsable(maxY) || !isUsable(maxZ)) {
            return null;
        }
        // Some writers leave the field zeroed rather than omitting it.
        if (minX == 0.0f && minY == 0.0f && minZ == 0.0f
                && maxX == 0.0f && maxY == 0.0f && maxZ == 0.0f) {
            return null;
        }
        return new float[] { minX, minY, minZ, maxX, maxY, maxZ };
    }

    private static boolean isUsable(float value) {
        return value == Float.MAX_VALUE || Float.isFinite(value);
    }
}
