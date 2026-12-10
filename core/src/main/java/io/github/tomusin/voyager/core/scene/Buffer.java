package io.github.tomusin.voyager.core.scene;

import java.lang.foreign.MemorySegment;

/**
 * One of a document's byte stores: the GLB BIN chunk, the base64 payload of a data URI, or the
 * contents of a sidecar file named by a relative URI.
 *
 * <p>The bytes are held where they were read into, in the {@link SceneGraph}'s arena, so a 250 MB
 * buffer costs one off-heap allocation and nothing on the Java heap. {@code uri} is kept verbatim
 * so re-exporting a document names the same source it came from.
 *
 * @param index     position in the document's {@code buffers} array
 * @param name      optional document name, may be null
 * @param byteLength the length the document declares for this buffer
 * @param uri       the declared URI, null for the GLB BIN chunk
 * @param data      the resolved bytes, sliced to {@code byteLength}
 */
public record Buffer(int index, String name, long byteLength, String uri, MemorySegment data) {

    public Buffer {
        if (index < 0) throw new IllegalArgumentException("Buffer index must not be negative");
        if (byteLength < 0) throw new IllegalArgumentException("Buffer byteLength must not be negative");
        if (data == null) throw new IllegalArgumentException("Buffer data is required");
    }

    /** True when the buffer is the GLB BIN chunk, which has no URI. */
    public boolean isGlbBin() {
        return uri == null;
    }

    /** True when the buffer's bytes travel inside the JSON text as a base64 data URI. */
    public boolean isEmbedded() {
        return uri != null && uri.startsWith("data:");
    }
}
