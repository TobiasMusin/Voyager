package io.github.tomusin.voyager.core.scene;

import java.util.Arrays;

/**
 * How a {@link BufferView}'s bytes should be read: element type, component shape and count.
 *
 * <p>An accessor is the document's only description of its numbers, so it is also the place a
 * malformed file is caught: the declared count has to fit the view it points at. Voyager checks
 * that while reading and reports a mismatch instead of trusting either number.
 *
 * <p>Sparse accessors are deliberately not modelled. They replace a run of elements with an
 * index/value table stored elsewhere, which no JT consumer can use, and none appear in the files
 * Voyager reads; such an accessor is reported and skipped rather than silently mis-read.
 *
 * @param index         position in the document's {@code accessors} array
 * @param name          optional document name, may be null
 * @param viewIndex     index into {@link SceneGraph#views()}, or -1 for a sparse accessor
 * @param byteOffset    offset within that view where the accessor starts
 * @param componentType element type
 * @param count         number of elements
 * @param elementType   components per element and their layout
 * @param normalized    whether integer values are to be read as normalised fixed-point
 * @param min           declared component-wise minimum, may be null
 * @param max           declared component-wise maximum, may be null
 */
public record Accessor(int index, String name, int viewIndex, int byteOffset, ComponentType componentType,
                       int count, ElementType elementType, boolean normalized, float[] min, float[] max) {

    public Accessor {
        if (index < 0) throw new IllegalArgumentException("Accessor index must not be negative");
        if (count < 0) throw new IllegalArgumentException("Accessor count must not be negative");
        if (byteOffset < 0) throw new IllegalArgumentException("Accessor byteOffset must not be negative");
        if (componentType == null) throw new IllegalArgumentException("componentType is required");
        if (elementType == null) throw new IllegalArgumentException("elementType is required");
    }

    /** True when the accessor draws its values from a buffer view rather than a sparse table. */
    public boolean isBufferBacked() {
        return viewIndex >= 0;
    }

    /**
     * Typed access into the document's bytes for this accessor.
     *
     * @throws IllegalArgumentException when the accessor is sparse, or when its declared count
     *                                  does not fit the view it names
     */
    public ElementChannel channel(SceneGraph graph) {
        if (!isBufferBacked()) {
            throw new IllegalArgumentException("Sparse accessor " + index + " has no buffer view");
        }
        BufferView view = graph.view(viewIndex);
        Buffer buffer = graph.buffer(view.bufferIndex());
        int elementBytes = componentType.byteSize() * elementType.componentCount();
        long available = view.byteLength() - byteOffset;
        if (available < 0) {
            throw new IllegalArgumentException("Accessor " + index + " starts at " + byteOffset
                    + " past the end of view " + viewIndex + " (" + view.byteLength() + " bytes)");
        }
        int stride = view.byteStride() > 0 ? view.byteStride() : elementBytes;
        long capacity = available < elementBytes ? 0 : (available - elementBytes) / stride + 1;
        if (count > capacity) {
            throw new IllegalArgumentException("Accessor " + index + " declares " + count
                    + " elements but view " + viewIndex + " holds at most " + capacity);
        }
        long used = (long) (count - 1) * stride + elementBytes;
        return new ElementChannel(buffer.data().asSlice(view.byteOffset() + byteOffset, used),
                stride, componentType, elementType.componentCount());
    }

    /**
     * Array components are compared by value, which the record's generated equality would not do.
     */
    @Override
    public boolean equals(Object other) {
        return other instanceof Accessor that
                && index == that.index
                && viewIndex == that.viewIndex
                && byteOffset == that.byteOffset
                && componentType == that.componentType
                && count == that.count
                && elementType == that.elementType
                && normalized == that.normalized
                && Arrays.equals(min, that.min)
                && Arrays.equals(max, that.max)
                && java.util.Objects.equals(name, that.name);
    }

    @Override
    public int hashCode() {
        int result = java.util.Objects.hash(index, name, viewIndex, byteOffset, componentType, count,
                elementType, normalized);
        result = 31 * result + Arrays.hashCode(min);
        return 31 * result + Arrays.hashCode(max);
    }

    @Override
    public String toString() {
        return "Accessor[" + index + " " + elementType + " " + componentType + " x" + count
                + " view " + viewIndex + " @ " + byteOffset
                + (min != null ? " min " + Arrays.toString(min) : "")
                + (max != null ? " max " + Arrays.toString(max) : "") + "]";
    }
}
