package io.github.tomusin.voyager.core;

import io.github.tomusin.voyager.core.export.GltfExporter;
import io.github.tomusin.voyager.core.geometry.MeshView;
import io.github.tomusin.voyager.core.geometry.PrimitiveTopology;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.core.hub.SceneSession.SceneNode;
import io.github.tomusin.voyager.core.scene.Accessor;
import io.github.tomusin.voyager.core.scene.Buffer;
import io.github.tomusin.voyager.core.scene.BufferView;
import io.github.tomusin.voyager.core.scene.ComponentType;
import io.github.tomusin.voyager.core.scene.ElementChannel;
import io.github.tomusin.voyager.core.scene.ElementType;
import io.github.tomusin.voyager.core.scene.GltfImporter;
import io.github.tomusin.voyager.core.scene.Mesh;
import io.github.tomusin.voyager.core.scene.Node;
import io.github.tomusin.voyager.core.scene.Primitive;
import io.github.tomusin.voyager.core.scene.SceneGraph;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * What {@link GltfFile} has to guarantee: a glTF file ends up in the same scene model a JT file
 * does, so everything downstream (session, renderer, exporter) sees one thing.
 *
 * <p>The reference is the document model itself. Voyager's own exporter writes a container whose
 * numbers are known, so the hub rows can be checked against the accessors that were written rather
 * than against a guess. The external corpus, skipped unless {@code -Dvoyager.fixtures} names it,
 * covers files Voyager did not write.
 *
 * <p>Comparisons are order independent on purpose: the hub walks the node tree, the document lists
 * meshes by index, and the two orders need not agree.
 */
public class GltfHubTest {

    private static final Path FIXTURE = Path.of("src/main/resources/9.5/CoffeeMaker.jt").toAbsolutePath().normalize();

    @Test
    void anImportedFileLandsInTheSameHubAsAJtFile() throws IOException {
        try (Exported exported = exportFixture(); JtSnapshot snapshot = GltfFile.open(exported.glb())) {
            assertFalse(snapshot.isJtBacked(), "An imported snapshot must not claim JT bytes");
            assertTrue(snapshot.segments().isEmpty(), "An imported snapshot has no JT segments");
            assertTrue(snapshot.nodeCount() > 0, "No nodes reached the hub");
            assertTrue(snapshot.geometryCount() > 0, "No geometry reached the hub");
            assertFalse(snapshot.roots().isEmpty(), "No roots reached the hub");
            assertNotNull(snapshot.options(), "A snapshot without options breaks LOD selection");
            assertNotNull(snapshot.fileHeader(), "A snapshot without a header breaks toString()");

            SceneSession session = SceneSession.of(snapshot);
            assertFalse(session.roots().isEmpty(), "The session found no roots");
            assertFalse(session.geometryNodes().isEmpty(), "The session found no geometry");
            for (SceneNode node : session.geometryNodes()) {
                MeshView view = node.mesh();
                assertNotNull(view, () -> "Geometry node " + node.objectId() + " has no mesh");
                assertTrue(view.hasPositions(), () -> "Node " + node.objectId() + " has no positions");
                assertTrue(view.triangleCount() % 3 == 0,
                        () -> "Node " + node.objectId() + " does not hold whole triangles");
                assertTrue(node.visible(), "Imported nodes should start visible");
                assertTrue(node.bounds().isValid(), () -> "Node " + node.objectId() + " has no bounds");
            }
        }
    }

    @Test
    void theHubCarriesTheSameGeometryAsTheDocument() throws IOException {
        try (Exported exported = exportFixture()) {
            Counts document = documentCounts(exported.glb());
            Counts hub = hubCounts(exported.glb());
            assertEquals(document.meshes, hub.meshes, "A mesh was lost between the document and the hub");
            assertEquals(document.vertices, hub.vertices, "Vertex count drifted on the way into the hub");
            assertEquals(document.triangles, hub.triangles, "Triangle count drifted on the way into the hub");
            // Mixing is commutative, so this compares the geometry as a set regardless of walk order.
            assertEquals(document.fingerprint, hub.fingerprint, "The geometry bytes changed on the way in");
        }
    }

