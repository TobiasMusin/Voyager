package io.github.tomusin.voyager.core;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import io.github.tomusin.voyager.core.geometry.GeometryRef;
import io.github.tomusin.voyager.fileRecords.FileHeaderRecord;
import io.github.tomusin.voyager.pmi.PmiManagerContent;
import io.github.tomusin.voyager.segments.DataSegmentType;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.SegmentCompression;

/**
 * An immutable, fully decoded snapshot of one JT file.
 * <p>
 * The snapshot owns everything the scene needs: the graph (as integer tables), the node names and
 * attributes, the metadata, the segment table, and the off-heap storage for every tessellation
 * decoded from it. It is built once by {@link JtFile#open} and never changes afterwards, so it can
 * be read from any number of threads without synchronisation.
 * <p>
 * The graph is stored as plain {@code int} arrays indexed by {@link NodeId} — parent, first child
 * and child count per node, with each node's children contiguous in ID order. Traversal is a tight
 * integer loop with no object graph and no pointer chasing; {@link NodeHandle} is a thin view over
 * those tables.
 * <p>
 * Decoded geometry is allocated in a single shared {@link Arena} owned by the snapshot. Closing the
 * snapshot releases the graph's native memory, the raw file mapping and every decoded mesh at once,
 * which is why the snapshot is {@link AutoCloseable} and why there are no finalizers.
 */
public final class JtSnapshot implements AutoCloseable {

    private final Path path;
    private final FileHeaderRecord fileHeader;
    private final JtReadOptions options;

    // Graph tables, indexed by NodeId.index(). Children of a node occupy a contiguous
    // run of IDs, so a node needs only (firstChild, childCount).
    final int[] parents;
    final int[] firstChild;
    final int[] childCount;
    /** All child IDs, laid out so node {@code i}'s children are {@code childSlots[firstChild[i] .. firstChild[i]+childCount[i])}. */
    final int[] childSlots;
    final int[] objectIdByIndex;
    final NodeKind[] kinds;
    final String[] names;
    final String[] nodeTypes;
    final String[] typeGuids;
    final Attributes[] attributes;
    final GeometryRef[] geometryRefs;
    /**
     * Axis-aligned box per node, six floats (minX, minY, minZ, maxX, maxY, maxZ) at
     * {@code index * 6}. A node has a box when its own element carried one in the file or when any
     * descendant did; {@link #hasBounds} says which.
     */
    final float[] bounds;
    final boolean[] hasBounds;
    /**
     * Local transform per node, sixteen column-major floats at {@code index * 16}, as the file
     * stored it. {@link #hasTransform} says whether the node carried one; a row without one is
     * identity.
     */
    final float[] transforms;
    final boolean[] hasTransform;
    /**
     * Transform from the file's root space, sixteen column-major floats at {@code index * 16}.
     * Composed once at freeze time, so a renderer places a node with a single matrix upload.
     */
    final float[] worldTransforms;
    /**
     * Diffuse colour and alpha per node, four floats (r, g, b, a) at {@code index * 4}, from the
     * material attribute the file attached to that node. {@link #hasMaterial} says which nodes carry
     * one of their own; the rest take their colour from an ancestor, which is a display question and
     * so is resolved in {@code core.hub} rather than here.
     */
    final float[] materials;
    final boolean[] hasMaterial;
    /**
     * Reflection factors per node, ten floats (ambient r/g/b, specular r/g/b, emission r/g/b,
     * shininess) at {@code index * 10}, from the same material attribute as {@link #materials}.
     * {@link #hasShading} says which nodes carry their own. Like the colour, inheritance down the
     * tree is a display question resolved in {@code core.hub}, not here.
     */
    final float[] shadings;
    final boolean[] hasShading;
    /**
     * Object ID of the logical element each instance node references, 0 when the node is not an
     * instance. The reference is deliberately not a child edge: one shape can be instanced many
     * times while the parent/child tables give every node exactly one parent.
     */
    final int[] instanceTargets;
    /**
     * Nodes the file marked as ignored, bit 0 of their node flags, already propagated down the
     * graph: a node is true here when it or any ancestor carried the ignore flag. A node absent
     * from the graph (an unlinked property atom) is reported as visible.
     */
    final boolean[] ignored;
    /**
     * Level-of-detail span per node, set only on the nodes whose own element was a {@code RangeLOD}.
     * The span carries the range limits the file declared for the coarser tiers, which is what lets
     * a caller pick a tier by measure instead of by tree position.
     */
    final LodSelector.LodSpan[] lodSpans;

