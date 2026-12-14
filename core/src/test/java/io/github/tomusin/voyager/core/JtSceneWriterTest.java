package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.tomusin.voyager.core.export.GltfExporter;
import io.github.tomusin.voyager.core.geometry.MeshView;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.segments.DataSegmentType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Proves that {@link JtSceneWriter} authors a readable JT file for a scene that never came from one.
 *
 * <p>The seed is the committed example fixture pushed through the glTF exporter and back in, which is
 * the only way to get a hub with no JT bytes behind it without a second repository of test files.
 *
 * <p>The reader turns every property atom and late-load atom into a node of its own, so a written file
 * comes back with more nodes and more roots than were planned. The assertions therefore hold to the
 * geometry, the bounds and the hierarchy, never to raw counts.
 */
final class JtSceneWriterTest {

    private static final Path EXAMPLE =
            Path.of("src/main/resources/example_block_jt10.3.jt").toAbsolutePath().normalize();

    /**
     * Written copies live under {@code target} so a memory-mapped read-back cannot block deleting them,
     * exactly as in {@link JtWriterTest}.
     */
    static Path scratchDir;

    @BeforeAll
    static void createScratchDir() throws IOException {
        scratchDir = Path.of("target", "jt-scene-writer-roundtrip").toAbsolutePath();
        Files.createDirectories(scratchDir);
    }

