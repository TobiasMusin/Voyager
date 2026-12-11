package io.github.tomusin.voyager.viewer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.hub.SceneSession;

/**
 * The viewer's draw list, exercised headless against the scene the hub produces. The fixture is the
 * one shipped inside the core artifact, so this test needs no external files and no display.
 */
class RenderSceneTest {

    private static final Path FIXTURE = Path.of("..", "core", "src", "main", "resources", "9.5",
            "CoffeeMaker.jt").toAbsolutePath().normalize();

    @BeforeAll
    static void fixtureIsShippedWithTheCoreArtifact() {
        assertTrue(Files.isRegularFile(FIXTURE), "missing " + FIXTURE);
    }

    /** Opens the fixture and projects it; the caller closes the snapshot when done. */
    private static RenderScene sceneOf(JtSnapshot snapshot) {
        return RenderScene.fromSession(SceneSession.of(snapshot));
    }

    @Test
    void mirrorsTheHubTreeAndLabelsEveryNode() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = sceneOf(snapshot);
            assertFalse(scene.roots().isEmpty(), "the fixture has no scene roots");

            for (RenderSceneNode root : scene.roots()) {
                assertSubtreeMirrorsTheHub(root);
            }

            RenderSceneNode first = scene.roots().getFirst();
            String expectedLabel = first.sourceNode().name() == null || first.sourceNode().name().isBlank()
                    ? first.nodeType() + " [" + first.objectId() + "]"
                    : first.sourceNode().name() + " [" + first.objectId() + "]";
            assertEquals(expectedLabel, first.label());
        }
    }

    private static void assertSubtreeMirrorsTheHub(RenderSceneNode node) {
        assertEquals(node.sourceNode().objectId(), node.objectId());
        assertEquals(node.sourceNode().nodeType(), node.nodeType());
        assertEquals(node.sourceNode().children().size(), node.children().size());
        for (RenderSceneNode child : node.children()) {
            assertSubtreeMirrorsTheHub(child);
        }
    }

    @Test
    void selectionMovesToOneNodeAtATime() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = sceneOf(snapshot);
            List<RenderSceneNode> nodes = scene.nodes();
            assertTrue(nodes.size() >= 2, "need at least two nodes to move selection");
            RenderSceneNode first = nodes.get(0);
            RenderSceneNode second = nodes.get(1);

            scene.select(first);
            scene.select(second);

            assertFalse(first.selected());
            assertTrue(second.selected());
            assertSame(second, scene.selectedNode());

            scene.select(null);
            assertFalse(second.selected());
            assertNull(scene.selectedNode());
        }
    }

    @Test
    void hidingANodePrunesItsWholeSubtreeFromTheDrawList() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = sceneOf(snapshot);
            List<RenderSceneNode> before = scene.visibleGeometryNodes();
            assertFalse(before.isEmpty(), "the fixture has no geometry");

            RenderSceneNode hidden = scene.roots().stream()
                    .filter(root -> !root.children().isEmpty())
                    .filter(root -> !drawnIn(subtreeOf(root), before).isEmpty())
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("no root whose subtree holds a mesh"));

            List<RenderSceneNode> subtree = subtreeOf(hidden);
            List<RenderSceneNode> pruned = drawnIn(subtree, before);
            assertFalse(pruned.isEmpty(), "the chosen subtree holds nothing to draw");

            hidden.setVisible(false);

            assertFalse(hidden.visible());
            List<RenderSceneNode> after = scene.visibleGeometryNodes();
            assertTrue(after.stream().noneMatch(subtree::contains),
                    "hiding a node still draws its descendants");
            assertEquals(before.size() - pruned.size(), after.size(),
                    "hiding a node changed the draw list outside its subtree");
        }
    }

    @Test
    void theDrawListOnlyHoldsNodesWithADecodedMesh() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = sceneOf(snapshot);
            List<RenderSceneNode> drawn = scene.visibleGeometryNodes();
            assertFalse(drawn.isEmpty(), "the fixture has no geometry");
            for (RenderSceneNode node : drawn) {
                assertTrue(node.hasGeometry());
                assertNotNull(node.mesh());
                assertTrue(node.mesh().vertexCount() > 0);
                assertEquals(node.mesh().positions().length, node.mesh().vertexCount() * 3);
                assertEquals(0, node.mesh().triangleIndices().length % 3);
            }
            long withMesh = scene.nodes().stream().filter(RenderSceneNode::hasGeometry).count();
            assertEquals(drawn.size(), withMesh, "nothing was hidden, so the draw list is every mesh");
        }
    }

    @Test
    void cyclesSelectionInTreeOrderAndTogglesTheSelectedNode() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = sceneOf(snapshot);
            List<RenderSceneNode> nodes = scene.nodes();

            scene.selectNext(1);
            assertSame(nodes.get(0), scene.selectedNode());
            scene.selectNext(1);
            assertSame(nodes.get(1), scene.selectedNode());

            scene.toggleSelectedVisibility();
            assertFalse(scene.selectedNode().visible());

            scene.selectNext(-1);
            assertSame(nodes.get(0), scene.selectedNode());

            scene.selectNext(-1);
            assertSame(nodes.getLast(), scene.selectedNode(), "selection wraps around the tree");
        }
    }

    private static List<RenderSceneNode> subtreeOf(RenderSceneNode node) {
        List<RenderSceneNode> out = new ArrayList<>();
        collect(node, out);
        return out;
    }

    private static List<RenderSceneNode> drawnIn(List<RenderSceneNode> subtree, List<RenderSceneNode> drawn) {
        return drawn.stream().filter(subtree::contains).toList();
    }

    private static void collect(RenderSceneNode node, List<RenderSceneNode> out) {
        out.add(node);
        for (RenderSceneNode child : node.children()) {
            collect(child, out);
        }
    }
}
