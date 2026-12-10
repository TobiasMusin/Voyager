package io.github.tomusin.voyager.core.scene;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * Typed element access into one region of a {@link Buffer}, without copying it out.
 *
 * <p>A glTF {@code accessor} says where its values live ({@code bufferView.byteOffset}), how many
 * there are ({@code count}), what each is made of ({@code type} and {@code componentType}) and how
 * they are spaced ({@code byteStride}). That is already an off-heap design: it describes a stride
 * and an offset rather than demanding a materialised array. So an imported scene keeps the bytes
 * where they are and reads them through this record, exactly as a decoded JT mesh keeps its
 * tessellation in the snapshot's arena and is read through {@code MeshView}.
 *
 * <p>The segment is already sliced to the view's own region, so index {@code 0} is the view's first
 * element. A stride of {@code 0} is resolved to the tight element size before construction, so the
 * stride here is always explicit.
 *
 * @param buffer        the view's bytes, sliced to {@code byteLength}
 * @param byteStride    bytes between consecutive elements; at least one element's size
 * @param componentType element type
 * @param componentCount components per element, i.e. 1 for SCALAR, 16 for MAT4
 */
public record ElementChannel(MemorySegment buffer, int byteStride, ComponentType componentType,
                             int componentCount) {

    public ElementChannel {
        if (buffer == null) throw new IllegalArgumentException("buffer is required");
        if (componentType == null) throw new IllegalArgumentException("componentType is required");
        if (componentCount < 1 || componentCount > 16) {
            throw new IllegalArgumentException("Component count out of range: " + componentCount);
        }
        int elementBytes = componentType.byteSize() * componentCount;
        if (byteStride < elementBytes) {
            throw new IllegalArgumentException(
                    "Stride " + byteStride + " is smaller than the " + elementBytes + " byte element");
        }
    }

    /** Bytes one element occupies, ignoring the spacing between elements. */
    public int elementBytes() {
        return componentType.byteSize() * componentCount;
    }

    /** How many elements the region holds, which is what {@code accessor.count} has to agree with. */
    public long elementCount() {
        long usable = buffer.byteSize() - elementBytes();
        return usable < 0 ? 0 : usable / byteStride + 1;
    }

    /**
     * The region as one contiguous run, for the common case where the elements are tightly packed.
     * A renderer can upload this straight to a GPU buffer.
     *
     * @return the segment itself when packed, otherwise null when a stride separates the elements
     */
    public MemorySegment packed() {
        return byteStride == elementBytes() ? buffer : null;
    }

    /** Component {@code component} of element {@code element}, as a float. */
    public float floatAt(int element, int component) {
        long at = elementOffset(element, component);
        return switch (componentType) {
            case FLOAT -> buffer.get(ValueLayout.JAVA_FLOAT_UNALIGNED, at);
            case BYTE -> buffer.get(ValueLayout.JAVA_BYTE, at);
            case UNSIGNED_BYTE -> buffer.get(ValueLayout.JAVA_BYTE, at) & 0xFF;
            case SHORT -> buffer.get(ValueLayout.JAVA_SHORT_UNALIGNED, at);
            case UNSIGNED_SHORT -> buffer.get(ValueLayout.JAVA_SHORT_UNALIGNED, at) & 0xFFFF;
            case UNSIGNED_INT -> Integer.toUnsignedLong(buffer.get(ValueLayout.JAVA_INT_UNALIGNED, at));
        };
    }

    /** Component {@code component} of element {@code element}, as a signed int. */
    public int intAt(int element, int component) {
        return (int) longAt(element, component);
    }

    /**
     * Component {@code component} of element {@code element}, widened without losing an unsigned
     * high bit. Unsigned int indices above 2^31-1 need this. A float channel yields its raw bits,
     * which is only useful for a bitwise comparison.
     */
    public long longAt(int element, int component) {
        long at = elementOffset(element, component);
        return switch (componentType) {
            case BYTE -> buffer.get(ValueLayout.JAVA_BYTE, at);
            case UNSIGNED_BYTE -> buffer.get(ValueLayout.JAVA_BYTE, at) & 0xFFL;
            case SHORT -> buffer.get(ValueLayout.JAVA_SHORT_UNALIGNED, at);
            case UNSIGNED_SHORT -> buffer.get(ValueLayout.JAVA_SHORT_UNALIGNED, at) & 0xFFFFL;
            case UNSIGNED_INT, FLOAT -> buffer.get(ValueLayout.JAVA_INT_UNALIGNED, at);
        };
    }

    private long elementOffset(int element, int component) {
        long capacity = elementCount();
        if (element < 0 || element >= capacity) {
            throw new IndexOutOfBoundsException("Element " + element + " of " + capacity);
        }
        if (component < 0 || component >= componentCount) {
            throw new IndexOutOfBoundsException("Component " + component + " of " + componentCount);
        }
        return (long) element * byteStride + (long) component * componentType.byteSize();
    }
}