    @Test
    void theHubCarriesTheSameBoundsAsTheDocument() throws IOException {
        try (Exported exported = exportFixture()) {
            float[] fromDocument = documentBounds(exported.glb());
            float[] fromHub = hubBounds(exported.glb());
            for (int i = 0; i < fromDocument.length; i++) {
                assertEquals(fromDocument[i], fromHub[i], 0.0f,
                        (i < 3 ? "min" : "max") + " bound " + i + " drifted on the way into the hub");
            }
        }
    }

    /**
     * Every transform the document declares has to reach the hub. The exporter writes TRS only for
     * nodes whose world transform is not identity, so how many of those a given file has is a
     * property of the file; what the bridge owes is that the number is the same on both sides.
     */
    @Test
    void transformsSurviveTheBridge() throws IOException {
        try (Exported exported = exportFixture();
             SceneGraph graph = new GltfImporter().importFile(exported.glb());
             JtSnapshot snapshot = GltfFile.open(exported.glb())) {
            long declared = graph.nodes().stream().filter(node -> !node.transform().isIdentity()).count();
            long carried = snapshot.nodes().stream()
                    .filter(node -> !node.localTransform().isIdentity()).count();
            assertEquals(declared, carried, "The hub lost a transform the document declared");
        }
    }

    /**
     * A document written by hand, so the test can name every byte of it and check what the bridge
     * does with a transform, a child link and a second primitive on one mesh.
     */
    @Test
    void aHandBuiltDocumentKeepsItsTransformsAndChildLinks() {
        try (SceneGraph graph = handDocument(1, new float[] {1, 2, 3});
             JtSnapshot snapshot = GltfFile.toSnapshot(graph, Path.of("hand-built.glb"),
                     JtReadOptions.defaults())) {
            NodeHandle meshNode = snapshot.byObjectId(0);
            NodeHandle child = snapshot.byObjectId(1);

            assertEquals(NodeKind.SHAPE, meshNode.kind(), "A node with a mesh is a shape");
            assertEquals(NodeKind.ASSEMBLY, child.kind(), "A node without a mesh is an assembly");
            assertEquals(1, meshNode.children().size(), "The child link did not survive");
            assertEquals(child.objectId(), meshNode.children().getFirst().objectId());

            Matrix4x4f moved = new Matrix4x4f(1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 1, 2, 3, 1);
            assertEquals(moved, meshNode.localTransform(), "The node translation was lost");
            assertEquals(moved, child.worldTransform(), "The child did not inherit its parent");
            assertEquals(Matrix4x4f.IDENTITY, child.localTransform(), "The child declared nothing");
        }
    }

    /**
     * A mesh with more than one primitive becomes one hub node per primitive, and the extra nodes
     * have to hang off the mesh node. Linking replaces a node's children, so a second call would
     * silently orphan the first set.
     */
    @Test
    void aMeshWithTwoPrimitivesGivesTwoReachableNodes() {
        try (SceneGraph graph = handDocument(2, null);
             JtSnapshot snapshot = GltfFile.toSnapshot(graph, Path.of("hand-built.glb"),
                     JtReadOptions.defaults())) {
            SceneSession session = SceneSession.of(snapshot);
            assertEquals(2, snapshot.nodeCount(), "Two primitives should be two nodes");
            assertEquals(2, snapshot.geometryCount(), "Both primitives should carry geometry");

            NodeHandle meshNode = snapshot.byObjectId(0);
            assertEquals(1, meshNode.children().size(), "The second primitive needs a link");
            NodeHandle extra = meshNode.children().getFirst();
            assertEquals(1, extra.objectId(), "The extra node needs an id of its own");
            assertTrue(extra.name().endsWith("#1"),
                    "The extra node is named after its primitive: " + extra.name());

            assertEquals(2, session.geometryNodes().size(),
                    "Both primitives have to be reachable from a root");

            // The two primitives differ only in the z of their third vertex.
            assertEquals(0.0f, meshNode.mesh().z(2), "The first primitive went astray");
            assertEquals(1.0f, extra.mesh().z(2), "The second primitive went astray");
        }
    }

    @Test
    void anImportedSnapshotRefusesToBeWrittenAsJt() throws IOException {
        Path target = Path.of("target", "gltf-hub-test", "refused.jt");
        Files.createDirectories(target.getParent());
        try (JtSnapshot snapshot = GltfFile.open(fixtureAsGlb())) {
            JtParseException thrown = assertThrows(JtParseException.class,
                    () -> JtWriter.write(snapshot, target));
            assertTrue(thrown.getMessage().contains("was imported"),
                    () -> "The message should say why: " + thrown.getMessage());
            assertFalse(Files.exists(target), "Nothing should have been written");
        }
    }

