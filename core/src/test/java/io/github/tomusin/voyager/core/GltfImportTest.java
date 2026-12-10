package io.github.tomusin.voyager.core;

import io.github.tomusin.voyager.core.export.GltfExporter;
import io.github.tomusin.voyager.core.model.TreeNode;
import io.github.tomusin.voyager.core.scene.Accessor;
import io.github.tomusin.voyager.core.scene.Buffer;
import io.github.tomusin.voyager.core.scene.BufferView;
import io.github.tomusin.voyager.core.scene.ElementChannel;
import io.github.tomusin.voyager.core.scene.GltfImporter;
import io.github.tomusin.voyager.core.scene.GltfParseException;
import io.github.tomusin.voyager.core.scene.Mesh;
import io.github.tomusin.voyager.core.scene.Node;
import io.github.tomusin.voyager.core.scene.Primitive;
import io.github.tomusin.voyager.core.scene.SceneGraph;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.DynamicNode;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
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
 * The importer has to hand back a scene graph whose numbers are the document's numbers, and it has
 * to do so without putting the payload on the Java heap. Two tiers check that:
 *
 * <ul>
 *   <li>a round trip through Voyager's own exporter, whose output is known exactly, so the imported
 *       graph can be asserted against the document that was written rather than against a guess;</li>
 *   <li>the external glTF corpus, skipped unless {@code -Dvoyager.fixtures} names it, which is where
 *       files Voyager did not write exercise the paths the round trip cannot reach: sidecar
 *       {@code .bin}, optional fields, unsigned index types, unmodelled extensions.</li>
 * </ul>
 *
 * <p>Both tiers compare geometry by fingerprint: every element of every accessor read back through
 * {@link ElementChannel} and mixed into one 64 bit value. That proves the off-heap bytes are both
 * present and addressable, which counting allocations alone would not.
 */
public class GltfImportTest {

    private static final Path FIXTURE = Path.of("src/main/resources/9.5/CoffeeMaker.jt");

    // ---- round trip through Voyager's own exporter ---------------------------------------------

    @Test
    void bothContainersDecodeToTheSameScene() throws IOException {
        try (Exported exported = exportFixture()) {
            assumeTrue(exported != null, "Fixture " + FIXTURE + " not present");
            GltfImporter importer = new GltfImporter();
            try (SceneGraph glb = importer.importFile(exported.glb);
                 SceneGraph gltf = importer.importFile(exported.gltf)) {

                assertEquals(glb.meshes().size(), gltf.meshes().size());
                assertTrue(glb.meshes().size() > 0, "Exporter produced no meshes");
                assertEquals(glb.accessors().size(), gltf.accessors().size());
                assertEquals(glb.views().size(), gltf.views().size());
                assertEquals(glb.nodes().size(), gltf.nodes().size());
                assertEquals(glb.totalBufferBytes(), gltf.totalBufferBytes());

                for (int i = 0; i < glb.accessors().size(); i++) {
                    assertEquals(glb.accessor(i), gltf.accessor(i), "Accessor " + i + " differs");
                }
                assertEquals(fingerprint(glb), fingerprint(gltf),
                        "GLB and the JSON container decoded different bytes");
            }
        }
    }

    @Test
    void importedGraphMatchesTheDocumentTheExporterWrote() throws IOException {
        try (Exported exported = exportFixture()) {
            assumeTrue(exported != null, "Fixture " + FIXTURE + " not present");
            GltfImporter importer = new GltfImporter();
            try (SceneGraph glb = importer.importFile(exported.glb)) {
                assertEquals("2.0", glb.assetVersion());
                assertEquals("Voyager JTReader", glb.assetGenerator());
                assertEquals(0, glb.sceneIndex());
                assertEquals(1, glb.scenes().size());

                int meshCount = glb.meshes().size();
                assertTrue(meshCount > 0, "Exporter produced no meshes");

                // The exporter writes one node per mesh, untransformed, all of them roots.
                assertEquals(meshCount, glb.nodes().size());
                assertEquals(meshCount, glb.rootNodes().size());
                for (int i = 0; i < meshCount; i++) {
                    Node node = glb.node(i);
                    assertEquals(i, node.meshIndex(), "Node " + i + " points at the wrong mesh");
                    assertTrue(node.isUntransformed(), "Node " + i + " gained a transform");
                    assertEquals(0, node.children().length);
                    assertEquals(glb.mesh(i).name(), node.name());
                }

                // Three accessors and three views per mesh, POSITION carrying the bounds.
                assertEquals(meshCount * 3, glb.accessors().size());
                assertEquals(meshCount * 3, glb.views().size());
                for (int i = 0; i < meshCount; i++) {
                    Mesh mesh = glb.mesh(i);
                    assertEquals(1, mesh.primitives().size());
                    Primitive primitive = mesh.primitives().get(0);
                    assertEquals(i * 3, primitive.positions().index());
                    assertEquals(i * 3 + 1, primitive.normals().index());
                    assertEquals(i * 3 + 2, primitive.indices().index());
                    assertNotNull(primitive.positions().min(), "POSITION lost its bounds");
                    assertNotNull(primitive.positions().max(), "POSITION lost its bounds");
                    assertNull(primitive.normals().min(), "NORMAL should carry no bounds");
                    assertEquals(BufferView.TARGET_ARRAY_BUFFER, glb.view(i * 3).target());
                    assertEquals(BufferView.TARGET_ARRAY_BUFFER, glb.view(i * 3 + 1).target());
                    assertEquals(BufferView.TARGET_ELEMENT_ARRAY_BUFFER, glb.view(i * 3 + 2).target());
                    assertTrue(glb.view(i * 3 + 2).isIndexView());
                }

                // GLB names no uri for its payload; the JSON container embeds one.
                assertEquals(1, glb.buffers().size());
                assertTrue(glb.buffer(0).isGlbBin(), "GLB buffer should carry no uri");
                assertTrue(glb.buffer(0).data().byteSize() > 0);
            }
        }
    }

