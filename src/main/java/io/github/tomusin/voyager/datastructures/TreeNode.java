package io.github.tomusin.voyager.datastructures;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.tomusin.voyager.core.Attributes;
import io.github.tomusin.voyager.core.BoundingBox;
import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.Matrix4x4f;
import io.github.tomusin.voyager.core.NodeHandle;
import io.github.tomusin.voyager.core.NodeId;
import io.github.tomusin.voyager.core.NodeKind;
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
 * <p>Superseded by {@link NodeHandle}, the immutable view over the snapshot tables that
 * {@link JtFile} builds. {@code TreeNode} stays as the adapter the viewer and the glTF writer
 * still walk, and it keeps the same vocabulary as {@link NodeHandle} ({@link #kind()},
 * {@link #attributeView()}, {@link #mesh()}), so callers can switch types without rewriting
 * their traversal. New code should read a file with {@link JtFile#open} instead of driving this
 * class.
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

    /** Geometry from the ShapeLOD0 segment linked to this node (set by JTReader) */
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
     * Links {@code child} below this node and records the parent edge. The edge is kept so the
     * Core accessors ({@link #parentNode()}, {@link #pathNodes()}) don't have to search the graph.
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
        if (lod == null) {
            return null;
        }
        if (geometryRef == null) {
            geometryRef = arena == null
                    ? new GeometryRef(lod)
                    : new GeometryRef(lod, arena, segmentGuid);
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

    // ---------------------------------------------------------------------------
    // Core adapter
    //
    // These accessors mirror {@link NodeHandle} so that code migrating to the snapshot API can
    // switch types without switching vocabulary. A node read through {@code JtFile} delegates to
    // the snapshot's tables; a node built by the legacy reader answers from its own mutable
    // fields, which is why the derived values are computed per call rather than stored.
    // ---------------------------------------------------------------------------

    /** Snapshot owning this node, set only when it was built through the Core API. */
    JtSnapshot snapshot;
    int snapshotIndex = -1;

    /**
     * Links this node to the snapshot that owns it, so {@link #handle()} and {@link #snapshot()}
     * work on the legacy object too. Called while a snapshot is constructed; not for consumers.
     */
    public void attachToSnapshot(JtSnapshot owningSnapshot, int index) {
        this.snapshot = owningSnapshot;
        this.snapshotIndex = index;
    }

    /** Object id of this node in the JT file. */
    public int objectId() {
        return objectID;
    }

    /** What role this node plays in the scene graph. */
    public NodeKind kind() {
        return NodeKind.fromElementTypeName(nodeType);
    }

    /** Attributes as an immutable map, matching {@link NodeHandle#attributes()}. */
    public Attributes attributeView() {
        return Attributes.of(attributes);
    }

    /**
     * Local transform. JT stores transforms in segments the reader has not parsed into the graph
     * yet, so this is the identity until that lands; it never fabricates a value.
     */
    public Matrix4x4f localTransform() {
        return Matrix4x4f.IDENTITY;
    }

    /**
     * Node bounds. JT keeps these in the optional bounding-box segments, which are not part of
     * the graph tables yet, so this is empty rather than a guess from the vertex data.
     */
    public BoundingBox bounds() {
        return BoundingBox.EMPTY;
    }

    /** JT has no per-node visibility flag in the parsed LSG elements, so every node is visible. */
    public boolean visible() {
        return true;
    }

    /** Children in the order the scene graph declared them. */
    public List<TreeNode> childNodes() {
        return List.copyOf(children);
    }

    /** The parent node, or null for a root. Maintained by {@link #addChild(TreeNode)}. */
    public TreeNode parentNode() {
        return parent;
    }

    /** Ancestors from the root down to this node's parent, then this node. */
    public List<TreeNode> pathNodes() {
        List<TreeNode> reversed = new ArrayList<>();
        TreeNode current = this;
        Set<TreeNode> seen = new HashSet<>();
        while (current != null && seen.add(current)) {
            reversed.add(current);
            current = current.parent;
        }
        Collections.reverse(reversed);
        return reversed;
    }

    /** True when {@code other} is this node or appears below it. */
    public boolean isDescendantOf(TreeNode other) {
        if (other == null) {
            return false;
        }
        Deque<TreeNode> frontier = new ArrayDeque<>(other.children);
        Set<TreeNode> seen = new HashSet<>();
        while (!frontier.isEmpty()) {
            TreeNode node = frontier.poll();
            if (node == this) {
                return true;
            }
            if (seen.add(node)) {
                frontier.addAll(node.children);
            }
        }
        return false;
    }

    /**
     * The snapshot this node belongs to, or null when it came from the legacy reader. Use it to
     * reach the TOC, raw segments, metadata and the other nodes' handles.
     */
    public JtSnapshot snapshot() {
        return snapshot;
    }

    /** This node's id within {@link #snapshot()}, or -1 when it is not part of a snapshot. */
    public int snapshotIndex() {
        return snapshotIndex;
    }

    /**
     * This node as a {@link NodeHandle}. Only snapshot-backed nodes can be viewed that way: the
     * handle is immutable, and a legacy node is still being mutated by the reader.
     */
    public NodeHandle handle() {
        if (snapshot == null || snapshotIndex < 0) {
            throw new IllegalStateException("This node was not read through JtFile; "
                    + "use JtFile.open(path) to get handles");
        }
        return snapshot.node(new NodeId(snapshotIndex));
    }
}