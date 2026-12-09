package io.github.tomusin.voyager.core;

import java.util.List;

import io.github.tomusin.voyager.core.geometry.GeometryRef;
import io.github.tomusin.voyager.core.geometry.MeshView;

/**
 * Read-only view of one node in a {@link JtSnapshot}.
 * <p>
 * A handle is a (snapshot, {@link NodeId}) pair: it carries no state of its own, so handing one
 * out is cheap and two handles for the same node are interchangeable. Everything it returns comes
 * from tables the snapshot built once, which is what lets the snapshot be shared across threads
 * without copying.
 * <p>
 * JT identifies logical nodes by a file-local object ID, not by a GUID, so node identity is
 * {@link #id()} within a snapshot and {@link #objectId()} across snapshots. The only GUID attached
 * to a node is the GUID of its element <em>type</em>, exposed as {@link #typeGuid()}.
 */
public final class NodeHandle {

    private final JtSnapshot snapshot;
    private final NodeId id;

    NodeHandle(JtSnapshot snapshot, NodeId id) {
        this.snapshot = snapshot;
        this.id = id;
    }

    /** Dense snapshot-local identity, stable for the lifetime of the snapshot. */
    public NodeId id() {
        return id;
    }

    /** File-local object ID as it appears in the JT logical scene graph. */
    public int objectId() {
        return snapshot.objectId(id);
    }

    /** GUID of the JT element type backing this node, e.g. the Partition node GUID. */
    public String typeGuid() {
        return snapshot.typeGuids[id.index()];
    }

    /** Element type name, e.g. {@code PARTITION_NODE_ELEMENT}. Kept for one release cycle. */
    public String nodeType() {
        return snapshot.nodeTypes[id.index()];
    }

    /** Coarse classification of the node. */
    public NodeKind kind() {
        return snapshot.kinds[id.index()];
    }

    /** Display name (LANG translations applied once at construction), or null when unnamed. */
    public String name() {
        return snapshot.names[id.index()];
    }

    /**
     * Node visibility as declared by the file. JT stores this in the node flags of the base node
     * data, which Voyager does not decode yet, so this is currently always true; renderer-side
     * visibility is a separate concern.
     */
    public boolean visible() {
        return true;
    }

    /**
     * Transform relative to the parent. JT stores it in the Transform And Bounds record, which
     * Voyager does not decode yet, so this is identity rather than a guess.
     */
    public Matrix4x4f localTransform() {
        return Matrix4x4f.IDENTITY;
    }

    /** Node bounds from the file. Empty until Transform And Bounds decoding lands. */
    public BoundingBox bounds() {
        return BoundingBox.EMPTY;
    }

    public boolean hasGeometry() {
        return snapshot.geometryRefs[id.index()] != null;
    }

    /**
     * Memoising handle for this node's tessellation, or null when the node carries none. The
     * decoded streams live in the snapshot's arena and are freed by {@link JtSnapshot#close()}.
     */
    public GeometryRef geometry() {
        return snapshot.geometryRefs[id.index()];
    }

    /** Decoded mesh, or null when the node has no geometry or no topological representation. */
    public MeshView mesh() {
        GeometryRef ref = geometry();
        return ref == null || ref.representation() == null ? null : ref.mesh();
    }

    /** Attributes resolved onto this node (property table plus attribute atoms). */
    public Attributes attributes() {
        return snapshot.attributes[id.index()];
    }

    /** Metadata attached to this node; see {@link MetadataStore#properties(NodeId)}. */
    public List<MetadataStore.Property> properties() {
        return snapshot.metadata().properties(id);
    }

    /** Children in file order. */
    public List<NodeId> children() {
        return snapshot.children(id);
    }

    /** Parent, or null for a root. */
    public NodeId parent() {
        int parent = snapshot.parentIndex(id);
        return parent < 0 ? null : new NodeId(parent);
    }

    /**
     * The mutable legacy node this snapshot entry was built from. Exists only while
     * {@code TreeNode} consumers are being migrated; it goes away with the adapter.
     */
    @Deprecated
    public io.github.tomusin.voyager.datastructures.TreeNode legacyNode() {
        return snapshot.legacyNodes[id.index()];
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof NodeHandle handle && handle.snapshot == snapshot && handle.id.equals(id);
    }

    @Override
    public int hashCode() {
        return id.hashCode();
    }

    @Override
    public String toString() {
        return kind() + " " + objectId() + (name() == null ? "" : " \"" + name() + "\"");
    }
}
