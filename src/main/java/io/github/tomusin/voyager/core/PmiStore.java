package io.github.tomusin.voyager.core;

import java.util.List;

/**
 * Product Manufacturing Information (PMI): annotations, GD&amp;T frames, datum references.
 * <p>
 * The shape is real, the decoding is not: PMI segments are listed by {@link JtSnapshot#segments()}
 * and their bytes are reachable through {@link JtSnapshot#rawSegment(SegmentInfo)}, but Voyager has
 * no PMI element decoders yet. The store is therefore empty for every file, and the API exists so
 * that consumers can code against it now and get data later without another breaking change.
 */
public final class PmiStore {

    private static final PmiStore EMPTY = new PmiStore();

    public static PmiStore empty() {
        return EMPTY;
    }

    /** Annotations attached to a node. Always empty until PMI decoding lands. */
    public List<Object> annotations(NodeId nodeId) {
        return List.of();
    }

    /** PMI segments present in the file. Always empty until PMI decoding lands. */
    public List<SegmentInfo> pmiSegments() {
        return List.of();
    }

    public boolean isEmpty() {
        return true;
    }

    @Override
    public String toString() {
        return "PmiStore[empty: PMI decoding not implemented]";
    }
}
