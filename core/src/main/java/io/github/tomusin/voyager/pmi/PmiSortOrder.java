package io.github.tomusin.voyager.pmi;

/**
 * A model view sort order (PSI 14 Part 1 Figure 126), present only when the PMI Manager version
 * number is at least 2. Both string ids are {@code -1} when the order names no string.
 *
 * @param keyStringId   index into the PMI string table for the sort key
 * @param valueStringId index into the PMI string table for the sort value
 */
public record PmiSortOrder(int keyStringId, int valueStringId) {
}
