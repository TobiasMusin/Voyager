package io.github.tomusin.voyager.core.scene;

/**
 * Thrown when a glTF document cannot be read far enough to produce a usable {@link SceneGraph}.
 *
 * <p>Carries where in the document the failure was: a JSON position for a syntax error, or the
 * index of the accessor, view or buffer whose declared numbers contradict each other. A container
 * failure carries the byte offset in the file instead.
 *
 * <p>As with {@link io.github.tomusin.voyager.core.JtParseException}, problems that do not prevent a
 * usable graph are not exceptions: they are collected as diagnostics on the graph.
 */
public class GltfParseException extends RuntimeException {

    private final long fileOffset;
    private final String location;

    public GltfParseException(String message) {
        this(message, -1L, null, null);
    }

    public GltfParseException(String message, Throwable cause) {
        this(message, -1L, null, cause);
    }

    public GltfParseException(String message, long fileOffset) {
        this(message, fileOffset, null, null);
    }

    /**
     * @param location what in the document failed, e.g. {@code "accessor 12"} or a JSON position
     */
    public GltfParseException(String message, String location) {
        this(message, -1L, location, null);
    }

    public GltfParseException(String message, long fileOffset, String location, Throwable cause) {
        super(withLocation(message, fileOffset, location), cause);
        this.fileOffset = fileOffset;
        this.location = location;
    }

    /** Byte offset into the container, or -1 when the failure is not tied to one. */
    public long fileOffset() {
        return fileOffset;
    }

    /** The failing element of the document, or null when unknown. */
    public String location() {
        return location;
    }

    private static String withLocation(String message, long fileOffset, String location) {
        StringBuilder sb = new StringBuilder(message);
        if (fileOffset >= 0) {
            sb.append(" (offset ").append(fileOffset).append(')');
        }
        if (location != null) {
            sb.append(" [").append(location).append(']');
        }
        return sb.toString();
    }
}
