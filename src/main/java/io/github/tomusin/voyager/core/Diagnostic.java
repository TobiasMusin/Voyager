package io.github.tomusin.voyager.core;

/**
 * A non-fatal problem found while reading a file: an element that could not be
 * deserialized, a geometry stream that failed validation, a name with no
 * translation. Diagnostics are collected instead of thrown so that a damaged
 * file still yields a usable snapshot, and so that callers (and tests) can
 * assert on what was wrong instead of scraping log output.
 *
 * @param severity how much was lost
 * @param code     stable machine-readable identifier, e.g. {@code "geometry.topology"}
 * @param message  human-readable detail
 * @param nodeId   the affected node, or {@code null} when not node-specific
 * @param guid     the affected segment or element GUID, or {@code null}
 */
public record Diagnostic(Severity severity, String code, String message, NodeId nodeId, String guid) {

    public enum Severity {
        /** Nothing was lost; worth knowing (e.g. an unmodelled element type). */
        INFO,
        /** Part of the file was skipped; the snapshot is still usable. */
        WARNING,
        /** A whole feature was unavailable (e.g. all geometry of one node). */
        ERROR
    }

    public Diagnostic {
        if (severity == null) throw new IllegalArgumentException("severity is required");
        if (code == null || code.isBlank()) throw new IllegalArgumentException("code is required");
    }

    public static Diagnostic info(String code, String message) {
        return new Diagnostic(Severity.INFO, code, message, null, null);
    }

    public static Diagnostic warning(String code, String message) {
        return new Diagnostic(Severity.WARNING, code, message, null, null);
    }

    public static Diagnostic warning(String code, String message, NodeId nodeId) {
        return new Diagnostic(Severity.WARNING, code, message, nodeId, null);
    }

    public static Diagnostic error(String code, String message) {
        return new Diagnostic(Severity.ERROR, code, message, null, null);
    }

    /** Formats the diagnostic the way a CLI would print it. */
    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder(severity.name()).append(" [").append(code).append(']');
        if (nodeId != null) sb.append(" node ").append(nodeId.index());
        if (guid != null) sb.append(" ").append(guid);
        return sb.append(": ").append(message == null ? "" : message).toString();
    }
}
