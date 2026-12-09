package io.github.tomusin.voyager.datastructures;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.tomusin.voyager.core.codec.CompressedVertexCoordinateArrayRecord;
import io.github.tomusin.voyager.core.codec.CompressedVertexNormalArrayRecord;
import io.github.tomusin.voyager.core.codec.DualVFMeshTopologyDecoder;
import io.github.tomusin.voyager.core.codec.TopologicallyCompressedRepDataRecord;
import io.github.tomusin.voyager.core.codec.VertexShapeLODDataRecord;
import io.github.tomusin.voyager.core.codec.TriStripSetShapeLODElementRecord;

public class TreeNode {
    public int objectID;
    public String nodeType;
    public List<TreeNode> children = new ArrayList<>();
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

    public TreeNode(int objectID, String type) {
        this.objectID = objectID;
        this.nodeType = type;
    }
    
    public TreeNode(int objectID, String type, String nodeName) {
        this.objectID = objectID;
        this.nodeType = type;
        this.nodeName = nodeName;
    }

    public void addChild(TreeNode child) {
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

    public void setLodGeometry(TriStripSetShapeLODElementRecord lodGeometry) {
        this.lodGeometry = lodGeometry;
    }

    public TriStripSetShapeLODElementRecord getLodGeometry() {
        return lodGeometry;
    }

    /**
     * Returns the dequantized vertex coordinates if this node has geometry.
     * Result is float[numComponents][numVertices] (typically [3][N] for X,Y,Z).
     * Returns null if no geometry is available.
     */
    public float[][] getVertexCoordinates() {
        CompressedVertexCoordinateArrayRecord coordArray = getCompressedVertexCoordinateArray();
        return coordArray != null ? coordArray.dequantize() : null;
    }

    /**
     * Returns the compressed vertex coordinate array record if geometry is available.
     */
    public CompressedVertexCoordinateArrayRecord getCompressedVertexCoordinateArray() {
        if (lodGeometry != null) {
            VertexShapeLODDataRecord lod = lodGeometry.vertexShapeLODDataRecord();
            if (lod.topoMeshTopologicallyCompressedLODDataRecord() != null) {
                TopologicallyCompressedRepDataRecord rep = lod.topoMeshTopologicallyCompressedLODDataRecord()
                        .topologicallyCompressedRepDataRecord();
                if (rep != null && rep.topologicallyCompressedVertexRecords() != null) {
                    return rep.topologicallyCompressedVertexRecords().compressedVertexCoordinateArray();
                }
            }
        }
        return null;
    }

    /** Returns triangle indices reconstructed from this node's topological ShapeLOD data. */
    public int[] getTriangleIndices() {
        float[][] coordinates = getVertexCoordinates();
        if (coordinates == null || coordinates.length < 3) return null;
        TopologicallyCompressedRepDataRecord representation = getTopologicalRepresentation();
        return representation == null ? null : DualVFMeshTopologyDecoder.decodeTriangleIndices(representation, coordinates[0].length);
    }

    /**
     * Returns the authored per-vertex normals dequantized from the normal array record.
     * Result is float[3][numVertices] in unit length (X,Y,Z). Returns null when the
     * segment carries no normal array, which is the common case for JT files that
     * store only the base LOD.
     */
    public float[][] getVertexNormals() {
        TopologicallyCompressedRepDataRecord rep = getTopologicalRepresentation();
        if (rep == null || rep.topologicallyCompressedVertexRecords() == null) return null;
        CompressedVertexNormalArrayRecord normalArray = rep.topologicallyCompressedVertexRecords()
                .compressedVertexNormalArray();
        return normalArray != null ? normalArray.dequantize() : null;
    }

    /**
     * Returns the dual-mesh corner list: one entry per (vertex, incident face) slot, in
     * the order the topological decoder resolved them. {@code normalIndices} carries the
     * authored normal index for each corner, or -1 when the file left that slot unset.
     */
    public DualVFMeshTopologyDecoder.CornerIndices getCornerIndices() {
        TopologicallyCompressedRepDataRecord representation = getTopologicalRepresentation();
        return representation == null ? null : DualVFMeshTopologyDecoder.decodeCornerIndices(representation);
    }

    private TopologicallyCompressedRepDataRecord getTopologicalRepresentation() {
        if (lodGeometry == null) return null;
        VertexShapeLODDataRecord lod = lodGeometry.vertexShapeLODDataRecord();
        if (lod.topoMeshTopologicallyCompressedLODDataRecord() == null) return null;
        return lod.topoMeshTopologicallyCompressedLODDataRecord().topologicallyCompressedRepDataRecord();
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