package io.github.tomusin.voyager.core.plmxml;

/**
 * Thrown when a PLMXML file cannot be read far enough to produce a usable structure.
 *
 * <p>Problems that do <em>not</em> prevent a usable structure are not exceptions: they are collected
 * in {@link PlmxmlDocument#diagnostics()}, the same way a damaged JT file still yields the parts
 * that parsed.</p>
 */
public class PlmxmlParseException extends RuntimeException {

    private final long lineNumber;
    private final long columnNumber;

    public PlmxmlParseException(String message) {
        this(message, -1L, -1L, null);
    }

    public PlmxmlParseException(String message, Throwable cause) {
        this(message, -1L, -1L, cause);
    }

    public PlmxmlParseException(String message, long lineNumber, long columnNumber) {
        this(message, lineNumber, columnNumber, null);
    }

    public PlmxmlParseException(String message, long lineNumber, long columnNumber, Throwable cause) {
        super(withLocation(message, lineNumber, columnNumber), cause);
        this.lineNumber = lineNumber;
        this.columnNumber = columnNumber;
    }

    /** Line of the document the problem was found on, or -1 when unknown. */
    public long lineNumber() {
        return lineNumber;
    }

    /** Column on that line, or -1 when unknown. */
    public long columnNumber() {
        return columnNumber;
    }

    private static String withLocation(String message, long lineNumber, long columnNumber) {
        if (lineNumber < 0) {
            return message;
        }
        return message + " (Zeile " + lineNumber + ", Spalte " + columnNumber + ")";
    }
}