    private final int[] roots;
    private final Map<Integer, NodeId> byObjectId;
    private final int nodeCount;

    private final List<SegmentInfo> segments;
    private final Map<String, SegmentInfo> segmentByGuid;
    private final Map<String, Integer> nodeBySegmentGuid;
    private final MetadataStore metadata;
    private final PmiStore pmi;
    private final List<Diagnostic> diagnostics;

    /** Backing store for every decoded mesh in this snapshot. */
    final Arena arena;

    /**
     * True when {@link #segments} came from a real JT table of contents. A snapshot built from
     * another format has no JT bytes behind {@link #path()}, so raw segment access is refused
     * instead of trying to re-map a file that is not a JT file.
     */
    private final boolean jtBacked;

    private MemorySegment fileMapping;
    private boolean closed;
    private List<PmiManagerContent> pmiContent;

    JtSnapshot(Path path, FileHeaderRecord fileHeader, JtReadOptions options, SnapshotBuilder builder,
               boolean jtBacked,
               int[] parents, int[] firstChild, int[] childCount, int[] childSlots, int[] objectIdByIndex,
               NodeKind[] kinds, String[] names, String[] nodeTypes, String[] typeGuids,
               Attributes[] attributes, GeometryRef[] geometryRefs,
               float[] bounds, boolean[] hasBounds,
               float[] transforms, boolean[] hasTransform, float[] worldTransforms,
               float[] materials, boolean[] hasMaterial,
               float[] shadings, boolean[] hasShading,
               int[] instanceTargets, boolean[] ignored, LodSelector.LodSpan[] lodSpans, int[] roots) {
        this.path = path;
        this.fileHeader = fileHeader;
        this.options = options;
        this.jtBacked = jtBacked;
        this.nodeCount = builder.size();
        this.parents = parents;
        this.firstChild = firstChild;
        this.childCount = childCount;
        this.childSlots = childSlots;
        this.objectIdByIndex = objectIdByIndex;
        this.kinds = kinds;
        this.names = names;
        this.nodeTypes = nodeTypes;
        this.typeGuids = typeGuids;
        this.attributes = attributes;
        this.geometryRefs = geometryRefs;
        this.bounds = bounds;
        this.hasBounds = hasBounds;
        this.transforms = transforms;
        this.hasTransform = hasTransform;
        this.worldTransforms = worldTransforms;
        this.materials = materials;
        this.hasMaterial = hasMaterial;
        this.shadings = shadings;
        this.hasShading = hasShading;
        this.instanceTargets = instanceTargets;
        this.ignored = ignored;
        this.lodSpans = lodSpans;
        this.roots = roots;
        this.segments = builder.segments();
        this.metadata = builder.metadata();
        this.pmi = builder.pmi();
        this.diagnostics = List.copyOf(builder.diagnostics());
        this.arena = builder.arena;

        Map<Integer, NodeId> objectIndex = new HashMap<>(Math.max(16, nodeCount * 2));
        Map<String, SegmentInfo> guidIndex = new HashMap<>(Math.max(16, segments.size() * 2));
        for (int i = 0; i < nodeCount; i++) {
            objectIndex.putIfAbsent(objectIdByIndex[i], new NodeId(i));
        }
        for (SegmentInfo segment : segments) {
            guidIndex.putIfAbsent(segment.guid(), segment);
        }
        this.byObjectId = Map.copyOf(objectIndex);
        this.segmentByGuid = Map.copyOf(guidIndex);
        this.nodeBySegmentGuid = builder.segmentToNode();
    }

    /** The file this snapshot was read from. */
    public Path path() {
        return path;
    }

    /** Options this snapshot was built with. */
    public JtReadOptions options() {
        return options;
    }

    /** Parsed JT file header, including version, byte order and TOC layout. */
    public FileHeaderRecord fileHeader() {
        return fileHeader;
    }

    /** Number of nodes in the graph. */
    public int nodeCount() {
        return nodeCount;
    }

