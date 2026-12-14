package io.github.tomusin.voyager.core;

import io.github.tomusin.voyager.core.geometry.GeometryCodec;
import io.github.tomusin.voyager.core.geometry.GeometryRef;
import io.github.tomusin.voyager.core.geometry.MeshView;
import io.github.tomusin.voyager.core.geometry.PrimitiveTopology;
import io.github.tomusin.voyager.core.scene.Accessor;
import io.github.tomusin.voyager.core.scene.ComponentType;
import io.github.tomusin.voyager.core.scene.ElementChannel;
import io.github.tomusin.voyager.core.scene.GltfImporter;
import io.github.tomusin.voyager.core.scene.GltfParseException;
import io.github.tomusin.voyager.core.scene.Mesh;
import io.github.tomusin.voyager.core.scene.Node;
import io.github.tomusin.voyager.core.scene.Primitive;
import io.github.tomusin.voyager.core.scene.SceneGraph;
import io.github.tomusin.voyager.fileRecords.FileHeaderRecord;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Opens a {@code .glb} or {@code .gltf} file as a {@link JtSnapshot}, the same scene the JT reader
 * produces. This is the second door into the hub: once a glTF file is open there is no difference
 * between it and a JT file — the viewer draws it, {@link io.github.tomusin.voyager.core.hub.SceneSession}
 * edits it, and {@link io.github.tomusin.voyager.core.export.GltfExporter} writes it back out.
 *
 * <p>The glTF document model in {@code core.scene} is an intermediate: this class walks it, copies
 * each drawable into off-heap arrays laid out the way the hub stores them, and closes the document.
 * Nothing from {@code core.scene} survives the call, so a caller holds exactly one object graph.
 *
 * <p>What is deliberately <em>not</em> carried over: glTF materials, skins, animations, cameras and
 * sparse accessors. The exporter emits no materials today, so a material would be a value with no
 * way back out; the material index is kept as a node attribute instead, so a viewer can still group
 * by it. Anything not modelled is reported as a diagnostic rather than dropped silently.
 *
 * <p>Such a snapshot has no JT segments, so {@link JtSnapshot#rawSegment} refuses it. Writing it as a
 * JT means authoring the file from the scene rather than reusing source bytes, which is what
 * {@link JtSceneWriter} does.
 */
public final class GltfFile {

    /** Node type of a glTF node that only groups. Chosen so {@link LodSelector} never sees an LOD node. */
    static final String NODE_TYPE = "GLTF_NODE";
    /** Node type of a glTF node that carries a drawable. */
    static final String MESH_NODE_TYPE = "GLTF_MESH_NODE";

    private GltfFile() {
    }

    /** Opens a glTF container with the default read options. */
    public static JtSnapshot open(Path file) {
        return open(file, JtReadOptions.defaults());
    }

    /**
     * Opens a glTF container into the hub.
     *
     * @param file the {@code .glb} or {@code .gltf} to read
     * @param options read options; only the level-of-detail and normal settings mean anything here
     * @return a snapshot the caller must close
     * @throws GltfParseException when the container is malformed
     */
    public static JtSnapshot open(Path file, JtReadOptions options) {
        if (file == null) {
            throw new GltfParseException("No glTF file given");
        }
        if (!Files.isReadable(file)) {
            throw new GltfParseException("Cannot read " + file);
        }
        JtReadOptions effective = options == null ? JtReadOptions.defaults() : options;
        try (SceneGraph graph = new GltfImporter().importFile(file)) {
            return toSnapshot(graph, file, effective);
        }
    }

    /** True when {@code file} has a glTF extension, the only thing the CLI needs to pick a reader. */
    public static boolean isGltf(String file) {
        String lower = file.toLowerCase(java.util.Locale.ROOT);
        return lower.endsWith(GltfImporter.GLB_EXTENSION) || lower.endsWith(".gltf");
    }

    /**
     * Fills a snapshot from an already parsed glTF document. Package private so the tests can drive
     * it with a hand-built document; {@link #open} is the door callers use.
     */
    static JtSnapshot toSnapshot(SceneGraph graph, Path path, JtReadOptions options) {
        SnapshotBuilder builder = new SnapshotBuilder();
        for (Diagnostic diagnostic : graph.diagnostics()) {
            builder.addDiagnostic(diagnostic);
        }

        List<Node> nodes = graph.nodes();
        List<Mesh> meshes = graph.meshes();
        Arena arena = builder.arena;

        int nodeCount = nodes.size();

        // A glTF node's index doubles as its object ID in the hub, which keeps the document's child
        // arrays a straight copy. IDs from `nodes.size()` up are the extra nodes a mesh with more
        // than one drawable needs, so the two sets can never collide.
        int[] parentsSeen = new int[nodeCount];
        for (Node node : nodes) {
            for (int child : node.children()) {
                if (child >= 0 && child < nodeCount) {
                    parentsSeen[child]++;
                }
            }
        }
        for (Node node : nodes) {
            if (parentsSeen[node.index()] > 1) {
                builder.addDiagnostic(Diagnostic.warning("gltf.shared.node",
                        "Node " + node.index() + " (" + node.name() + ") is referenced by "
                                + parentsSeen[node.index()] + " parents; the hub keeps one parent per"
                                + " node, so only the first link survives"));
            }
        }

        // Pass 1 stages every document node before a single extra node exists. Staging the extras in
        // this same loop would hand them hub indices in the middle of the document range and shift
        // every later node out of the slot its parent names, which is how a child array written for
        // one node ends up attached to another.
        for (Node node : nodes) {
            int id = node.index();
            Mesh mesh = meshOf(node, meshes);
            List<Primitive> primitives = mesh == null ? List.of() : mesh.primitives();
            if (mesh != null && primitives.isEmpty()) {
                builder.addDiagnostic(Diagnostic.warning("gltf.mesh.empty",
                        "Node " + id + " (" + node.name() + ") references mesh " + mesh.index()
                                + " (" + meshName(mesh) + "), which has no primitives"));
            }
            GeometryRef ref = primitives.isEmpty()
                    ? null
                    : geometryOf(graph, primitives.get(0), arena, "gltf:mesh" + mesh.index() + ":prim0", builder);
            Attributes attributes = primitives.isEmpty() ? Attributes.EMPTY : attributesOf(mesh, primitives.get(0));
            builder.addNode(id, primitives.isEmpty() ? NodeKind.ASSEMBLY : NodeKind.SHAPE, node.name(),
                    primitives.isEmpty() ? NODE_TYPE : MESH_NODE_TYPE, null, attributes, ref);
            if (ref != null) {
                builder.setBounds(id, boundsOf(graph, primitives.get(0).positions()));
            }
            if (!node.isUntransformed()) {
                builder.setTransform(id, node.transform());
            }
        }

        // Pass 2 adds the extra drawables of a multi-primitive mesh, above every document id.
        int nextId = nodeCount;
        int[] extraStart = new int[nodeCount];
        int[] extraCount = new int[nodeCount];
        Arrays.fill(extraStart, -1);
        for (Node node : nodes) {
            Mesh mesh = meshOf(node, meshes);
            List<Primitive> primitives = mesh == null ? List.of() : mesh.primitives();
            for (int p = 1; p < primitives.size(); p++) {
                Primitive primitive = primitives.get(p);
                GeometryRef ref = geometryOf(graph, primitive, arena,
                        "gltf:mesh" + mesh.index() + ":prim" + p, builder);
                int child = nextId++;
                builder.addNode(child, NodeKind.SHAPE, meshName(mesh) + "#" + p, MESH_NODE_TYPE, null,
                        attributesOf(mesh, primitive), ref);
                if (ref != null) {
                    builder.setBounds(child, boundsOf(graph, primitive.positions()));
                }
                if (extraStart[node.index()] < 0) {
                    extraStart[node.index()] = child;
                }
                extraCount[node.index()]++;
            }
        }

        // Pass 3 links. One call per node: linking replaces a node's children, so the extras and the
        // document children have to go in together. The walk repeats what the freeze does — nodes in
        // index order, first parent wins — and additionally refuses a link whose parent already sits
        // below the child, which is the one case first-parent-wins cannot break on its own.
        int[] linked = new int[nextId];
        Arrays.fill(linked, -1);
        for (Node node : nodes) {
            int id = node.index();
            int[] children = withExtras(node.children(), extraStart[id], extraCount[id]);
            int[] kept = new int[children.length];
            int written = 0;
            int droppedCycles = 0;
            for (int child : children) {
                if (child < 0 || child >= nextId) {
                    continue;
                }
                if (linked[child] >= 0) {
                    continue;
                }
                if (isAncestor(linked, id, child)) {
                    droppedCycles++;
                    continue;
                }
                linked[child] = id;
                kept[written++] = child;
            }
            if (droppedCycles > 0) {
                builder.addDiagnostic(Diagnostic.warning("gltf.cycle",
                        "Node " + id + " (" + node.name() + ") links to a node that is already above"
                                + " it; the hub stores a tree, so " + droppedCycles + " such link"
                                + (droppedCycles == 1 ? "" : "s") + " dropped"));
            }
            builder.linkChildren(id, java.util.Arrays.copyOf(kept, written));
        }

        List<Integer> roots = graph.rootNodes();
        builder.setRoots(roots.stream().mapToInt(Integer::intValue).toArray());
        return builder.build(path, syntheticHeader(), options);
    }

    /**
     * Header a glTF snapshot carries. It has no meaning beyond keeping the snapshot's fields
     * non-null: there is no JT table of contents behind it, and {@link JtWriter} refuses such a
     * snapshot before it reads this.
     */
    private static FileHeaderRecord syntheticHeader() {
        return new FileHeaderRecord("Version 0000.0000.0000", ByteOrder.LITTLE_ENDIAN, true, 0, false, 0,
                "00000000-0000-0000-0000-000000000000", 0);
    }

    private static String meshName(Mesh mesh) {
        return mesh.name() == null || mesh.name().isEmpty() ? "mesh" + mesh.index() : mesh.name();
    }

    /** The mesh a node names, or null when it names none or an out-of-range index. */
    private static Mesh meshOf(Node node, List<Mesh> meshes) {
        return node.hasMesh() && node.meshIndex() < meshes.size() ? meshes.get(node.meshIndex()) : null;
    }

    /**
     * True when making {@code child} a child of {@code parent} would close a loop, i.e. when the
     * document already reaches {@code parent} from {@code child}. glTF only requires a directed
     * acyclic graph from the scene roots, so a file is free to state one; the hub stores a tree and
     * every walk of it assumes one, so such a link has to go.
     */
    /**
     * True when {@code node} already sits below {@code child} in the links made so far, i.e. when
     * naming {@code child} as a child would close a loop. glTF only requires a directed acyclic
     * graph reachable from the scene roots, so a file is free to state one; the hub stores a tree
     * and every walk of it assumes one, so such a link has to go.
     */
    private static boolean isAncestor(int[] parentOf, int node, int child) {
        for (int at = parentOf[node]; at >= 0; at = parentOf[at]) {
            if (at == child) {
                return true;
            }
        }
        return false;
    }

    /**
     * Joins the children the document names with the extra nodes a multi-primitive mesh needed. The
     * document array is handed back untouched when there are no extras.
     */
    private static int[] withExtras(int[] documentChildren, int extraStart, int extraCount) {
        if (extraCount == 0) {
            return documentChildren;
        }
        int[] merged = new int[documentChildren.length + extraCount];
        System.arraycopy(documentChildren, 0, merged, 0, documentChildren.length);
        for (int i = 0; i < extraCount; i++) {
            merged[documentChildren.length + i] = extraStart + i;
        }
        return merged;
    }

    private static Attributes attributesOf(Mesh mesh, Primitive primitive) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("gltf.mesh", meshName(mesh));
        if (primitive.materialIndex() >= 0) {
            values.put("gltf.material", Integer.toString(primitive.materialIndex()));
        }
        return Attributes.of(values);
    }

    /**
     * Converts one glTF primitive into the hub's storage: planar float positions and normals, and an
     * int index stream. The glTF file stores positions interleaved ({@code xyzxyz}), the hub stores
     * them planar ({@code xxxyyyzzz}), so this is a repack, not a copy.
     *
     * <p>The index stream doubles as the corner stream, which is what lets the exporter write the
     * file's own vertex/normal ordering back out unchanged. {@code cornerNormals} maps each corner to
     * its normal: a corner index when the file supplied one normal per corner, otherwise the vertex
     * index it points at.
     */
    private static GeometryRef geometryOf(SceneGraph graph, Primitive primitive, Arena arena, String guid,
                                          SnapshotBuilder builder) {
        try {
            Accessor positionAccessor = primitive.positions();
            if (positionAccessor == null || !positionAccessor.isBufferBacked() || positionAccessor.count() <= 0) {
                return null;
            }
            ElementChannel positions = positionAccessor.channel(graph);
            if (positions.componentCount() < 3) {
                builder.addDiagnostic(Diagnostic.warning("gltf.position.shape",
                        "POSITION of " + guid + " has " + positions.componentCount() + " components; at least 3 are needed"));
                return null;
            }
            int vertexCount = positionAccessor.count();
            MemorySegment positionSegment = planar(arena, positions, vertexCount, 3);

            MemorySegment normalSegment = GeometryCodec.NULL;
            int normalCount = 0;
            Accessor normalAccessor = primitive.normals();
            if (normalAccessor != null && normalAccessor.isBufferBacked() && normalAccessor.count() > 0) {
                ElementChannel normals = normalAccessor.channel(graph);
                if (normals.componentCount() >= 3) {
                    normalCount = normalAccessor.count();
                    normalSegment = planar(arena, normals, normalCount, 3);
                } else {
                    builder.addDiagnostic(Diagnostic.warning("gltf.normal.shape",
                            "NORMAL of " + guid + " has " + normals.componentCount() + " components; they are ignored"));
                }
            }

            MemorySegment indexSegment;
            int indexCount;
            Accessor indexAccessor = primitive.indices();
            if (indexAccessor != null && indexAccessor.isBufferBacked() && indexAccessor.count() >= 3) {
                ElementChannel indices = indexAccessor.channel(graph);
                indexCount = indexAccessor.count();
                indexSegment = arena.allocate((long) indexCount * Integer.BYTES, Integer.BYTES);
                int pastEnd = 0;
                for (int i = 0; i < indexCount; i++) {
                    int value = indices.intAt(i, 0);
                    if (value < 0 || value >= vertexCount) {
                        pastEnd++;
                    }
                    indexSegment.setAtIndex(GeometryCodec.JAVA_INT, i, value);
                }
                if (pastEnd > 0) {
                    builder.addDiagnostic(Diagnostic.warning("gltf.index.range",
                            pastEnd + " index value(s) of " + guid + " point past the " + vertexCount
                                    + " vertices of the mesh"));
                }
            } else {
                // A non-indexed primitive draws its vertices in order. Synthesising that order keeps
                // it drawable: every consumer of the hub addresses geometry through an index stream.
                indexCount = vertexCount - vertexCount % 3;
                indexSegment = arena.allocate((long) indexCount * Integer.BYTES, Integer.BYTES);
                for (int i = 0; i < indexCount; i++) {
                    indexSegment.setAtIndex(GeometryCodec.JAVA_INT, i, i);
                }
            }

            MemorySegment cornerNormalSegment = GeometryCodec.NULL;
            if (normalCount > 0) {
                boolean perCorner = normalCount == indexCount && normalCount != vertexCount;
                if (!perCorner) {
                    // One normal per vertex: a corner's normal is the normal of the vertex it points
                    // at, which is exactly what the corner stream already holds. Sharing the stream
                    // keeps the hub from storing the same ints twice.
                    cornerNormalSegment = indexSegment;
                } else {
                    cornerNormalSegment = arena.allocate((long) indexCount * Integer.BYTES, Integer.BYTES);
                    for (int corner = 0; corner < indexCount; corner++) {
                        cornerNormalSegment.setAtIndex(GeometryCodec.JAVA_INT, corner, corner);
                    }
                }
            }

            if (primitive.mode() != PrimitiveTopology.TRIANGLES) {
                builder.addDiagnostic(Diagnostic.warning("gltf.topology",
                        guid + " declares " + primitive.mode() + "; the hub stores it as triangles"));
            }

            MeshView mesh = new MeshView(primitive.mode(), vertexCount, 3, normalCount,
                    positionSegment, normalSegment, indexSegment, indexSegment, cornerNormalSegment);
            return GeometryRef.ofEncoded(mesh, arena, guid);
        } catch (IllegalArgumentException exc) {
            builder.addDiagnostic(Diagnostic.warning("gltf.geometry.unreadable",
                    guid + " could not be read: " + exc.getMessage()));
            return null;
        }
    }

    /** Copies {@code count} elements of {@code channel} into a planar off-heap block of {@code components} planes. */
    private static MemorySegment planar(Arena arena, ElementChannel channel, int count, int components) {
        MemorySegment segment = arena.allocate((long) count * components * Float.BYTES, Float.BYTES);
        MemorySegment packed = channel.packed();
        if (packed != null && channel.componentType() == ComponentType.FLOAT
                && channel.componentCount() >= components) {
            // Tightly packed floats: bulk-transfer the run in batches and gather the planes
            // in a tight loop. Reading component by component bounds-checks every value again.
            repackFloat(packed, channel.componentCount(), components, count, segment);
            return segment;
        }
        for (int component = 0; component < components; component++) {
            long base = (long) component * count;
            for (int i = 0; i < count; i++) {
                segment.setAtIndex(GeometryCodec.JAVA_FLOAT, base + i, channel.floatAt(i, component));
            }
        }
        return segment;
    }

    /**
     * Turns a tightly packed interleaved float run into planar planes in cache-sized batches:
     * two bulk transfers per batch plus a tight gather loop, instead of one bounds-checked
     * accessor call per component. The staging arrays are reused, so a batch never shows up
     * in the peak.
     */
    private static void repackFloat(MemorySegment packed, int srcComponents, int components,
                                    int count, MemorySegment dst) {
        final int batch = 1 << 14;
        int capacity = Math.min(count, batch);
        float[] stage = new float[capacity * srcComponents];
        float[] plane = new float[capacity];
        for (int done = 0; done < count; ) {
            int n = Math.min(capacity, count - done);
            MemorySegment.copy(packed, ValueLayout.JAVA_FLOAT_UNALIGNED,
                    (long) done * srcComponents * Float.BYTES, stage, 0, n * srcComponents);
            for (int component = 0; component < components; component++) {
                for (int k = 0; k < n; k++) {
                    plane[k] = stage[k * srcComponents + component];
                }
                MemorySegment.copy(plane, 0, dst, ValueLayout.JAVA_FLOAT,
                        ((long) component * count + done) * Float.BYTES, n);
            }
            done += n;
        }
    }

    /**
     * Axis box of a POSITION accessor. The file usually declares {@code min}/{@code max}; when it
     * does not, they are measured from the bytes.
     */
    private static float[] boundsOf(SceneGraph graph, Accessor accessor) {
        float[] declaredMin = accessor.min();
        float[] declaredMax = accessor.max();
        if (declaredMin != null && declaredMax != null && declaredMin.length >= 3 && declaredMax.length >= 3) {
            return new float[] {declaredMin[0], declaredMin[1], declaredMin[2],
                    declaredMax[0], declaredMax[1], declaredMax[2]};
        }
        try {
            ElementChannel channel = accessor.channel(graph);
            int count = accessor.count();
            float minX = Float.POSITIVE_INFINITY, minY = minX, minZ = minX;
            float maxX = Float.NEGATIVE_INFINITY, maxY = maxX, maxZ = maxX;
            for (int i = 0; i < count; i++) {
                float x = channel.floatAt(i, 0);
                float y = channel.floatAt(i, 1);
                float z = channel.floatAt(i, 2);
                if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) {
                    continue;
                }
                if (x < minX) minX = x;
                if (y < minY) minY = y;
                if (z < minZ) minZ = z;
                if (x > maxX) maxX = x;
                if (y > maxY) maxY = y;
                if (z > maxZ) maxZ = z;
            }
            if (minX > maxX) {
                return null;
            }
            return new float[] {minX, minY, minZ, maxX, maxY, maxZ};
        } catch (IllegalArgumentException exc) {
            return null;
        }
    }
}