    @Test
    void anImportedSnapshotRefusesToHandOutRawSegments() throws IOException {
        try (JtSnapshot snapshot = GltfFile.open(fixtureAsGlb())) {
            assertThrows(JtParseException.class, () -> snapshot.rawSegment("00000000-0000-0000-0000-000000000000"));
        }
    }

    /**
     * glTF in, hub, glTF out, hub again. Positions and indices come back bit for bit. Normals only
     * come back bit for bit when the exporter is told to leave them alone: the default mode rescales
     * every normal to unit length, which moves an already-unit normal by up to an ULP.
     */
    @Test
    void exportingAnImportedModelGivesTheSameSceneBack() throws IOException {
        Path out = Path.of("target", "gltf-hub-test", "round-trip.glb");
        Files.createDirectories(out.getParent());
        try (Exported exported = exportFixture()) {
            Counts first = hubCounts(exported.glb());
            try (JtSnapshot snapshot = GltfFile.open(exported.glb())) {
                GltfExporter.export(SceneSession.of(snapshot), out, "finest",
                        GltfExporter.NormalMode.RAW, GltfExporter.Format.GLB);
            }
            Counts again = hubCounts(out);
            assertEquals(first.meshes, again.meshes, "Re-exporting lost a mesh");
            assertEquals(first.vertices, again.vertices, "Re-exporting changed the vertex count");
            assertEquals(first.triangles, again.triangles, "Re-exporting changed the triangle count");
            assertEquals(first.fingerprint, again.fingerprint, "Re-exporting changed the geometry");
        } finally {
            Files.deleteIfExists(out);
        }
    }

    // ---- external corpus ------------------------------------------------------------------------

    @TestFactory
    Stream<DynamicNode> corpusReachesTheHub() {
        List<Path> files = resolveCorpus();
        assumeTrue(!files.isEmpty(), "No glTF files found; set -D" + GoldenSnapshotTest.FIXTURES_PROP
                + "=<dir> to include the external corpus.");

        List<DynamicNode> tests = new ArrayList<>();
        for (Path file : files) {
            tests.add(dynamicTest(file.getFileName().toString(), () -> verifyHub(file)));
        }
        return Stream.of(DynamicContainer.dynamicContainer("glTF hub", tests.stream()));
    }

    /** A file Voyager did not write: the bridge has to cope with whatever the document contains. */
    private static void verifyHub(Path file) {
        try (JtSnapshot snapshot = GltfFile.open(file)) {
            assertFalse(snapshot.isJtBacked(), () -> file + " claims JT bytes");
            assertTrue(snapshot.nodeCount() > 0, () -> file + " produced no nodes");
            assertTrue(snapshot.geometryCount() > 0, () -> file + " produced no geometry");
            assertFalse(snapshot.roots().isEmpty(), () -> file + " produced no roots");

            SceneSession session = SceneSession.of(snapshot);
            for (SceneNode node : session.geometryNodes()) {
                MeshView view = node.mesh();
                assertNotNull(view, () -> file + ": geometry node without a mesh");
                assertTrue(view.hasPositions(), () -> file + ": node without positions");
                assertTrue(view.triangleCount() % 3 == 0, () -> file + ": partial triangles");
                for (int i = 0; i < view.triangleCount(); i++) {
                    int vertex = view.triangle(i);
                    assertTrue(vertex >= 0 && vertex < view.vertexCount(),
                            () -> file + ": index " + vertex + " outside " + view.vertexCount() + " vertices");
                }
            }
            for (Diagnostic diagnostic : snapshot.diagnostics()) {
                assertFalse(diagnostic.severity() == Diagnostic.Severity.ERROR,
                        () -> file + ": " + diagnostic);
            }
        }
    }

    // ---- helpers --------------------------------------------------------------------------------

