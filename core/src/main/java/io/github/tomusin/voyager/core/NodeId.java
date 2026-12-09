package io.github.tomusin.voyager.core;

/**
 * Stable identity of a scene-graph node inside one {@link JtSnapshot}.
 *
 * <p>A {@code NodeId} is a dense index into the snapshot's node table. It is assigned once while
 * the snapshot is built and is never reordered, so it stays valid for the whole snapshot
 * lifetime. It is deliberately a value type rather than an object identity: it can be used as a
 * map key, sent over the wire, or stored in a GPU buffer without pinning the node itself.</p>
 *
 * <p>Ids are <em>not</em> unique across snapshots. The JT {@code Object ID} and the element GUID
 * are the cross-snapshot identities; see {@link NodeHandle#objectId()} and
 * {@link NodeHandle#guid()}.</p>
 *
 * @param index dense index of the node inside its snapshot
 */
public record NodeId(int index) implements Comparable<NodeId> {

    public NodeId {
        if (index < 0) {
            throw new IllegalArgumentException("Node index must not be negative: " + index);
        }
    }

    @Override
    public int compareTo(NodeId other) {
        return Integer.compare(index, other.index);
    }
}
