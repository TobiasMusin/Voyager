package io.github.tomusin.voyager.core.geometry;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * Layout and packing helpers shared by {@link MeshView} and {@link GeometryRef}.
 *
 * <p>All geometry is stored planar: all X values, then all Y values, then all Z values.
 * That matches the dequantizers, which already produce one array per component, so the
 * copy into off-heap memory is a straight {@code MemorySegment.copy} per component.
 */
public final class GeometryCodec {

    /** Little-endian float, the element layout of every position/normal segment. */
    public static final ValueLayout.OfFloat JAVA_FLOAT = ValueLayout.JAVA_FLOAT_UNALIGNED;
    /** Little-endian int, the element layout of every index segment. */
    public static final ValueLayout.OfInt JAVA_INT = ValueLayout.JAVA_INT_UNALIGNED;

    /** Segment used for an absent stream. Reading it is never attempted: the count guards it. */
    public static final MemorySegment NULL = MemorySegment.NULL;

    private GeometryCodec() {
    }

    /**
     * Packs planar position components off-heap as {@code [x0..xn, y0..yn, z0..zn]}.
     *
     * @param components the three component arrays; a missing or short component is zero-filled
     * @param vertexCount number of vertices, i.e. the length of the first component
     * @return segment of {@code vertexCount * 3} floats
     */
    public static MemorySegment putPlanarFloats(Arena arena, float[][] components, int vertexCount) {
        MemorySegment segment = arena.allocate((long) vertexCount * 3 * Float.BYTES, Float.BYTES);
        for (int component = 0; component < 3; component++) {
            long base = (long) component * vertexCount * Float.BYTES;
            float[] values = (components != null && component < components.length) ? components[component] : null;
            int available = values == null ? 0 : Math.min(values.length, vertexCount);
            if (available > 0) {
                segment.asSlice(base, (long) available * Float.BYTES)
                        .copyFrom(MemorySegment.ofArray(values).asSlice(0, (long) available * Float.BYTES));
            }
            if (available < vertexCount) {
                segment.asSlice(base + (long) available * Float.BYTES,
                        (long) (vertexCount - available) * Float.BYTES).fill((byte) 0);
            }
        }
        return segment;
    }

    /** Packs an int array off-heap. A null array yields a zero-length segment. */
    public static MemorySegment putInts(Arena arena, int[] values) {
        if (values == null || values.length == 0) {
            return NULL;
        }
        MemorySegment segment = arena.allocate((long) values.length * Integer.BYTES, Integer.BYTES);
        segment.copyFrom(MemorySegment.ofArray(values));
        return segment;
    }

    /** Returns a zero-filled off-heap segment of {@code count} ints. */
    public static MemorySegment allocateInts(Arena arena, int count) {
        return arena.allocate((long) count * Integer.BYTES, Integer.BYTES);
    }

    /** Reads {@code values} into a zero-filled off-heap segment of {@code count} ints. */
    public static MemorySegment putIntsPadded(Arena arena, int[] values, int count) {
        MemorySegment segment = allocateInts(arena, count);
        if (values != null) {
            int available = Math.min(values.length, count);
            if (available > 0) {
                segment.asSlice(0, (long) available * Integer.BYTES)
                        .copyFrom(MemorySegment.ofArray(values).asSlice(0, (long) available * Integer.BYTES));
            }
        }
        return segment;
    }

    /**
     * Copies a planar off-heap block back into the {@code float[component][count]} shape the
     * legacy {@code TreeNode} accessors return. An absent block yields an all-zero array rather
     * than {@code null}, so callers only have to check the component count.
     */
    public static float[][] toPlanarArrays(MemorySegment segment, int componentCount, int count) {
        float[][] out = new float[componentCount][count];
        if (segment == null || segment == NULL || count <= 0) {
            return out;
        }
        for (int component = 0; component < componentCount; component++) {
            MemorySegment view = segment.asSlice((long) component * count * Float.BYTES,
                    (long) count * Float.BYTES);
            for (int i = 0; i < count; i++) {
                out[component][i] = view.getAtIndex(JAVA_FLOAT, i);
            }
        }
        return out;
    }

    /** Reads one planar component value, or {@code 0.0f} when the stream is absent or short. */
    public static float component(MemorySegment segment, int vertexCount, int component, int index) {
        if (segment == null || segment == NULL || index < 0 || index >= vertexCount) {
            return 0.0f;
        }
        return segment.getAtIndex(JAVA_FLOAT, (long) component * vertexCount + index);
    }
}
