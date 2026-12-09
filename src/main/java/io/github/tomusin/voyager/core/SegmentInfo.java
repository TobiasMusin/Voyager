package io.github.tomusin.voyager.core;

import io.github.tomusin.voyager.segments.DataSegmentType;

/**
 * One row of the JT table of contents, as recorded in the snapshot.
 * <p>
 * This is the discovery half of the full-access escape hatch: {@code segments()} lists what a
 * file actually contains, {@link JtSnapshot#rawSegment(SegmentInfo)} hands out the undecoded
 * bytes of any row. Together they make "full access to the data" true even for JT features
 * Voyager has not modelled yet (PMI, glyph/tessellation, XTK/XT_B representations, ...).
 *
 * @param guid      the segment GUID as it appears in the file, e.g. {@code {0A82A6A5-...}}
 * @param typeId    the raw segment type id from the table of contents
 * @param type      the decoded segment type, {@link DataSegmentType#UNKNOWN} when unrecognised
 * @param offset    absolute byte offset of the segment header from the start of the file
 * @param length    declared segment length in bytes, measured from {@code offset}
 */
public record SegmentInfo(String guid, int typeId, DataSegmentType type, long offset, long length) {

    public SegmentInfo {
        if (guid == null || guid.isEmpty()) {
            throw new IllegalArgumentException("Segment GUID must not be empty");
        }
        if (type == null) {
            throw new IllegalArgumentException("Segment type must not be null");
        }
        if (offset < 0 || length < 0) {
            throw new IllegalArgumentException("Segment offset and length must not be negative");
        }
    }
}