    /** Number of nodes carrying geometry. */
    public int geometryCount() {
        int count = 0;
        for (GeometryRef ref : geometryRefs) {
            if (ref != null) {
                count++;
            }
        }
        return count;
    }

    /** Root nodes of the normalised graph, in file order. */
    public List<NodeHandle> roots() {
        List<NodeHandle> out = new ArrayList<>(roots.length);
        for (int root : roots) {
            out.add(new NodeHandle(this, new NodeId(root)));
        }
        return out;
    }

    /** Convenience handle for the first root, or null for an empty file. */
    public NodeHandle root() {
        return roots.length == 0 ? null : node(new NodeId(roots[0]));
    }

    /** Handle for a node. */
    public NodeHandle node(NodeId id) {
        Objects.requireNonNull(id, "id");
        checkBounds(id);
        return new NodeHandle(this, id);
    }

    /** Handle for a node by its file-local object ID, or null when absent. */
    public NodeHandle byObjectId(int objectId) {
        NodeId id = byObjectId.get(objectId);
        return id == null ? null : new NodeHandle(this, id);
    }

    /** Every node in ID order. */
    public List<NodeHandle> nodes() {
        List<NodeHandle> out = new ArrayList<>(nodeCount);
        for (int i = 0; i < nodeCount; i++) {
            out.add(new NodeHandle(this, new NodeId(i)));
        }
        return out;
    }