    /** Vertex, triangle and geometry totals over the hub, for comparing two routes to the same scene. */
    private static Counts hubCounts(Path glb) {
        long meshes = 0, vertices = 0, triangles = 0, fingerprint = 0x9E3779B97F4A7C15L;
        try (JtSnapshot snapshot = GltfFile.open(glb)) {
            for (NodeHandle node : snapshot.nodes()) {
                if (!node.hasGeometry()) continue;
                MeshView view = node.mesh();
                meshes++;
                vertices += view.vertexCount();
                triangles += view.triangleCount() / 3;
                // Same recipe as mix(long, Accessor, SceneGraph) below, so the two fingerprints are
                // comparable: fold the element count, then every component.
                long mix = 0x9E3779B97F4A7C15L;
                mix = fold(mix, (long) view.vertexCount() * 3);
                for (int i = 0; i < view.vertexCount(); i++) {
                    mix = step(mix, Float.floatToIntBits(view.x(i)));
                    mix = step(mix, Float.floatToIntBits(view.y(i)));
                    mix = step(mix, Float.floatToIntBits(view.z(i)));
                }
                mix = fold(mix, (long) view.normalCount() * 3);
                for (int i = 0; i < view.normalCount(); i++) {
                    for (int c = 0; c < 3; c++) {
                        mix = step(mix, Float.floatToIntBits(view.normalComponent(i, c)));
                    }
                }
                mix = fold(mix, view.triangleCount());
                for (int i = 0; i < view.triangleCount(); i++) {
                    mix = step(mix, view.triangle(i));
                }
                // Commutative combine, so the hub's walk order and the document's need not agree.
                fingerprint += mix;
            }
        }
        return new Counts(meshes, vertices, triangles, fingerprint);
    }

    /**
     * The same totals read from the document instead of the hub. One unit per primitive, because the
     * hub gives every primitive its own node. A primitive without an index accessor is skipped: that
     * is the one case where the hub invents bytes the document never had.
     */
    private static Counts documentCounts(Path glb) {
        long meshes = 0, vertices = 0, triangles = 0, fingerprint = 0x9E3779B97F4A7C15L;
        try (SceneGraph graph = new GltfImporter().importFile(glb)) {
            for (Mesh mesh : graph.meshes()) {
                for (Primitive primitive : mesh.primitives()) {
                    if (primitive.indices() == null) continue;
                    meshes++;
                    vertices += primitive.positions().count();
                    triangles += primitive.indices().count() / 3;
                    long mix = 0x9E3779B97F4A7C15L;
                    mix = mix(mix, primitive.positions(), graph);
                    mix = mix(mix, primitive.normals(), graph);
                    mix = mix(mix, primitive.indices(), graph);
                    fingerprint += mix;
                }
            }
        }
        return new Counts(meshes, vertices, triangles, fingerprint);
    }

    private static long mix(long hash, Accessor accessor, SceneGraph graph) {
        if (accessor == null || !accessor.isBufferBacked()) {
            return fold(hash, 0);
        }
        ElementChannel channel = accessor.channel(graph);
        long count = channel.elementCount();
        hash = fold(hash, count * channel.componentCount());
        for (long element = 0; element < count; element++) {
            for (int component = 0; component < channel.componentCount(); component++) {
                hash = step(hash, channel.intAt((int) element, component));
            }
        }
        return hash;
    }

    /** Folds in the number of values about to be mixed, so streams cannot be forged by merging. */
    private static long fold(long hash, long values) {
        return Long.rotateLeft(hash, 17) ^ (values * 0x9E3779B97F4A7C15L);
    }

    /** Mixes one 32-bit value. Taking an int keeps the bit pattern identical on both sides. */
    private static long step(long hash, int bits) {
        return Long.rotateLeft(hash ^ bits, 23) * 0x85EBCA6B1DBFC2B1L;
    }

    private record Counts(long meshes, long vertices, long triangles, long fingerprint) {
    }

    /** The scene box over geometry only: minX, minY, minZ, maxX, maxY, maxZ. */
    private static float[] hubBounds(Path glb) {
        float[] box = {Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY};
        try (JtSnapshot snapshot = GltfFile.open(glb)) {
            for (NodeHandle node : snapshot.nodes()) {
                if (!node.hasGeometry()) continue;
                BoundingBox bounds = node.bounds();
                assertTrue(bounds.isValid(), () -> glb + ": geometry node without bounds");
                box[0] = Math.min(box[0], bounds.minX());
                box[1] = Math.min(box[1], bounds.minY());
                box[2] = Math.min(box[2], bounds.minZ());
                box[3] = Math.max(box[3], bounds.maxX());
                box[4] = Math.max(box[4], bounds.maxY());
                box[5] = Math.max(box[5], bounds.maxZ());
            }
        }
        return box;
    }

