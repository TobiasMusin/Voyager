package io.github.tomusin.voyager.core.geometry;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.Objects;

import org.tinylog.Logger;

import io.github.tomusin.voyager.core.codec.CompressedVertexCoordinateArrayRecord;
import io.github.tomusin.voyager.core.codec.CompressedVertexNormalArrayRecord;
import io.github.tomusin.voyager.core.codec.DualVFMeshTopologyDecoder;
import io.github.tomusin.voyager.core.codec.TopologicallyCompressedRepDataRecord;
import io.github.tomusin.voyager.core.codec.TriStripSetShapeLODElementRecord;

/**
 * Handle on the geometry of one ShapeLOD element.
 *
 * <p>The compressed records stay as they were parsed; the expensive work (dequantizing the
 * coordinate and normal streams and rebuilding the dual VFMesh) happens at most once per tier
 * and its result is kept off-heap in an {@link Arena} owned by this handle. Every accessor on
 * the tree reads from that memoised result instead of decoding again.
 *
 * <p>Decoding is split in two stages so that a file with damaged topology streams still yields
 * its coordinates: reading positions and normals never touches the topology decoder, while the
 * index streams do. A stage that fails is not cached, so a retry re-attempts it and reports the
 * same error.
 *
 * <p>A handle can also be created {@link #ofEncoded(MeshView, Arena, String) from an already
 * decoded mesh}, which is how a format that stores plain vertex buffers (glTF) contributes
 * geometry to the same scene graph. Such a handle skips both decode stages: it reports no JT
 * {@link #representation()} and hands back the mesh it was given.
 */
public final class GeometryRef implements AutoCloseable {

    /** Tier index for geometry that no range LOD owns, i.e. a plain {@code Shape} segment. */
    public static final int TIER_NONE = -1;

    /** Null when the handle was built from an already decoded mesh rather than a JT element. */
    private final TriStripSetShapeLODElementRecord lodGeometry;
    private final Arena arena;
    /** True only for the single-argument constructor; an injected arena is closed by its owner. */
    private final boolean ownsArena;
    private final String segmentGuid;
    /**
     * LOD tier the file declared for the segment this mesh came from: 0 for a Shape LOD0 segment
     * up to 9 for Shape LOD9, or {@link #TIER_NONE} for an un-tiered Shape segment. A range LOD
     * lists its tiers finest-first, so this is what a consumer compares when it wants only the
     * finest tessellation.
     */
    private final int lodTier;

    // Stage 1: vertex attributes.
    private MemorySegment positions = GeometryCodec.NULL;
    private MemorySegment normals = GeometryCodec.NULL;
    private int vertexCount;
    private int positionComponentCount;
    private int normalCount;
    private boolean attributesDecoded;

    // Stage 2: index streams.
    private MemorySegment triangles = GeometryCodec.NULL;
    private MemorySegment corners = GeometryCodec.NULL;
    private MemorySegment cornerNormals = GeometryCodec.NULL;
    private boolean topologyDecoded;

    /**
     * The mesh handed to {@link #ofEncoded(MeshView, Arena, String)}, null for a handle that
     * decodes a JT element. Kept separately because an encoded mesh may declare a topology
     * other than triangles.
     */
    private MeshView encoded;

    public GeometryRef(TriStripSetShapeLODElementRecord lodGeometry) {
        this(lodGeometry, Arena.ofShared(), null, TIER_NONE, true);
    }

    /**
     * Creates a handle that allocates its decoded geometry in a caller-supplied arena. A caller
     * that loads many files can hand down one arena per file and release everything at once; the
     * arena is then <em>not</em> closed by {@link #close()}.
     */
    public GeometryRef(TriStripSetShapeLODElementRecord lodGeometry, Arena arena) {
        this(lodGeometry, arena, null, TIER_NONE, false);
    }

    /**
     * As {@link #GeometryRef(TriStripSetShapeLODElementRecord, Arena)} but also names the ShapeLOD
     * segment the element came from, which is the only stable identity a geometry handle has.
     */
    public GeometryRef(TriStripSetShapeLODElementRecord lodGeometry, Arena arena, String segmentGuid) {
        this(lodGeometry, arena, segmentGuid, TIER_NONE, false);
    }

    /**
     * As {@link #GeometryRef(TriStripSetShapeLODElementRecord, Arena, String)} and states which LOD
     * tier the file declared for the segment. The reader knows this from the segment's type ID, so
     * the snapshot passes it and every consumer can select a tier without consulting the table of
     * contents.
     */
    public GeometryRef(TriStripSetShapeLODElementRecord lodGeometry, Arena arena, String segmentGuid, int lodTier) {
        this(lodGeometry, arena, segmentGuid, lodTier, false);
    }

    private GeometryRef(TriStripSetShapeLODElementRecord lodGeometry, Arena arena, String segmentGuid,
                        int lodTier, boolean ownsArena) {
        this.lodGeometry = Objects.requireNonNull(lodGeometry, "lodGeometry");
        this.arena = Objects.requireNonNull(arena, "arena");
        this.segmentGuid = segmentGuid;
        this.lodTier = lodTier;
        this.ownsArena = ownsArena;
    }

