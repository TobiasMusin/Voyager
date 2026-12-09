package io.github.tomusin.voyager.core;

import java.util.List;
import java.util.Map;

import io.github.tomusin.voyager.datastructures.BufferDeserializable;

/**
 * File-level metadata: the logical elements of the Meta Data segment.
 * <p>
 * The store is filled during snapshot construction and never mutated afterwards, so reads need
 * no synchronisation and no defensive copying. {@link #properties(NodeId)} is the per-node view;
 * it is empty until the metadata-to-node association is decoded, which is why the file-level
 * list is the primary accessor today.
 */
public final class MetadataStore {

    /** A named metadata value as exposed to consumers. */
    public record Property(String key, String value, String type) {
        public Property {
            if (key == null || value == null) {
                throw new IllegalArgumentException("Property key and value must not be null");
            }
        }

        @Override
        public String toString() {
            return key + " = " + value;
        }
    }

    private final List<BufferDeserializable> elements;
    private final Map<NodeId, List<Property>> byNode;

    MetadataStore(List<BufferDeserializable> elements, Map<NodeId, List<Property>> byNode) {
        this.elements = List.copyOf(elements);
        this.byNode = Map.copyOf(byNode);
    }

    static MetadataStore empty() {
        return new MetadataStore(List.of(), Map.of());
    }

    /**
     * Every element Voyager managed to deserialize out of the Meta Data segment, in file order.
     * The records are the raw decoded JT records; consumers that need more than the modelled
     * properties can pattern-match them.
     */
    public List<BufferDeserializable> elements() {
        return elements;
    }

    /** Metadata attached to a node, usually empty; see {@link #elements()} for the file-level view. */
    public List<Property> properties(NodeId nodeId) {
        return byNode.getOrDefault(nodeId, List.of());
    }

    public boolean isEmpty() {
        return elements.isEmpty() && byNode.isEmpty();
    }

    @Override
    public String toString() {
        return "MetadataStore[" + elements.size() + " elements, " + byNode.size() + " nodes]";
    }
}