    @Test
    void embeddedDataUriRoundTripsIntoTheSameBytes() throws IOException {
        try (Exported exported = exportFixture()) {
            assumeTrue(exported != null, "Fixture " + FIXTURE + " not present");
            try (SceneGraph gltf = new GltfImporter().importFile(exported.gltf)) {
                assertEquals(1, gltf.buffers().size());
                Buffer buffer = gltf.buffer(0);
                assertTrue(buffer.isEmbedded(), "JSON container should embed a data uri");
                assertEquals(buffer.byteLength(), buffer.data().byteSize(),
                        "Decoded data uri length disagrees with the declared byteLength");
                assertEquals(buffer.byteLength(), gltf.totalBufferBytes());
            }
        }
    }

    @Test
    void declaredBoundsAgreeWithTheBytes() throws IOException {
        try (Exported exported = exportFixture()) {
            assumeTrue(exported != null, "Fixture " + FIXTURE + " not present");
            try (SceneGraph graph = new GltfImporter().importFile(exported.glb)) {
                for (Accessor accessor : graph.accessors()) {
                    if (accessor.min() == null) continue;
                    ElementChannel channel = accessor.channel(graph);
                    float[] min = new float[accessor.min().length];
                    float[] max = new float[accessor.max().length];
                    for (int c = 0; c < min.length; c++) {
                        min[c] = Float.POSITIVE_INFINITY;
                        max[c] = Float.NEGATIVE_INFINITY;
                    }
                    for (int e = 0; e < accessor.count(); e++) {
                        for (int c = 0; c < min.length; c++) {
                            float value = channel.floatAt(e, c);
                            min[c] = Math.min(min[c], value);
                            max[c] = Math.max(max[c], value);
                        }
                    }
                    for (int c = 0; c < min.length; c++) {
                        // A declared zero and a stored negative zero describe the same number.
                        assertEquals(accessor.min()[c], min[c], 0.0f,
                                "Accessor " + accessor.index() + " component " + c + " min drift");
                        assertEquals(accessor.max()[c], max[c], 0.0f,
                                "Accessor " + accessor.index() + " component " + c + " max drift");
                    }
                }
            }
        }
    }

    @Test
    void everyAccessorAndViewFitsItsParent() throws IOException {
        try (Exported exported = exportFixture()) {
            assumeTrue(exported != null, "Fixture " + FIXTURE + " not present");
            try (SceneGraph graph = new GltfImporter().importFile(exported.glb)) {
                for (Buffer buffer : graph.buffers()) {
                    assertEquals(buffer.byteLength(), buffer.data().byteSize(),
                            () -> "Buffer " + buffer.index() + " length disagrees with its bytes");
                }
                long viewBytes = 0;
                for (BufferView view : graph.views()) {
                    Buffer buffer = graph.buffer(view.bufferIndex());
                    assertTrue(view.byteOffset() + view.byteLength() <= buffer.byteLength(),
                            () -> "View " + view.index() + " runs past buffer " + view.bufferIndex());
                    viewBytes += view.byteLength();
                }
                assertEquals(graph.totalBufferBytes(), viewBytes,
                        "The exporter's views tile the buffer exactly");

                for (Accessor accessor : graph.accessors()) {
                    ElementChannel channel = accessor.channel(graph);
                    assertEquals(accessor.count(), channel.elementCount(),
                            () -> "Accessor " + accessor.index() + " count disagrees with its bytes");
                }
            }
        }
    }