    /**
     * Creates a handle around a mesh that is already decoded, for formats that store plain vertex
     * buffers instead of compressed streams. The mesh's segments must live in {@code arena} (or
     * outlive the handle); the handle never allocates and never decodes.
     *
     * @param mesh        decoded positions, normals and index streams
     * @param arena       arena owning the mesh's memory, not closed by {@link #close()}
     * @param segmentGuid identity for the mesh, may be null
     */
    public static GeometryRef ofEncoded(MeshView mesh, Arena arena, String segmentGuid) {
        Objects.requireNonNull(mesh, "mesh");
        Objects.requireNonNull(arena, "arena");
        GeometryRef ref = new GeometryRef(mesh, arena, segmentGuid);
        ref.positions = mesh.positions();
        ref.normals = mesh.normals();
        ref.triangles = mesh.triangles();
        ref.corners = mesh.corners();
        ref.cornerNormals = mesh.cornerNormals();
        ref.vertexCount = mesh.vertexCount();
        ref.positionComponentCount = mesh.positionComponentCount();
        ref.normalCount = mesh.normalCount();
        ref.attributesDecoded = true;
        ref.topologyDecoded = true;
        return ref;
    }

    private GeometryRef(MeshView encoded, Arena arena, String segmentGuid) {
        this.lodGeometry = null;
        this.arena = arena;
        this.segmentGuid = segmentGuid;
        this.lodTier = TIER_NONE;
        this.ownsArena = false;
        this.encoded = encoded;
    }

    /**
     * True when this handle wraps an already decoded mesh instead of a compressed JT element.
     * Such a handle has no {@link #representation()} and its index streams are always present.
     */
    public boolean isEncoded() {
        return encoded != null;
    }

    /** The compressed ShapeLOD element this handle decodes, null for an already decoded mesh. */
    public TriStripSetShapeLODElementRecord lodGeometry() {
        return lodGeometry;
    }

    /**
     * GUID of the ShapeLOD segment this geometry was read from, or {@code null} when unknown. JT
     * identifies nodes by object ID, so this segment GUID is the durable identity of a mesh.
     */
    public String guid() {
        return segmentGuid;
    }

    /**
     * The LOD tier the file declared for the segment this mesh came from: 0 for the finest
     * tessellation up to 9, or {@link #TIER_NONE} for a plain Shape segment that declares no tier.
     * A range LOD lists its tiers finest-first, so this is the value a consumer compares when it
     * wants only the finest tessellation of a span.
     */
    public int lodTier() {
        return lodTier;
    }

    /**
     * Number of LOD tiers reachable from this element. A topological ShapeLOD element carries a
     * single tier; coarser levels are separate ShapeLOD segments linked to their own tree nodes.
     */
    public int lodCount() {
        return 1;
    }

    /**
     * The fully decoded mesh: positions, authored normals and both index streams. Null when this
     * element carries no topological representation, which is a shape the format allows; a
     * representation that fails to decode is an error and is reported as one.
     */
    public MeshView mesh() {
        if (encoded != null) return encoded;
        if (representation() == null) return null;
        ensureTopology();
        return new MeshView(PrimitiveTopology.TRIANGLES, vertexCount, positionComponentCount,
                normalCount, positions, normals, triangles, corners, cornerNormals);
    }

    /** Decodes the mesh of tier {@code tier}. Only tier 0 exists for a ShapeLOD element. */
    public MeshView decode(int tier) {
        if (tier < 0 || tier >= lodCount()) {
            throw new IllegalArgumentException("LOD tier " + tier + " out of range for " + lodCount() + " tier(s)");
        }
        MeshView mesh = mesh();
        if (mesh == null) throw new IllegalArgumentException("Topological representation is missing");
        return mesh;
    }

    /** Number of vertices in the position stream. Decodes the coordinates if needed. */
    public synchronized int vertexCount() {
        ensureAttributes();
        return vertexCount;
    }

    /** Number of authored normals in the normal stream. Decodes the coordinates if needed. */
    public synchronized int normalCount() {
        ensureAttributes();
        return normalCount;
    }

    /**
     * Number of coordinate components actually stored per vertex. JT allows fewer than three;
     * consumers treat anything below three as "no usable positions".
     */
    public synchronized int positionComponentCount() {
        ensureAttributes();
        return positionComponentCount;
    }

    /**
     * Planar position stream, {@code [x..., y..., z...]}, or {@link MemorySegment#NULL} when the
     * element carries no coordinates.
     */
    public synchronized MemorySegment positions() {
        ensureAttributes();
        return positions;
    }

    /**
     * Planar authored-normal stream, or {@link MemorySegment#NULL} when the element carries no
     * normal array. The common case: most JT files store only positions.
     */
    public synchronized MemorySegment normals() {
        ensureAttributes();
        return normals;
    }

