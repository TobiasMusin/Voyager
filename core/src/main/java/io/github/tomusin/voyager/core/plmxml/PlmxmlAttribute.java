package io.github.tomusin.voyager.core.plmxml;

/**
 * An attribute exactly as the file wrote it: the name including any namespace prefix, the value
 * after XML unescaping.
 *
 * <p>The name is kept verbatim rather than split into namespace and local part because Voyager's
 * job with a file it did not write is to hand it back unchanged. A prefix that was parsed away
 * cannot be put back the same way, so it is never taken apart.</p>
 *
 * @param name  attribute name as written, e.g. {@code id} or {@code vis:style}
 * @param value attribute value, unescaped
 */
public record PlmxmlAttribute(String name, String value) {

    public PlmxmlAttribute {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Ein Attribut braucht einen Namen");
        }
        value = value == null ? "" : value;
    }

    /** The name without its namespace prefix, for matching a name Voyager cares about. */
    public String localName() {
        int colon = name.indexOf(':');
        return colon < 0 ? name : name.substring(colon + 1);
    }
}