    @Test
    void closingTheGraphReleasesTheArena() throws IOException {
        try (Exported exported = exportFixture()) {
            assumeTrue(exported != null, "Fixture " + FIXTURE + " not present");
            SceneGraph graph = new GltfImporter().importFile(exported.glb);
            Accessor accessor = graph.meshes().get(0).primitives().get(0).positions();
            graph.close();
            assertThrows(IllegalStateException.class, () -> accessor.channel(graph).floatAt(0, 0),
                    "Reading after close should fail once the arena is closed");
        }
    }

    // ---- malformed containers are reported, not guessed at --------------------------------------

    @Test
    void truncatedGlbIsRejected() throws IOException {
        Path path = Files.createTempFile("voyager-glb-truncated-", ".glb");
        try {
            byte[] header = new byte[20];
            // The magic is 0x46546C67, which on disk is the bytes 'g','l','T','F'.
            header[0] = 'g'; header[1] = 'l'; header[2] = 'T'; header[3] = 'F';
            header[4] = 2;
            // totalLength claims more than the file holds
            header[8] = 0x00; header[9] = 0x10;
            Files.write(path, header);
            GltfParseException failure = assertThrows(GltfParseException.class,
                    () -> new GltfImporter().importFile(path));
            assertTrue(failure.getMessage().toLowerCase(Locale.ROOT).contains("chunk")
                            || failure.getMessage().contains("Datei"),
                    () -> "Unhelpful message: " + failure.getMessage());
        } finally {
            Files.deleteIfExists(path);
        }
    }

    @Test
    void malformedJsonIsRejected() throws IOException {
        Path path = Files.createTempFile("voyager-gltf-broken-", ".gltf");
        try {
            Files.write(path, "{\"asset\": {\"version\": \"2.0\"".getBytes(StandardCharsets.UTF_8));
            assertThrows(GltfParseException.class, () -> new GltfImporter().importFile(path));
        } finally {
            Files.deleteIfExists(path);
        }
    }

    @Test
    void missingSidecarIsReportedNotInvented() throws IOException {
        Path dir = Files.createTempDirectory("voyager-gltf-sidecar-");
        Path gltf = dir.resolve("scene.gltf");
        try {
            Files.writeString(gltf, "{\"asset\":{\"version\":\"2.0\"},"
                    + "\"buffers\":[{\"uri\":\"absent.bin\",\"byteLength\":12}]}");
            try (SceneGraph graph = new GltfImporter().importFile(gltf)) {
                assertEquals(0, graph.buffer(0).data().byteSize(),
                        "An unresolvable buffer should come back empty");
                assertTrue(graph.diagnostics().stream().anyMatch(d -> "gltf.buffer".equals(d.code())),
                        "No diagnostic for the missing sidecar");
            }
        } finally {
            Files.deleteIfExists(gltf);
            Files.deleteIfExists(dir);
        }
    }

    // ---- external corpus ------------------------------------------------------------------------

    @TestFactory
    Stream<DynamicNode> corpusImports() throws IOException {
        List<Path> files = resolveCorpus();
        assumeTrue(!files.isEmpty(), "No glTF files found; set -D" + GoldenSnapshotTest.FIXTURES_PROP
                + "=<dir> to include the external corpus.");

        List<DynamicNode> tests = new ArrayList<>();
        for (Path file : files) {
            tests.add(dynamicTest(file.getFileName().toString(), () -> verifyImport(file)));
        }
        tests.add(dynamicTest("sidecar and GLB agree", GltfImportTest::sidecarMatchesGlb));
        return Stream.of(org.junit.jupiter.api.DynamicContainer.dynamicContainer("glTF corpus",
                tests.stream()));
    }

    private static void verifyImport(Path file) {
        try (SceneGraph graph = new GltfImporter().importFile(file)) {
            assertFalse(graph.meshes().isEmpty(), () -> file + " carries no meshes");
            long vertices = 0;
            for (Mesh mesh : graph.meshes()) {
                for (Primitive primitive : mesh.primitives()) {
                    assertTrue(primitive.isNonIndexed() || primitive.indices().count() > 0,
                            () -> file + ": mesh " + mesh.index() + " has an empty index accessor");
                    vertices += primitive.vertexCount();
                }
            }
            assertTrue(vertices > 0, () -> file + " carries no vertices");

            for (Buffer buffer : graph.buffers()) {
                assertEquals(buffer.byteLength(), buffer.data().byteSize(),
                        () -> file + ": buffer " + buffer.index() + " length drift");
            }
            for (BufferView view : graph.views()) {
                Buffer buffer = graph.buffer(view.bufferIndex());
                assertTrue(view.byteOffset() + view.byteLength() <= buffer.byteLength(),
                        () -> file + ": view " + view.index() + " runs past its buffer");
            }
            for (Accessor accessor : graph.accessors()) {
                if (!accessor.isBufferBacked()) continue;
                ElementChannel channel = accessor.channel(graph);
                assertEquals(accessor.count(), channel.elementCount(),
                        () -> file + ": accessor " + accessor.index() + " count drift");
            }
            assertTrue(fingerprint(graph) != 0, () -> file + " yielded no bytes to read");
        }
    }