    /** Triangle vertex indices, or {@link MemorySegment#NULL} when the topology cannot be decoded. */
    public synchronized MemorySegment triangles() {
        ensureTopology();
        return triangles;
    }

    /** Corner vertex indices, or {@link MemorySegment#NULL} when the topology cannot be decoded. */
    public synchronized MemorySegment corners() {
        ensureTopology();
        return corners;
    }

    /**
     * Corner normal indices, parallel to {@link #corners()}; a negative entry means the corner
     * carries no authored normal.
     */
    public synchronized MemorySegment cornerNormals() {
        ensureTopology();
        return cornerNormals;
    }

    /** The raw corner index streams, for callers that want them on the heap. */
    public synchronized DualVFMeshTopologyDecoder.CornerIndices cornerIndices() {
        if (encoded == null) {
            ensureTopology();
        }
        return new DualVFMeshTopologyDecoder.CornerIndices(readInts(corners), readInts(cornerNormals));
    }

    /** The topological representation of this element, or null when it has none. */
    public TopologicallyCompressedRepDataRecord representation() {
        if (lodGeometry == null) return null;
        if (lodGeometry.vertexShapeLODDataRecord() == null) return null;
        if (lodGeometry.vertexShapeLODDataRecord().topoMeshTopologicallyCompressedLODDataRecord() == null) return null;
        return lodGeometry.vertexShapeLODDataRecord().topoMeshTopologicallyCompressedLODDataRecord()
                .topologicallyCompressedRepDataRecord();
    }

    private void ensureAttributes() {
        if (attributesDecoded) return;
        TopologicallyCompressedRepDataRecord rep = representation();
        CompressedVertexCoordinateArrayRecord coordArray = null;
        CompressedVertexNormalArrayRecord normalArray = null;
        if (rep != null && rep.topologicallyCompressedVertexRecords() != null) {
            coordArray = rep.topologicallyCompressedVertexRecords().compressedVertexCoordinateArray();
            normalArray = rep.topologicallyCompressedVertexRecords().compressedVertexNormalArray();
        }

        float[][] coords = coordArray != null ? coordArray.dequantize() : null;
        float[][] norms = normalArray != null ? normalArray.dequantize() : null;

        // The first component is authoritative for the vertex count: every consumer bounds its
        // reads by it, so a stream whose other components differ in length is padded or trimmed
        // to it rather than read out of bounds. The component count is kept separately because a
        // stream may carry fewer than three axes, and consumers treat that as "no positions".
        vertexCount = (coords != null && coords.length > 0 && coords[0] != null) ? coords[0].length : 0;
        positionComponentCount = coords == null ? 0 : coords.length;
        normalCount = (norms != null && norms.length > 0 && norms[0] != null) ? norms[0].length : 0;

        positions = vertexCount > 0 ? GeometryCodec.putPlanarFloats(arena, coords, vertexCount) : GeometryCodec.NULL;
        normals = normalCount > 0 ? GeometryCodec.putPlanarFloats(arena, norms, normalCount) : GeometryCodec.NULL;
        attributesDecoded = true;

        Logger.trace("Decoded vertex attributes of node geometry: {} vertices, {} authored normals",
                vertexCount, normalCount);
    }

    private void ensureTopology() {
        if (topologyDecoded) return;
        ensureAttributes();
        TopologicallyCompressedRepDataRecord rep = representation();
        if (rep == null) {
            throw new IllegalArgumentException("Topological representation is missing");
        }
        int[] triangleIndices = DualVFMeshTopologyDecoder.decodeTriangleIndices(rep, vertexCount);
        DualVFMeshTopologyDecoder.CornerIndices cornerIndices = DualVFMeshTopologyDecoder.decodeCornerIndices(rep);

        triangles = GeometryCodec.putInts(arena, triangleIndices);
        corners = GeometryCodec.putInts(arena, cornerIndices.vertexIndices());
        cornerNormals = GeometryCodec.putInts(arena, cornerIndices.normalIndices());
        topologyDecoded = true;

        Logger.trace("Decoded topology of node geometry: {} vertices, {} triangles, {} corners",
                vertexCount, triangleIndices.length / 3, cornerIndices.vertexIndices().length);
    }

    private static int[] readInts(MemorySegment segment) {
        if (segment == GeometryCodec.NULL) return new int[0];
        return segment.toArray(GeometryCodec.JAVA_INT);
    }

    /** Releases the off-heap memory holding the decoded mesh. */
    @Override
    public void close() {
        positions = GeometryCodec.NULL;
        normals = GeometryCodec.NULL;
        triangles = GeometryCodec.NULL;
        corners = GeometryCodec.NULL;
        cornerNormals = GeometryCodec.NULL;
        vertexCount = 0;
        positionComponentCount = 0;
        normalCount = 0;
        attributesDecoded = false;
        topologyDecoded = false;
        encoded = null;
        if (ownsArena) {
            arena.close();
        }
    }
}
