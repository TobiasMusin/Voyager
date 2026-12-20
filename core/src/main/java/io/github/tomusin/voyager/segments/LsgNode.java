package io.github.tomusin.voyager.segments;

import java.lang.foreign.Arena;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.core.Matrix4x4f;
import io.github.tomusin.voyager.core.NodeMaterial;
import io.github.tomusin.voyager.core.NodeShading;
import io.github.tomusin.voyager.core.codec.TriStripSetShapeLODElementRecord;
import io.github.tomusin.voyager.core.geometry.GeometryRef;

/**
 * One logical node of a logical scene segment, as the parser read it.
 *
 * <p>This is parse state, not a public model. The LSG segment decodes its elements in parallel
 * phases that link the hierarchy afterwards, so the nodes have to be mutable while the segment is
 * being read. {@link io.github.tomusin.voyager.core.JtFile} copies everything they hold into the
 * snapshot's flat tables, and every consumer afterwards works on
 * {@link io.github.tomusin.voyager.core.NodeHandle} instead. The package is not exported, so this
 * class never reaches a caller.
 *
 * <p>It keeps the memoising {@link GeometryRef} that the shape link produced. {@code JtFile} asks
 * the node for that handle rather than building its own, so a segment decodes once and its streams
 * live in the snapshot's single arena.
 */
public final class LsgNode {
    public int objectID;
    public String nodeType;
    public String nodeName;
    public final List<LsgNode> children = new ArrayList<>();
    public final Map<String, String> attributes = new HashMap<>();

    /**
     * GUIDs of late-loaded property atoms referenced by this node (from the property
     * table). Mirrors FerroJT's {@code NodeBase::late_loads}: a shape node's
     * JT_LLPROP_SHAPEIMPL late-load points at the ShapeLOD segment holding its geometry.
     */
    public final Set<String> lateLoadGuids = new HashSet<>();

    /** The deserialized element backing this node (may be null for property atoms etc.) */
    private BufferDeserializable element;

    /**
     * Local transform from a {@code GEOMETRIC_TRANSFORM_ATTRIBUTE_ELEMENT} attached to this node,
     * filled by the LSG parser while it resolves attribute atoms. The snapshot copies it into its
     * own table, which is the source of truth; this holder only exists to carry the value from the
     * parser to {@code JtFile.toSnapshot}.
     */
    private Matrix4x4f localTransform;

    /**
     * Diffuse colour and alpha from a {@code MATERIAL_ATTRIBUTE_ELEMENT} attached to this node,
     * filled by the LSG parser while it resolves attribute atoms. Like {@link #localTransform}, this
     * only carries the value from the parser to {@code JtFile.toSnapshot}, which stores it in its own
     * table.
     */
    private NodeMaterial material;

    /**
     * Ambient, specular and emission colours and shininess from the same
     * {@code MATERIAL_ATTRIBUTE_ELEMENT} as {@link #material}, filled by the LSG parser in the same
     * pass. Kept apart from the colour because a host that repaints a node says nothing about how
     * its surface reflects; the snapshot stores the two in separate tables for the same reason.
     */
    private NodeShading shading;

    /**
     * Object ID of the logical element this instance node references, or 0 when this node is not an
     * instance. The reference is not a graph edge: the same shape may be instanced many times and
     * the snapshot's parent/child tables allow a node only one parent.
     */
    private int instanceTarget;

    /**
     * The node flags from this node's base node data, verbatim as the file stored them. Only bit 0
     * is defined (the ignore flag), but the whole word is kept so a writer can put it back
     * unchanged. Filled by the LSG parser; the snapshot copies it into its own table.
     */
    private long nodeFlags;

    /** Geometry from the ShapeLOD0 segment linked to this node (set by JtReader) */
    private TriStripSetShapeLODElementRecord lodGeometry;

    /**
     * Memoising handle for this node's geometry. Decoding each stream once and keeping it
     * off-heap is what stops every consumer from re-running the dequantizers and the
     * dual-mesh topology solver.
     */
    private GeometryRef geometryRef;

    public LsgNode(int objectID, String nodeType) {
        this.objectID = objectID;
        this.nodeType = nodeType;
    }

    public LsgNode(int objectID, String nodeType, String nodeName) {
        this.objectID = objectID;
        this.nodeType = nodeType;
        this.nodeName = nodeName;
    }

    public void addChild(LsgNode child) {
        children.add(child);
    }

    public void addAttribute(String key, String value) {
        attributes.put(key, value);
    }

    public void setElement(BufferDeserializable element) {
        this.element = element;
    }

    public BufferDeserializable getElement() {
        return element;
    }

    public void setLocalTransform(Matrix4x4f transform) {
        this.localTransform = transform;
    }

    /** The transform from this node's geometric transform attribute, or null when it has none. */
    public Matrix4x4f getLocalTransform() {
        return localTransform;
    }

    public void setMaterial(NodeMaterial material) {
        this.material = material;
    }

    /** The colour from this node's material attribute, or null when it has none. */
    public NodeMaterial getMaterial() {
        return material;
    }

    public void setShading(NodeShading shading) {
        this.shading = shading;
    }

    /** The reflection factors from this node's material attribute, or null when it has none. */
    public NodeShading getShading() {
        return shading;
    }

    public void setInstanceTarget(int objectID) {
        this.instanceTarget = objectID;
    }

    /** Object ID of the element this instance node references, or 0 when it is not an instance. */
    public int getInstanceTarget() {
        return instanceTarget;
    }

    public void setNodeFlags(long nodeFlags) {
        this.nodeFlags = nodeFlags;
    }

    /** Node flags as the file stored them; 0 when the element carried no base node data. */
    public long getNodeFlags() {
        return nodeFlags;
    }

    public void setLodGeometry(TriStripSetShapeLODElementRecord lodGeometry) {
        this.lodGeometry = lodGeometry;
        this.geometryRef = null;
    }

    public TriStripSetShapeLODElementRecord getLodGeometry() {
        return lodGeometry;
    }

    /** True when a ShapeLOD segment was linked to this node, so it carries geometry. */
    public boolean hasGeometry() {
        return lodGeometry != null;
    }

    /**
     * Returns the memoising geometry handle for this node, or null when the node carries no
     * ShapeLOD geometry. The handle decodes each stream at most once and owns the off-heap
     * arena holding the result.
     */
    public GeometryRef geometry(TriStripSetShapeLODElementRecord lod, Arena arena, String segmentGuid,
            int lodTier) {
        if (lod == null) {
            return null;
        }
        if (geometryRef == null) {
            geometryRef = arena == null
                    ? new GeometryRef(lod)
                    : new GeometryRef(lod, arena, segmentGuid, lodTier);
        }
        return geometryRef;
    }
}
