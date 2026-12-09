package io.github.tomusin.voyager.core;

/**
 * Thrown when a JT file cannot be read far enough to produce a usable snapshot.
 *
 * <p>Carries the file offset and segment GUID when the failure can be localised, which is
 * what makes a report actionable: "the ShapeLOD segment at offset 4194304 has an element
 * length that runs past the end of the segment" is a different conversation from "the file
 * is not a JT file".
 *
 * <p>Problems that do <em>not</em> prevent a usable snapshot are not exceptions: they are
 * collected in {@link JtSnapshot#diagnostics()} so a damaged file still yields the parts
 * that parsed.
 */
public class JtParseException extends RuntimeException {

    private final long fileOffset;
    private final String segmentGuid;

    public JtParseException(String message) {
        this(message, -1L, null, null);
    }

    public JtParseException(String message, Throwable cause) {
        this(message, -1L, null, cause);
    }

    public JtParseException(String message, long fileOffset, String segmentGuid) {
        this(message, fileOffset, segmentGuid, null);
    }

    public JtParseException(String message, long fileOffset, String segmentGuid, Throwable cause) {
        super(withLocation(message, fileOffset, segmentGuid), cause);
        this.fileOffset = fileOffset;
        this.segmentGuid = segmentGuid;
    }

    /** Byte offset into the file, or -1 when the failure is not tied to one. */
    public long fileOffset() {
        return fileOffset;
    }

    /** GUID of the segment being read, or null when unknown. */
    public String segmentGuid() {
        return segmentGuid;
    }

    private static String withLocation(String message, long fileOffset, String segmentGuid) {
        StringBuilder sb = new StringBuilder(message);
        if (fileOffset >= 0) {
            sb.append(" (offset ").append(fileOffset).append(')');
        }
        if (segmentGuid != null) {
            sb.append(" [segment ").append(segmentGuid).append(']');
        }
        return sb.toString();
    }
}
