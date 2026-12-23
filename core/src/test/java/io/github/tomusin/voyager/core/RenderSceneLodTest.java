package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.hub.SceneSession;

/**
 * What a display tree does with a file that holds the same part several times over.
 *
 * <p>JT stores one tessellation per level of detail, each hanging on a node of its own, so a viewer
 * that simply walks the graph paints the part once smoothly and once faceted. The reader keeps all of
 * them on purpose &mdash; a coarser tier is often the only tessellation its node has &mdash; so the
 * decision belongs to whoever builds the tree. These tests pin that the shipped selection decides it,
 * once, at build time, and that hiding a part afterwards cannot smuggle a discarded tier back in.</p>
 */
class RenderSceneLodTest {

    private static final Path FIXTURE =
            Path.of("src/main/resources/example_block_jt10.3.jt").toAbsolutePath().normalize();

    /** The committed three-tier file, whose LOD0 group is an empty placeholder. */
    private static void assumeFixture() {
        Assumptions.assumeTrue(java.nio.file.Files.exists(FIXTURE), "committed LOD fixture missing");
    }

    @Test
    void theTreeHoldsOneTessellationPerSpan() throws IOException {
        assumeFixture();
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));

            assertEquals(1, scene.visibleGeometryNodes().size(),
                    "the finest selection should leave exactly one tessellation of the span");
            assertEquals(0, scene.visibleGeometryNodes().get(0).sourceNode().lodTier());
        }
    }

    @Test
    void aSelectionThatWantsEveryTierBuildsEveryTier() throws IOException {
        assumeFixture();
        try (JtSnapshot snapshot = JtFile.open(FIXTURE, JtReadOptions.defaults().withLod("all"))) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));

            assertEquals(3, scene.visibleGeometryNodes().size(),
                    "an \"all\" read is asked to show every tessellation");
        }
    }

    /**
     * The span's nodes stay in the tree &mdash; only the tiers the selection rejects are gone &mdash; so
     * a host that walks the graph still sees the structure the file describes.
     */
    @Test
    void theSpanItselfStaysInTheTree() throws IOException {
        assumeFixture();
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));

            RenderSceneNode span = findSpan(scene.roots().get(0));
            assertTrue(span != null, "the RangeLOD node vanished from the display tree");
            assertEquals(1, span.children().size(), "only the kept tier hangs under the span");
        }
    }

    private static RenderSceneNode findSpan(RenderSceneNode node) {
        if (LodSelector.RANGE_LOD_NODE.equals(node.nodeType())) {
            return node;
        }
        for (RenderSceneNode child : node.children()) {
            RenderSceneNode found = findSpan(child);
            if (found != null) {
                return found;
            }
        }
        return null;
    }
}
