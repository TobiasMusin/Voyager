package io.github.tomusin.voyager.core.model;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.core.Matrix4x4f;
import io.github.tomusin.voyager.core.codec.CompressedVertexCoordinateArrayRecord;
import io.github.tomusin.voyager.core.codec.DualVFMeshTopologyDecoder;
import io.github.tomusin.voyager.core.codec.TopologicallyCompressedRepDataRecord;
import io.github.tomusin.voyager.core.codec.TriStripSetShapeLODElementRecord;
import io.github.tomusin.voyager.core.geometry.GeometryCodec;
import io.github.tomusin.voyager.core.geometry.GeometryRef;
import io.github.tomusin.voyager.core.geometry.MeshView;

/**
 * Mutable scene-graph node produced by the legacy reader.
 *
 * <p>Superseded by {@link io.github.tomusin.voyager.core.NodeHandle}, the immutable view over the
 * snapshot tables that {@link io.github.tomusin.voyager.core.JtFile} builds. {@code TreeNode} stays
 * as the adapter the viewer and the glTF writer still walk, and it keeps the geometry accessors
 * ({@link #mesh()}, {@link #hasGeometry()}) under the same names as the handle API, so callers can
 * switch types without rewriting their traversal. New code should read a file with
 * {@link io.github.tomusin.voyager.core.JtFile#open} instead of driving this class.
 */
@Deprecated(forRemoval = true)
public class TreeNode {
    public int objectID;
    public String nodeType;
    public List<TreeNode> children = new ArrayList<>();
    /** Reverse edge maintained by {@link #addChild(TreeNode)}; null for a root node. */
    private TreeNode parent;
    public Map<String, String> attributes = new HashMap<>();
    public String nodeName;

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

    public TreeNode(int objectID, String type) {
        this.objectID = objectID;
        this.nodeType = type;
    }
    
    public TreeNode(int objectID, String type, String nodeName) {
        this.objectID = objectID;
        this.nodeType = type;
        this.nodeName = nodeName;
    }

    /**
     * Links {@code child} below this node and records the parent edge, so the viewer can walk the
     * tree in both directions without searching the graph.
     */
    public void addChild(TreeNode child) {
        children.add(child);
        child.parent = this;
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

    /**
     * Returns the memoising geometry handle for this node, or null when the node carries no
     * ShapeLOD geometry. The handle decodes each stream at most once and owns the off-heap
     * arena holding the result.
     */
    public GeometryRef geometry() {
        return geometry(lodGeometry, null, null);
    }

    /**
     * Variant used by the snapshot, which already knows the owning arena and the segment the
     * geometry came from. The node never allocates an arena of its own in that case, so closing
     * the snapshot frees the geometry exactly once. Not for consumers: use {@link #geometry()}.
     */
    public GeometryRef geometry(TriStripSetShapeLODElementRecord lod, Arena arena, String segmentGuid) {
        return geometry(lod, arena, segmentGuid, GeometryRef.TIER_NONE);
    }

    /**
     * Variant that also states the LOD tier the file declared for the segment, which the snapshot
     * knows from the segment's type ID. Not for consumers: use {@link #geometry()}.
     */
    public GeometryRef geometry(TriStripSetShapeLODElementRecord lod, Arena arena, String segmentGuid, int lodTier) {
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

    /**
     * Returns this node's decoded mesh, or null when the node has no topological
     * representation. Positions, normals and indices live off-heap; see {@link MeshView}.
     */
    public MeshView mesh() {
        GeometryRef ref = geometry();
        return ref == null || ref.representation() == null ? null : ref.mesh();
    }

    /**
     * Returns the dequantized vertex coordinates if this node has geometry.
     * Result is float[numComponents][numVertices] (typically [3][N] for X,Y,Z).
     * Returns an empty array when no geometry is available.
     */
    public float[][] getVertexCoordinates() {
        GeometryRef ref = geometry();
        return ref == null ? new float[0][0]
                : GeometryCodec.toPlanarArrays(ref.positions(), ref.positionComponentCount(), ref.vertexCount());
    }

    /**
     * Returns the compressed vertex coordinate array record if geometry is available.
     */
    public CompressedVertexCoordinateArrayRecord getCompressedVertexCoordinateArray() {
        TopologicallyCompressedRepDataRecord rep = getTopologicalRepresentation();
        if (rep == null || rep.topologicallyCompressedVertexRecords() == null) {
            return null;
        }
        return rep.topologicallyCompressedVertexRecords().compressedVertexCoordinateArray();
    }

    /** Returns triangle indices reconstructed from this node's topological ShapeLOD data. */
    public int[] getTriangleIndices() {
        GeometryRef ref = geometry();
        if (ref == null || ref.representation() == null) {
            return new int[0];
        }
        MemorySegment triangles = ref.triangles();
        if (triangles == GeometryCodec.NULL) {
            return new int[0];
        }
        return triangles.toArray(GeometryCodec.JAVA_INT);
    }

    /**
     * Returns the authored per-vertex normals dequantized from the normal array record.
     * Result is float[3][numVertices] in unit length (X,Y,Z). Returns an empty array when
     * the segment carries no normal array, which is the common case for JT files that
     * store only the base LOD.
     */
    public float[][] getVertexNormals() {
        GeometryRef ref = geometry();
        return ref == null ? new float[0][0]
                : GeometryCodec.toPlanarArrays(ref.normals(), 3, ref.normalCount());
    }

    /**
     * Returns the dual-mesh corner list: one entry per (vertex, incident face) slot, in
     * the order the topological decoder resolved them. {@code normalIndices} carries the
     * authored normal index for each corner, or -1 when the file left that slot unset.
     */
    public DualVFMeshTopologyDecoder.CornerIndices getCornerIndices() {
        GeometryRef ref = geometry();
        return ref == null || ref.representation() == null ? null : ref.cornerIndices();
    }

    private TopologicallyCompressedRepDataRecord getTopologicalRepresentation() {
        GeometryRef ref = geometry();
        return ref == null ? null : ref.representation();
    }

    /**
     * Returns true if this node has geometry data attached.
     */
    public boolean hasGeometry() {
        return lodGeometry != null;
    }

    /**
     * Recursively collects all tree nodes that have geometry.
     */
    public List<TreeNode> findNodesWithGeometry() {
        List<TreeNode> result = new ArrayList<>();
        collectGeometryNodes(result);
        return result;
    }

    private void collectGeometryNodes(List<TreeNode> result) {
        if (hasGeometry()) {
            result.add(this);
        }
        for (TreeNode child : children) {
            child.collectGeometryNodes(result);
        }
    }
}