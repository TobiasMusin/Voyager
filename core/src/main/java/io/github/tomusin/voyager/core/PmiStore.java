package io.github.tomusin.voyager.core;

import java.util.List;
import java.util.Map;

import io.github.tomusin.voyager.datastructures.BufferDeserializable;

/**
 * Product Manufacturing Information (PMI): annotations, GD&amp;T frames, datum references.
 * <p>
 * A JT file keeps PMI in its own segments and lets a node name the segments it owns, so PMI is
 * addressed the same way geometry is: by segment GUID. This store holds that mapping and the parsed
 * PMI Manager element envelopes; the annotation bodies stay as bytes until a caller asks for them,
 * which keeps the tens of megabytes a PMI-heavy file carries out of the snapshot until it is needed.
 * Fetch a segment with {@link JtSnapshot#rawSegment(SegmentInfo)} and decode it there.
 */
public final class PmiStore {

    private static final PmiStore EMPTY = new PmiStore(List.of(), Map.of(), List.of());

    private final List<BufferDeserializable> elements;
    private final Map<NodeId, List<SegmentInfo>> byNode;
    private final List<SegmentInfo> segments;

    PmiStore(List<BufferDeserializable> elements, Map<NodeId, List<SegmentInfo>> byNode,
            List<SegmentInfo> segments) {
        this.elements = List.copyOf(elements);
        this.byNode = Map.copyOf(byNode);
        this.segments = List.copyOf(segments);
    }

    public static PmiStore empty() {
        return EMPTY;
    }

    /** Every PMI Manager element envelope parsed out of the PMI Data segments, in file order. */
    public List<BufferDeserializable> elements() {
        return elements;
    }

    /** Every PMI Data segment in the file. */
    public List<SegmentInfo> pmiSegments() {
        return segments;
    }

    /**
     * The PMI segments a node owns. Empty for a node without annotations, which is the common case:
     * most trees carry PMI on a handful of nodes only.
     */
    public List<SegmentInfo> segments(NodeId nodeId) {
        return byNode.getOrDefault(nodeId, List.of());
    }

    public boolean isEmpty() {
        return segments.isEmpty();
    }

    @Override
    public String toString() {
        return "PmiStore[" + elements.size() + " elements, " + segments.size() + " segments, "
                + byNode.size() + " nodes]";
    }
}