    @AfterAll
    static void clearScratchDir() {
        try (var files = Files.list(scratchDir)) {
            files.forEach(file -> {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException stillMapped) {
                    // The mapping is released when it is garbage collected; the build directory is disposable.
                }
            });
        } catch (IOException missing) {
            // Nothing to clean up.
        }
    }

    /** Exports the fixture to glTF and reads it back, giving a hub with no JT behind it. */
    private static Path importedGlb(String name) throws IOException {
        Path glb = scratchDir.resolve(name + ".glb");
        try (JtSnapshot jt = JtFile.open(EXAMPLE)) {
            GltfExporter.export(SceneSession.of(jt), glb, "finest");
        }
        return glb;
    }

    @Test
    void anImportedSceneRoundTripsThroughAnAuthoredJtFile() throws IOException {
        Path glb = importedGlb("block");
        Path target = scratchDir.resolve("block.jt");
        try (JtSnapshot imported = GltfFile.open(glb)) {
            assertTrue(!imported.isJtBacked(), "the seed must not be JT backed, or this proves nothing");
            JtSceneWriter.Result written = JtSceneWriter.writeSnapshot(imported, target);
            assertTrue(written.complete(), () -> "a mesh was left out: " + written.skipped());
            assertEquals(1, written.shapes(), "the fixture exports one mesh");
            assertTrue(written.bytes() > 0);
        }

        try (JtSnapshot back = JtFile.open(target)) {
            assertEquals(1, back.geometryCount(), "the geometry was not linked back to a node");
            NodeHandle shape = null;
            NodeHandle partition = null;
            for (NodeHandle node : back.nodes()) {
                if (node.hasGeometry()) {
                    shape = node;
                } else if ("PARTITION_NODE".equals(node.nodeType())) {
                    partition = node;
                }
            }
            assertNotNull(shape, "no node carries geometry");
            assertEquals("TRI_STRIP_SET_SHAPE_NODE_ELEMENT", shape.nodeType());
            MeshView mesh = shape.mesh();
            assertEquals(8, mesh.vertexCount(), "the coder stores one coordinate per welded vertex");
            assertEquals(12, mesh.triangleCount() / 3);
            assertEquals(24, mesh.normalCount(), "every corner keeps its authored normal");
            assertEquals(new BoundingBox(0f, 0f, 0f, 100f, 80f, 60f), shape.bounds());

            assertNotNull(partition, "a scene with roots needs a partition to hang them from");
            assertEquals(1, back.children(partition.id()).size(), "the shape node is not under the partition");
            assertTrue(back.segments().stream().anyMatch(row -> row.type() == DataSegmentType.SHAPE_LOD0),
                    "no shape segment in the table of contents");
        }
    }

    /**
     * The names in a written file are minted, not read, so unless they are derived from the scene two
     * exports of it would differ in every GUID and the output could not be diffed.
     */
    @Test
    void writingTheSameSceneTwiceGivesTheSameBytes() throws IOException {
        Path glb = importedGlb("stable");
        Path first = scratchDir.resolve("first.jt");
        Path second = scratchDir.resolve("second.jt");
        try (JtSnapshot imported = GltfFile.open(glb)) {
            JtSceneWriter.writeSnapshot(imported, first);
            JtSceneWriter.writeSnapshot(imported, second);
        }
        assertTrue(ArraysEquals(Files.readAllBytes(first), Files.readAllBytes(second)),
                "two exports of one scene differ");
    }

    private static boolean ArraysEquals(byte[] a, byte[] b) {
        if (a.length != b.length) {
            return false;
        }
        for (int i = 0; i < a.length; i++) {
            if (a[i] != b[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * The viewer saves through a session, whose edits are reversible deltas. A file has no "on top
     * of", so a written file has to carry the baked pose, not the delta.
     */
    @Test
    void aSessionEditIsBakedIntoTheWrittenFile() throws IOException {
        Path glb = importedGlb("edited");
        Path target = scratchDir.resolve("edited.jt");
        try (JtSnapshot imported = GltfFile.open(glb)) {
            SceneSession session = SceneSession.of(imported);
            NodeHandle shape = null;
            for (NodeHandle node : session.snapshot().nodes()) {
                if (node.hasGeometry()) {
                    shape = node;
                }
            }
            assertNotNull(shape);
            session.setTransform(shape.id(), Matrix4x4f.translation(5f, 0f, 0f));
            session.setHidden(imported.roots().get(0).id(), true);
            JtSceneWriter.Result written = JtSceneWriter.writeSnapshot(session, target);
            assertTrue(written.complete(), () -> "a mesh was left out: " + written.skipped());
        }

        try (JtSnapshot back = JtFile.open(target)) {
            NodeHandle shape = null;
            for (NodeHandle node : back.nodes()) {
                if (node.hasGeometry()) {
                    shape = node;
                }
            }
            assertNotNull(shape, "the geometry was lost");
            // A translation sits in m03: the matrix is stored column-major, so the shift is the
            // thirteenth slot, not the fourth.
            assertEquals(5f, shape.localTransform().m03(), 1e-5f, "the moved node did not come back moved");
            assertTrue(!shape.visible(), "the hidden root did not come back hidden");
        }
    }

    @Test
    void aMissingSceneOrTargetIsRefused() throws IOException {
        Path glb = importedGlb("empty");
        try (JtSnapshot imported = GltfFile.open(glb)) {
            assertThrows(IOException.class, () -> JtSceneWriter.writeSnapshot(imported, null));
            assertThrows(IOException.class, () -> JtSceneWriter.writeSnapshot((JtSnapshot) null,
                    scratchDir.resolve("never.jt")));
        }
    }

    /**
     * The reader inspects the last five bytes of the 80 byte version banner and reports a file as
     * possibly corrupted when they are not the terminator the format asks for. A short banner still
     * reads, so only a check against the bytes in the file catches it.
     */
    @Test
    void theWrittenBannerEndsWithTheTerminatorTheReaderExpects() throws IOException {
        Path glb = importedGlb("banner");
        Path target = scratchDir.resolve("banner.jt");
        try (JtSnapshot imported = GltfFile.open(glb)) {
            JtSceneWriter.writeSnapshot(imported, target);
        }
        byte[] head = Files.readAllBytes(target);
        assertEquals(80, JtSceneWriter.BANNER_BYTES, "the banner must fill the region the reader checks");
        assertEquals((byte) ' ', head[75]);
        assertEquals((byte) '\n', head[76]);
        assertEquals((byte) '\r', head[77]);
        assertEquals((byte) '\n', head[78]);
        assertEquals((byte) ' ', head[79]);
    }

    /**
     * The editor path keeps the original bytes for a mesh the coder cannot hold; an authored file has
     * nothing to fall back on, so a refusal has to be visible in the result rather than silently
     * shrinking the scene.
     */
    @Test
    void aRefusedMeshIsReportedRatherThanDropped() throws IOException {
        Path glb = importedGlb("reported");
        try (JtSnapshot imported = GltfFile.open(glb)) {
            JtSceneWriter.Result written = JtSceneWriter.writeSnapshot(imported,
                    scratchDir.resolve("reported.jt"));
            List<String> skipped = written.skipped();
            assertEquals(written.complete(), skipped.isEmpty());
            for (String refusal : skipped) {
                assertTrue(refusal.contains(":"), "a refusal should name the node it refused: " + refusal);
            }
        }
    }
}
