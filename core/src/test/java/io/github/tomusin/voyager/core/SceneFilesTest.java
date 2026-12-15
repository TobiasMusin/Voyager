package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.SceneFiles;
import io.github.tomusin.voyager.core.hub.SceneSession;

/**
 * Where a save goes, and which writer a path selects. The dialogs stay in the UI modules, but the
 * rules below decide whether a save overwrites the file that is open or quietly writes the wrong
 * format, so they belong somewhere a test can reach.
 */
class SceneFilesTest {

    /**
     * A save has to land beside the source without replacing it, keeping the extension the source
     * used so the result still opens in the same tools.
     */
    @Test
    void aSaveIsAimedAwayFromTheFileThatIsOpen() {
        try (JtSnapshot snapshot = synthetic("Coffeemaker.jt", true)) {
            Path suggested = SceneFiles.suggestedTarget(SceneSession.of(snapshot));
            assertEquals(Path.of("Coffeemaker-edited.jt"), suggested.getFileName());
            assertFalse(suggested.equals(snapshot.path().toAbsolutePath()), "the save would overwrite the source");
        }
    }

    /**
     * A glTF import has no JT segments to rebuild, so offering it a {@code .jt} name would promise a
     * file the writer cannot produce faithfully. It is offered glTF instead.
     */
    @Test
    void anImportIsOfferedTheFormatItArrivedIn() {
        try (JtSnapshot snapshot = synthetic("bracket.glb", false)) {
            Path suggested = SceneFiles.suggestedTarget(SceneSession.of(snapshot));
            assertEquals("bracket-edited.glb", suggested.getFileName().toString());
        }
    }

    /** A scene read from nowhere has nowhere to save beside. */
    @Test
    void aSessionWithoutASourceHasNoSuggestedTarget() {
        try (JtSnapshot snapshot = new SnapshotBuilder().build(null, null, JtReadOptions.defaults())) {
            assertNull(SceneFiles.suggestedTarget(SceneSession.of(snapshot)));
        }
    }

    /**
     * The extension is the only thing a caller controls, and it decides which writer runs, so it has
     * to be read case-insensitively and without mistaking a nameless file for a JT.
     */
    @Test
    void theExtensionDecidesTheWriter() {
        assertTrue(SceneFiles.isJt(Path.of("out.jt")));
        assertTrue(SceneFiles.isJt(Path.of("/tmp/A.B.JT")));
        assertFalse(SceneFiles.isJt(Path.of("out.glb")));
        assertFalse(SceneFiles.isJt(Path.of("jt")));
    }

    /**
     * The same session saved under two extensions has to come back as two different files: the JT
     * keeps its segments and reads as a JT again, the glTF is authored from scratch. This is the only
     * place the choice of writer is made, and getting it wrong produces a file that opens empty.
     */
    @Test
    void theSameSessionSavesAsEitherFormat() throws Exception {
        Path fixture = Path.of("src", "main", "resources", "example_block_jt10.3.jt").toAbsolutePath();
        Path asJt = scratchFile("saved.JT");
        Path asGlb = scratchFile("saved.glb");
        try (JtSnapshot snapshot = JtFile.open(fixture)) {
            SceneSession session = SceneSession.of(snapshot);
            RenderScene scene = RenderScene.fromSession(session);
            scene.select(scene.nodes().stream().filter(node -> node.hasGeometry()).findFirst().orElseThrow());
            scene.toggleSelectedVisibility();

            SceneFiles.write(session, asJt);
            SceneFiles.write(session, asGlb);
            assertTrue(asJt.toFile().length() > 0, "the JT save produced an empty file");
            assertTrue(asGlb.toFile().length() > 0, "the glTF save produced an empty file");
        }
        try (JtSnapshot back = JtFile.open(asJt)) {
            assertTrue(back.isJtBacked(), "the JT save did not come back as a JT");
            int hidden = 0;
            for (NodeHandle node : back.nodes()) {
                if (!node.visible()) {
                    hidden++;
                }
            }
            assertTrue(hidden > 0, "the hide was lost through the JT save");
        } finally {
            deleteQuietly(asJt);
        }
        try (JtSnapshot back = GltfFile.open(asGlb)) {
            assertFalse(back.isJtBacked(), "the glTF save was mistaken for a JT");
            assertTrue(back.nodeCount() > 0, "the glTF save came back empty");
        } finally {
            deleteQuietly(asGlb);
        }
    }

    /**
     * A written JT stays mapped until the snapshot is garbage collected, so the scratch files go in
     * the build directory and are removed best-effort rather than through a temp dir JUnit insists on
     * deleting.
     */
    private static Path scratchFile(String name) throws IOException {
        Path dir = Path.of("target", "scene-files-roundtrip").toAbsolutePath();
        Files.createDirectories(dir);
        return dir.resolve(name);
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException stillMapped) {
            // Released when the mapping is garbage collected, and swept by the next build.
        }
    }

    /** Root (1) over a shape (3); enough structure to prove a tree survived a write. */
    private static JtSnapshot synthetic(String fileName, boolean jtBacked) {
        SnapshotBuilder builder = new SnapshotBuilder();
        int root = builder.addNode(1, NodeKind.ASSEMBLY, "root", "GROUP_NODE_ELEMENT", "g1", null, null);
        builder.addNode(3, NodeKind.SHAPE, "block", "TRI_STRIP_SET_SHAPE_NODE_ELEMENT", "g3", null, null);
        builder.linkChildren(root, new int[] { 3 });
        builder.setRoots(new int[] { 1 });
        if (jtBacked) {
            builder.markJtBacked();
        }
        return builder.build(Path.of(fileName), null, JtReadOptions.defaults());
    }
}
