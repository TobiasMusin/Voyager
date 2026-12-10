package io.github.tomusin.voyager.core.scene;

/**
 * A contiguous window into one {@link Buffer}, the unit accessors point at.
 *
 * @param index      position in the document's {@code bufferViews} array
 * @param bufferIndex index into {@link SceneGraph#buffers()}
 * @param byteOffset where the window starts in the buffer
 * @param byteLength how long the window is
 * @param byteStride bytes between consecutive elements when a view interleaves attributes;
 *                   0 means the elements are tightly packed
 * @param target     the GL binding the document suggests for the view, or 0 when unspecified
 */
public record BufferView(int index, int bufferIndex, long byteOffset, long byteLength, int byteStride,
                         int target) {

    /** {@code ARRAY_BUFFER}, the binding for vertex attribute data. */
    public static final int TARGET_ARRAY_BUFFER = 34962;
    /** {@code ELEMENT_ARRAY_BUFFER}, the binding for index data. */
    public static final int TARGET_ELEMENT_ARRAY_BUFFER = 34963;

    public BufferView {
        if (index < 0) throw new IllegalArgumentException("BufferView index must not be negative");
        if (byteOffset < 0 || byteLength < 0 || byteStride < 0) {
            throw new IllegalArgumentException("BufferView offsets and strides must not be negative");
        }
    }

    /** True when the view declares a binding for index data. */
    public boolean isIndexView() {
        return target == TARGET_ELEMENT_ARRAY_BUFFER;
    }
}