    /** Children of a node, in file order. */
    public List<NodeHandle> children(NodeId id) {
        Objects.requireNonNull(id, "id");
        checkBounds(id);
        int index = id.index();
        int first = firstChild[index];
        int count = childCount[index];
        if (count <= 0) {
            return List.of();
        }
        List<NodeHandle> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            out.add(new NodeHandle(this, new NodeId(childSlots[first + i])));
        }
        return out;
    }

    /** Parent of a node, or null when it is a root. */
    public NodeHandle parent(NodeId id) {
        Objects.requireNonNull(id, "id");
        checkBounds(id);
        int parent = parentIndex(id);
        return parent < 0 ? null : new NodeHandle(this, new NodeId(parent));
    }

    /**
     * Handle for the node a ShapeLOD segment's geometry was linked to, or null when the segment is
     * not geometry or was not linked. Shape segments are matched to nodes by object ID, by late-load
     * GUID, or by child reference, so this is the reverse of that lookup.
     */
    public NodeHandle nodeForSegment(String guid) {
        // The table is keyed case-insensitively, because a segment's GUID is written in whatever
        // case the producer happened to use, so the query has to be folded the same way.
        Integer index = guid == null ? null : nodeBySegmentGuid.get(guid.toLowerCase());
        return index == null ? null : new NodeHandle(this, new NodeId(index));
    }

    /** Every segment row in the file's table of contents, in file order. */
    public List<SegmentInfo> segments() {
        return segments;
    }

    /**
     * True when this snapshot came from a JT file, so its {@link #segments()} rows address real
     * bytes on disk. A snapshot built by importing another format has an empty segment table and
     * no JT file behind {@link #path()}.
     */
    public boolean isJtBacked() {
        return jtBacked;
    }

    /**
     * Undecoded segment bytes, read-only, valid for the lifetime of the snapshot. This is the
     * escape hatch that makes "full access to the data" true even for JT features Voyager has not
     * modelled: any segment can be inspected or re-parsed independently.
     */
    public MemorySegment rawSegment(SegmentInfo segment) {
        Objects.requireNonNull(segment, "segment");
        ensureOpen();
        if (!jtBacked) {
            throw new JtParseException(path + " was imported, not read as a JT file, so it has no "
                    + "raw segment bytes to hand out", -1, segment.guid());
        }
        MemorySegment mapping = fileMapping();
        long offset = segment.offset();
        long length = segment.length();
        if (offset < 0 || length < 0 || offset + length > mapping.byteSize()) {
            throw new JtParseException("Segment " + segment.guid() + " range [" + offset + ", "
                    + (offset + length) + ") is outside the file (" + mapping.byteSize() + " bytes)",
                    offset, segment.guid());
        }
        return mapping.asSlice(offset, length);
    }

    /** Undecoded bytes of the segment with the given GUID, see {@link #rawSegment(SegmentInfo)}. */
    public MemorySegment rawSegment(String guid) {
        SegmentInfo segment = segmentByGuid.get(guid);
        if (segment == null) {
            throw new JtParseException("No segment with GUID " + guid, -1, guid);
        }
        return rawSegment(segment);
    }

    /** File-level metadata and the metadata attached to individual nodes. */
    public MetadataStore metadata() {
        return metadata;
    }

    /** PMI segments in the file and the nodes that own them; annotation bytes stay lazy. */
    public PmiStore pmi() {
        return pmi;
    }

    /**
     * Decoded PMI Manager content of every PMI Data segment, in file order. Decoding happens on the
     * first call and is cached, so opening a PMI-heavy file stays as cheap as it was before this
     * accessor existed. A segment that cannot be decompressed contributes nothing; an element whose
     * body cannot be framed contributes an {@link PmiManagerContent#isComplete() incomplete} result
     * with the reason in {@link PmiManagerContent#failure()}, so damaged annotations never fail a
     * file. Returns an empty list for a file without PMI or for an imported snapshot.
     */
    public synchronized List<PmiManagerContent> pmiContent() {
        if (pmiContent != null) {
            return pmiContent;
        }
        List<PmiManagerContent> decoded = new ArrayList<>();
        if (jtBacked) {
            FileHeaderRecord header = fileHeader;
            for (SegmentInfo segment : pmi.pmiSegments()) {
                ByteBuffer raw = rawSegment(segment).asByteBuffer().order(header.fileByteOrder());
                byte[] payload = SegmentCompression.readSegmentPayload(raw, 0, segment.length(),
                        DataSegmentType.PMI_DATA.getTypeId());
                if (payload == null) {
                    continue;
                }
                BitByteBuffer buffer = new BitByteBuffer(ByteBuffer.wrap(payload).order(header.fileByteOrder()));
                buffer.setMajorVersion(header.majorVersion());
                decoded.addAll(PmiManagerContent.decodeSegment(buffer));
            }
        }
        pmiContent = List.copyOf(decoded);
        return pmiContent;
    }

    /** Non-fatal problems found while reading: unsupported elements, damaged geometry, etc. */
    public List<Diagnostic> diagnostics() {
        return diagnostics;
    }

    /**
     * Releases the snapshot's native memory: the file mapping and every decoded mesh. Idempotent.
     * Handles, {@link GeometryRef}s and {@code MeshView}s must not be used afterwards.
     */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        for (GeometryRef ref : geometryRefs) {
            if (ref != null) {
                ref.close();
            }
        }
        arena.close();
    }

    boolean isClosed() {
        return closed;
    }

    // --- table accessors used by NodeHandle -----------------------------------------------------

    int parentIndex(NodeId id) {
        return parents[id.index()];
    }

    int firstChild(NodeId id) {
        return firstChild[id.index()];
    }

    int childCount(NodeId id) {
        return childCount[id.index()];
    }

    int objectId(NodeId id) {
        return objectIdByIndex[id.index()];
    }

    /** Hub index owning {@code objectId}, or -1 when no node carries it. */
    int indexOfObjectId(int objectId) {
        NodeId id = byObjectId.get(objectId);
        return id == null ? -1 : id.index();
    }

    /** Child object ids of node {@code index}, in the order the hub stores them. */
    int[] childObjectIdsOf(int index) {
        int first = firstChild[index];
        return Arrays.copyOfRange(childSlots, first, first + childCount[index]);
    }

    private synchronized MemorySegment fileMapping() {
        if (fileMapping != null) {
            return fileMapping;
        }
        try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "r");
             FileChannel channel = file.getChannel()) {
            fileMapping = channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size(), arena);
            return fileMapping;
        } catch (IOException e) {
            throw new JtParseException("Cannot re-map " + path + " for raw segment access: "
                    + e.getMessage(), -1, null, e);
        }
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("Snapshot of " + path + " is closed");
        }
    }

    private void checkBounds(NodeId id) {
        if (id.index() >= nodeCount) {
            throw new JtParseException("Node " + id.index() + " is out of range (" + nodeCount
                    + " nodes in " + path + ")", -1, null);
        }
    }

    @Override
    public String toString() {
        return "JtSnapshot[" + path.getFileName() + ", " + nodeCount + " nodes, " + geometryCount()
                + " with geometry, " + segments.size() + " segments]";
    }
}
