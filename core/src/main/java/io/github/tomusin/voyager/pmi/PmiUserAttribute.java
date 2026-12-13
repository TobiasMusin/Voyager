package io.github.tomusin.voyager.pmi;

/**
 * A file-level PMI key/value pair, resolved against the PMI string table.
 *
 * @param keyStringId   string table index of the key, or -1
 * @param valueStringId string table index of the value, or -1
 */
public record PmiUserAttribute(int keyStringId, int valueStringId) {
}