    private static float[] documentBounds(Path glb) {
        float[] box = {Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY};
        try (SceneGraph graph = new GltfImporter().importFile(glb)) {
            for (Mesh mesh : graph.meshes()) {
                for (Primitive primitive : mesh.primitives()) {
                    ElementChannel channel = primitive.positions().channel(graph);
                    for (int element = 0; element < channel.elementCount(); element++) {
                        box[0] = Math.min(box[0], channel.floatAt(element, 0));
                        box[1] = Math.min(box[1], channel.floatAt(element, 1));
                        box[2] = Math.min(box[2], channel.floatAt(element, 2));
                        box[3] = Math.max(box[3], channel.floatAt(element, 0));
                        box[4] = Math.max(box[4], channel.floatAt(element, 1));
                        box[5] = Math.max(box[5], channel.floatAt(element, 2));
                    }
                }
            }
        }
        return box;
    }

    /** The committed fixture exported to glTF, which is a container whose contents we know. */
    private static Path fixtureAsGlb() throws IOException {
        Path glb = Path.of("target", "gltf-hub-test", "fixture.glb");
        Files.createDirectories(glb.getParent());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            GltfExporter.export(SceneSession.of(snapshot), glb, "finest");
        }
        return glb;
    }

    private static Exported exportFixture() throws IOException {
        assumeTrue(Files.isRegularFile(FIXTURE), "Fixture " + FIXTURE + " not present");
        Path glb = Path.of("target", "gltf-hub-test", "fixture-export.glb");
        Files.createDirectories(glb.getParent());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            GltfExporter.export(SceneSession.of(snapshot), glb, "finest");
        }
        return new Exported(glb);
    }

    private record Exported(Path glb) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            Files.deleteIfExists(glb);
        }
    }

    /**
     * The extras of a multi-primitive mesh are numbered above the whole document, not in the middle
     * of it. A mesh with several drawables in any but the last node used to consume hub indices that
     * later nodes' parents had already named, which moved a child array onto the wrong node and hung
     * every walk of the tree. This is the shape that hung: a three-primitive mesh with a plain node
     * after it, and a root above both.
     */
    @Test
    void extrasOfAMultiPrimitiveMeshDoNotShiftLaterNodes() {
        // Seven document nodes; node 1 carries three primitives, so two extra nodes land above the
        // document range. The old single-pass bridge gave those extras hub indices 3 and 4, which is
        // where nodes 3 and 4 lived.
        int[] primitiveCounts = {1, 3, 1, 1, 1, 1, 1};
        int[][] children = {{1, 2}, {3, 4, 5}, {6}, {}, {}, {}, {}};
        try (SceneGraph graph = handTree(primitiveCounts, children, new int[] {0});
             JtSnapshot snapshot = GltfFile.toSnapshot(graph, Path.of("hand-tree.glb"),
                     JtReadOptions.defaults())) {
            assertEquals(9, snapshot.nodeCount(), "Seven document nodes and two extras");
            assertEquals(List.of(0), snapshot.roots().stream().map(NodeHandle::objectId).toList(),
                    "The document names one root");

            // Document nodes keep the slot their index names, extras sit above the document range.
            for (int id = 0; id < 7; id++) {
                assertEquals(id, snapshot.byObjectId(id).id().index(),
                        "Document node " + id + " moved out of its slot");
            }
            assertEquals(7, snapshot.byObjectId(7).id().index());
            assertEquals(8, snapshot.byObjectId(8).id().index());

            // Node 1 owns the extras; node 2's single child link is its own, not node 1's leftovers.
            assertEquals(List.of(3, 4, 5, 7, 8), childIds(snapshot, 1), "Extras landed elsewhere");
            assertEquals(List.of(6), childIds(snapshot, 2), "A leaf's child array went astray");
            assertEquals(List.of(1, 2), childIds(snapshot, 0), "The root lost a child");

            // Every node but the root has a parent, so every node is reachable from the root.
            for (int id = 1; id < 9; id++) {
                assertNotNull(snapshot.byObjectId(id).parent(),
                        "Node " + id + " is unreachable from the root");
            }
            assertNull(snapshot.byObjectId(0).parent(), "The root has a parent");

            // The hang: the session walks parents, so a cycle makes it run forever.
            SceneSession session = SceneSession.of(snapshot);
            assertEquals(9, session.visibleNodes().size(), "A node is unreachable from a root");
            for (SceneNode node : session.visibleNodes()) {
                assertTrue(node.visible(), "Node " + node.objectId() + " should start visible");
            }
            assertTrue(snapshot.diagnostics().stream().noneMatch(d -> "gltf.cycle".equals(d.code())),
                    () -> "A well-formed tree should lose no link: " + snapshot.diagnostics());
        }
    }

    /**
     * glTF allows a node to be named by more than one parent, and a file is free to name an
     * ancestor. The hub stores a tree, so a link that would close a loop has to go, and say so.
     */
    @Test
    void aLinkThatClosesALoopIsDroppedAndReported() {
        int[] primitiveCounts = {1, 1};
        // Node 0 names node 1, node 1 names node 0.
        int[][] children = {{1}, {0}};
        try (SceneGraph graph = handTree(primitiveCounts, children, new int[] {0});
             JtSnapshot snapshot = GltfFile.toSnapshot(graph, Path.of("hand-cycle.glb"),
                     JtReadOptions.defaults())) {
            assertEquals(List.of(1), childIds(snapshot, 0), "The forward link should survive");
            assertEquals(List.of(), childIds(snapshot, 1), "The closing link should not");
            assertTrue(snapshot.diagnostics().stream().anyMatch(d -> "gltf.cycle".equals(d.code())),
                    () -> "Nothing said a link was dropped: " + snapshot.diagnostics());

            SceneSession session = SceneSession.of(snapshot);
            assertEquals(2, session.visibleNodes().size(), "The walk has to terminate");
        }
    }

    private static List<Integer> childIds(JtSnapshot snapshot, int objectId) {
        return snapshot.byObjectId(objectId).children().stream().map(NodeHandle::objectId).toList();
    }

    /**
     * A document built in code with an arbitrary shape: {@code primitiveCounts[n]} is the primitive
     * count of node {@code n}, {@code children[n]} its child node indices, and {@code roots} the
     * scene's root node indices. Every node carries a mesh so the primitive counts are the only
     * variable.
     */
    private static SceneGraph handTree(int[] primitiveCounts, int[][] children, int[] roots) {
        Arena arena = Arena.ofShared();
        int vertices = 3;
        int floatBytes = vertices * 3 * Float.BYTES;
        int indexBytes = vertices * Short.BYTES;
        int primitiveBytes = ((floatBytes + indexBytes + 3) / 4) * 4;

        int total = 0;
        for (int count : primitiveCounts) {
            total += count;
        }
        MemorySegment data = arena.allocate(Math.max(1, (long) primitiveBytes * total), 4);

        List<Buffer> buffers = List.of(new Buffer(0, "hand", data.byteSize(), null, data));
        List<BufferView> views = new ArrayList<>();
        List<Accessor> accessors = new ArrayList<>();
        List<Mesh> meshes = new ArrayList<>();
        int slot = 0;
        for (int n = 0; n < primitiveCounts.length; n++) {
            List<Primitive> meshPrimitives = new ArrayList<>();
            for (int p = 0; p < primitiveCounts[n]; p++) {
                long base = (long) slot++ * primitiveBytes;
                for (int i = 0; i < vertices; i++) {
                    data.set(ValueLayout.JAVA_SHORT, base + floatBytes + (long) i * Short.BYTES, (short) i);
                }
                views.add(new BufferView(views.size(), 0, base, floatBytes, 0,
                        BufferView.TARGET_ARRAY_BUFFER));
                accessors.add(new Accessor(accessors.size(), null, views.size() - 1, 0, ComponentType.FLOAT,
                        vertices, ElementType.VEC3, false, new float[] {0f, 0f, 0f}, new float[] {1f, 1f, 1f}));
                views.add(new BufferView(views.size(), 0, base + floatBytes, indexBytes, 0,
                        BufferView.TARGET_ELEMENT_ARRAY_BUFFER));
                accessors.add(new Accessor(accessors.size(), null, views.size() - 1, 0,
                        ComponentType.UNSIGNED_SHORT, vertices, ElementType.SCALAR, false, null, null));
                meshPrimitives.add(new Primitive(PrimitiveTopology.TRIANGLES,
                        accessors.get(accessors.size() - 2), null, accessors.get(accessors.size() - 1), -1));
            }
            meshes.add(new Mesh(n, "mesh" + n, meshPrimitives));
        }

        List<Node> nodes = new ArrayList<>();
        for (int n = 0; n < primitiveCounts.length; n++) {
            nodes.add(new Node(n, "node" + n, n, null, null, null, null, children[n]));
        }
        return new SceneGraph(arena, buffers, views, accessors, List.of(), meshes, nodes,
                List.of(roots), 0, "2.0", "hand", List.of(), List.of(), List.of());
    }

    /**
     * A glTF document built in code rather than read from a file, so the bridge can be driven with
     * exactly the shape under test. One mesh node carrying {@code primitiveCount} primitives, and a
     * second child node only when {@code translation} is given. The extra primitives become hub
     * nodes numbered from the document's node count upwards, so the node count matters.
     */
    private static SceneGraph handDocument(int primitiveCount, float[] translation) {
        Arena arena = Arena.ofShared();
        int vertices = 3;
        int floatBytes = vertices * 3 * Float.BYTES;
        int indexBytes = vertices * Short.BYTES;
        // Rounded up so every primitive's floats start on a 4-byte boundary.
        int primitiveBytes = ((floatBytes + indexBytes + 3) / 4) * 4;

        MemorySegment data = arena.allocate((long) primitiveBytes * primitiveCount, 4);
        for (int p = 0; p < primitiveCount; p++) {
            long base = (long) p * primitiveBytes;
            // A triangle lifted by one unit per primitive, so the primitives are told apart.
            float[] positions = {0f, 0f, p, 1f, 0f, p, 0f, 1f, p};
            for (int i = 0; i < positions.length; i++) {
                data.set(ValueLayout.JAVA_FLOAT, base + (long) i * Float.BYTES, positions[i]);
            }
            for (int i = 0; i < vertices; i++) {
                data.set(ValueLayout.JAVA_SHORT, base + floatBytes + (long) i * Short.BYTES, (short) i);
            }
        }

        Buffer buffer = new Buffer(0, "hand", data.byteSize(), null, data);
        List<BufferView> views = new ArrayList<>();
        List<Accessor> accessors = new ArrayList<>();
        List<Primitive> primitives = new ArrayList<>();
        for (int p = 0; p < primitiveCount; p++) {
            long base = (long) p * primitiveBytes;
            views.add(new BufferView(views.size(), 0, base, floatBytes, 0,
                    BufferView.TARGET_ARRAY_BUFFER));
            accessors.add(new Accessor(accessors.size(), null, views.size() - 1, 0, ComponentType.FLOAT,
                    vertices, ElementType.VEC3, false, new float[]{0f, 0f, 0f},
                    new float[]{1f, 1f, (float) (primitiveCount - 1)}));
            views.add(new BufferView(views.size(), 0, base + floatBytes, indexBytes, 0,
                    BufferView.TARGET_ELEMENT_ARRAY_BUFFER));
            accessors.add(new Accessor(accessors.size(), null, views.size() - 1, 0,
                    ComponentType.UNSIGNED_SHORT, vertices, ElementType.SCALAR, false, null, null));
            primitives.add(new Primitive(PrimitiveTopology.TRIANGLES,
                    accessors.get(accessors.size() - 2), null, accessors.get(accessors.size() - 1), -1));
        }

        Mesh mesh = new Mesh(0, "hand", primitives);
        List<Node> nodes = new ArrayList<>();
        nodes.add(new Node(0, "root", 0, translation, null, null, null,
                translation == null ? new int[0] : new int[]{1}));
        if (translation != null) {
            nodes.add(new Node(1, "child", -1, null, null, null, null, new int[0]));
        }
        return new SceneGraph(arena, List.of(buffer), views, accessors, List.of(), List.of(mesh),
                nodes, List.of(new int[]{0}), 0, "2.0", "hand", List.of(), List.of(), List.of());
    }

    private static List<Path> resolveCorpus() {
        String dir = System.getProperty(GoldenSnapshotTest.FIXTURES_PROP);
        if (dir == null || dir.isBlank()) return List.of();
        Path root = Path.of(dir);
        if (!Files.isDirectory(root)) return List.of();
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(Files::isRegularFile)
                    .filter(p -> {
                        String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
                        return name.endsWith(".glb") || name.endsWith(".gltf");
                    })
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
        } catch (IOException exc) {
            return List.of();
        }
    }
}
