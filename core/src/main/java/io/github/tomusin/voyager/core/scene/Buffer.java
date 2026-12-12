package io.github.tomusin.voyager.core.scene;

import java.lang.foreign.MemorySegment;

/**
 * One of a document's byte stores: the GLB BIN chunk, the base64 payload of a data URI, or the
 * contents of a sidecar file named by a relative URI.
 *
 * <p>A small buffer is copied into the {@link SceneGraph}'s arena, so it costs one off-heap
 * allocation and nothing on the Java heap, and {@link SceneGraph#close()} releases it. A buffer from
 * a file at or above {@code GltfImporter}'s mapping threshold is a read-only memory mapping of the
 * file instead: it is demand paged, so only the pages an accessor actually reads become resident,
 * and the cost of a 250 MB payload is the pages touched rather than the whole payload. A mapping is
 * not in the arena, so closing the graph does not unmap it; it is released when the buffer's cleaner
 * runs. That is why the threshold exists: below it the page faults cost more than the copy is worth,
 * and the arena stays the single place the bytes live.
 *
 * <p>{@code uri} is kept verbatim so re-exporting a document names the same source it came from.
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
