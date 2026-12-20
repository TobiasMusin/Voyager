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
     * Node visibility as declared by the file: false when this node, or any node above it, carried
     * the ignore flag in its node flags. Renderer-side visibility (a user hiding something) is a
     * separate concern and lives in {@code core.hub.SceneSession}.
     */
    public boolean visible() {
        return !snapshot.ignored[id.index()];
    }

    /**
     * Transform relative to the parent, as the file stored it. JT keeps it in a geometric transform
     * attribute attached to the node; a node without one is identity.
     */
    public Matrix4x4f localTransform() {
        if (!snapshot.hasTransform[id.index()]) {
            return Matrix4x4f.IDENTITY;
        }
        return Matrix4x4f.fromStorage(snapshot.transforms, id.index() * 16);
    }

    /**
     * Transform from the space of the file's root: the product of this node's transform with its
     * parent's world transform. Composed once when the snapshot freezes, so a renderer can place a
     * node without walking the graph.
     */
    public Matrix4x4f worldTransform() {
        return Matrix4x4f.fromStorage(snapshot.worldTransforms, id.index() * 16);
    }

    /**
     * The diffuse colour and alpha this node's own material attribute carried, or null when the node
     * has none of its own. JT attaches a material to the node rather than to the shape it instances,
     * so a part reached through an instance usually colours itself from above; resolving that is a
     * display question and lives in {@code core.hub.RenderScene}.
     */
    public NodeMaterial material() {
        if (!snapshot.hasMaterial[id.index()]) {
            return null;
        }
        int slot = id.index() * 4;
        return new NodeMaterial(snapshot.materials[slot], snapshot.materials[slot + 1],
                snapshot.materials[slot + 2], snapshot.materials[slot + 3]);
    }

    /**
     * The ambient, specular and emission colours and shininess this node's own material attribute
     * carried, or null when the node has none of its own. The same attribute fills
     * {@link #material()}, so a node with a colour of its own normally has shading too; the two stay
     * separate because repainting a node says nothing about how its surface reflects light.
     */
    public NodeShading shading() {
        if (!snapshot.hasShading[id.index()]) {
            return null;
        }
        int slot = id.index() * 10;
        return new NodeShading(snapshot.shadings[slot], snapshot.shadings[slot + 1],
                snapshot.shadings[slot + 2], snapshot.shadings[slot + 3],
                snapshot.shadings[slot + 4], snapshot.shadings[slot + 5],
                snapshot.shadings[slot + 6], snapshot.shadings[slot + 7],
                snapshot.shadings[slot + 8], snapshot.shadings[slot + 9]);
    }

    /**
     * The logical element this instance node points at, or null when the node is not an instance.
     * JT stores an instance as a graph node holding only a reference, so the same shape can appear
     * at several places in the tree, each with its own transform. The reference is not a child edge:
     * the target keeps its own parent, and the instance contributes nothing to the target's subtree.
     */
    public NodeHandle instanceTarget() {
        int target = snapshot.instanceTargets[id.index()];
        return target == 0 ? null : snapshot.byObjectId(target);
    }

    /** True when this node is an instance referencing another logical element. */
    public boolean isInstance() {
        return snapshot.instanceTargets[id.index()] != 0;
    }

    /**
     * Axis-aligned box of this node in the space of its parent. A node has a box when its own
     * element carried one in the file or when anything below it did; container nodes get the union
     * of their descendants. The boxes the file stores are already expressed in the space of their
     * owning node, so the union is exact for the files Voyager reads today.
     *
     * @return the box, or {@link BoundingBox#EMPTY} when the file carries no bounds for this node
     *         or below it
     */
    public BoundingBox bounds() {
        int slot = id.index() * 6;
        if (!snapshot.hasBounds[id.index()]) {
            return BoundingBox.EMPTY;
        }
        float[] table = snapshot.bounds;
        return new BoundingBox(table[slot], table[slot + 1], table[slot + 2],
                table[slot + 3], table[slot + 4], table[slot + 5]);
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

    /** Decoded mesh, or null when the node carries no geometry. */
    public MeshView mesh() {
        GeometryRef ref = geometry();
        return ref == null ? null : ref.mesh();
    }

    /**
     * Which level of detail this node's tessellation came from. The tier is the shape segment the
     * geometry was read out of: {@code 0} is the finest tessellation, higher numbers are the
     * coarser ones a {@code RangeLOD} span offers, and {@link GeometryRef#TIER_NONE} marks the
     * tessellations a file stores without a tier at all.
     *
     * @return the tier, or {@link GeometryRef#TIER_NONE} when the node carries no geometry
     */
    public int lodTier() {
        GeometryRef ref = geometry();
        return ref == null ? GeometryRef.TIER_NONE : ref.lodTier();
    }

    /**
     * The level-of-detail span declared by this node, when it is a {@code RangeLOD} node: the
     * range limits the file stores, one per coarser tier. A caller picks the tier for a measure
     * with {@link LodSelector.LodSpan#tierFor(float)}.
     *
     * @return the span, or null when this node does not declare one
     */
    public LodSelector.LodSpan lodSpan() {
        return snapshot.lodSpans[id.index()];
    }

    /** Attributes resolved onto this node (property table plus attribute atoms). */
    public Attributes attributes() {
        return snapshot.attributes[id.index()];
    }

    /** Metadata attached to this node; see {@link MetadataStore#properties(NodeId)}. */
    public List<MetadataStore.Property> properties() {
        return snapshot.metadata().properties(id);
    }

    /**
     * PMI segments owned by this node. The bytes stay in the file: pass a returned segment to
     * {@link JtSnapshot#rawSegment(SegmentInfo)} to read the annotations.
     */
    public List<SegmentInfo> pmiSegments() {
        return snapshot.pmi().segments(id);
    }

    /** Children in file order. */
    public List<NodeHandle> children() {
        return snapshot.children(id);
    }

    /** Parent, or null for a root. */
    public NodeHandle parent() {
        return snapshot.parent(id);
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