    /**
     * Some corpora ship the same scene twice: once as GLB, once as a {@code .gltf} whose payload
     * lives in a sidecar {@code .bin}. Both paths have to land on the same bytes, so the test pairs
     * each {@code .gltf} in the corpus with the {@code .glb} of the same name and compares them.
     */
    private static void sidecarMatchesGlb() throws IOException {
        List<Path> pairs = new ArrayList<>();
        for (Path gltf : resolveCorpus()) {
            if (!gltf.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".gltf")) continue;
            String name = gltf.getFileName().toString();
            Path glb = gltf.resolveSibling(name.substring(0, name.length() - ".gltf".length()) + ".glb");
            if (Files.isRegularFile(glb)) pairs.add(glb);
        }
        assumeTrue(!pairs.isEmpty(), "No GLB/sidecar pair in the corpus");

        GltfImporter importer = new GltfImporter();
        for (Path glb : pairs) {
            Path gltf = glb.resolveSibling(glb.getFileName().toString()
                    .substring(0, glb.getFileName().toString().length() - ".glb".length()) + ".gltf");
            Map<String, Long> fingerprints = new TreeMap<>();
            try (SceneGraph binary = importer.importFile(glb)) {
                fingerprints.put("glb", fingerprint(binary));
            }
            try (SceneGraph sidecar = importer.importFile(gltf)) {
                fingerprints.put("gltf", fingerprint(sidecar));
                long resolved = 0;
                for (Buffer buffer : sidecar.buffers()) resolved += buffer.data().byteSize();
                assertTrue(resolved > 0, gltf + " resolved no buffer bytes at all");
            }
            assertEquals(fingerprints.get("glb"), fingerprints.get("gltf"),
                    glb + " and " + gltf + " decoded different bytes");
        }
    }

    // ---- helpers --------------------------------------------------------------------------------

    /**
     * Reads every element of every primitive back out of the arena and mixes it into one value, so
     * two graphs match only if their bytes match.
     */
    private static long fingerprint(SceneGraph graph) {
        long hash = 0x9E3779B97F4A7C15L;
        for (Mesh mesh : graph.meshes()) {
            for (Primitive primitive : mesh.primitives()) {
                hash = mix(hash, primitive.positions(), graph);
                if (primitive.normals() != null) hash = mix(hash, primitive.normals(), graph);
                if (primitive.indices() != null) hash = mix(hash, primitive.indices(), graph);
            }
        }
        return hash;
    }

    private static long mix(long hash, Accessor accessor, SceneGraph graph) {
        ElementChannel channel = accessor.channel(graph);
        long count = channel.elementCount();
        hash = Long.rotateLeft(hash, 17) ^ (count * 0x9E3779B97F4A7C15L);
        for (long element = 0; element < count; element++) {
            for (int component = 0; component < channel.componentCount(); component++) {
                hash = Long.rotateLeft(hash ^ channel.longAt((int) element, component), 23);
                hash *= 0x85EBCA6B1DBFC2B1L;
            }
        }
        return hash;
    }

    /** The fixture exported into both containers, deleted when closed. */
    private static Exported exportFixture() throws IOException {
        assumeTrue(Files.isRegularFile(FIXTURE), "Fixture " + FIXTURE + " not present");
        List<TreeNode> roots;
        JtReader reader = new JtReader();
        reader.startReading(FIXTURE);
        roots = reader.getRootNodes();

        Path glb = Files.createTempFile("voyager-import-", ".glb");
        Path gltf = Files.createTempFile("voyager-import-", ".gltf");
        GltfExporter.export(roots, glb, "finest");
        GltfExporter.export(roots, gltf, "finest");
        return new Exported(glb, gltf);
    }

    private record Exported(Path glb, Path gltf) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            Files.deleteIfExists(glb);
            Files.deleteIfExists(gltf);
        }
    }

    private static List<Path> resolveCorpus() throws IOException {
        Path root = corpusRoot();
        if (root == null) return List.of();
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(Files::isRegularFile)
                    .filter(p -> {
                        String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
                        return name.endsWith(".glb") || name.endsWith(".gltf");
                    })
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
        }
    }

    private static Path corpusRoot() {
        String dir = System.getProperty(GoldenSnapshotTest.FIXTURES_PROP);
        if (dir == null || dir.isBlank()) return null;
        Path root = Path.of(dir);
        return Files.isDirectory(root) ? root : null;
    }
}
