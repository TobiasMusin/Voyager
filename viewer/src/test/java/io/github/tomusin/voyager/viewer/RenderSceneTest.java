package io.github.tomusin.voyager.viewer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.GltfFile;
import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.JtWriter;
import io.github.tomusin.voyager.core.Matrix4x4f;
import io.github.tomusin.voyager.core.NodeKind;
import io.github.tomusin.voyager.core.NodeMaterial;
import io.github.tomusin.voyager.core.export.GltfExporter;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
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
        // The display tree drops the attribute records hanging off a node and hangs an instanced
        // node's target under each instance, so the counts only agree once both rules are applied.
        int expected = 0;
        for (SceneSession.SceneNode sourceChild : node.sourceNode().children()) {
            if (sourceChild.kind() != NodeKind.ATTRIBUTE) {
                expected++;
            }
        }
        if (node.sourceNode().instanceTarget() != null) {
            expected++;
        }
        assertEquals(expected, node.children().size(), node.label() + " does not mirror the hub subtree");
        for (RenderSceneNode child : node.children()) {
            assertSubtreeMirrorsTheHub(child);
        }
    }

    @Test
    void theTreeHoldsTheAssemblyRatherThanEveryElementRecord() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = sceneOf(snapshot);
            // The reader makes a node out of every element record, which is thousands of property
            // atoms, materials and transform attributes beside the assembly. A tree shows the graph.
            assertEquals(1, scene.roots().size(), "the fixture is one assembly");
            assertTrue(scene.nodes().stream().noneMatch(node -> node.sourceNode().kind() == NodeKind.ATTRIBUTE),
                    "an attribute record was listed as a graph node");
            assertTrue(scene.nodes().size() < snapshot.nodeCount(),
                    "the tree lists as many rows as the file has elements");
        }
    }

    @Test
    void anInstancedPartDrawsUnderEveryInstanceThatPlacesIt() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = sceneOf(snapshot);
            List<RenderSceneNode> instances = scene.nodes().stream()
                    .filter(node -> node.sourceNode().isInstance())
                    .toList();
            assertFalse(instances.isEmpty(), "the fixture has no instances");

            boolean placed = false;
            for (RenderSceneNode instance : instances) {
                SceneSession.SceneNode target = instance.sourceNode().instanceTarget();
                assertNotNull(target, instance.label() + " is an instance with no target");
                RenderSceneNode shown = instance.children().stream()
                        .filter(child -> child.objectId() == target.objectId())
                        .findFirst()
                        .orElseThrow(() -> new AssertionError(instance.label() + " does not show its target"));
                assertEquals(instance.fileDisplayTransform(), shown.fileDisplayTransform(),
                        "the target does not inherit the instance's placement");
                if (!instance.fileDisplayTransform().isIdentity()) {
                    placed = true;
                }
            }
            assertTrue(placed, "no instance carries a placement, so the test proves nothing");

            // The part definition itself is not a second, unplaced copy of the part.
            List<Integer> instancedIds = instances.stream()
                    .map(node -> node.sourceNode().instanceTarget().objectId())
                    .toList();
            assertTrue(scene.roots().stream().noneMatch(root -> instancedIds.contains(root.objectId())),
                    "an instanced part definition is also shown as a root");
        }
    }

    /**
     * A JT file hangs the material off the instance rather than off the shape, and the shape carries
     * no colour of its own, so the part only has a colour because of where it is displayed.
     */
    @Test
    void anInstancedPartDrawsWithTheColourOfTheInstanceThatPlacesIt() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = sceneOf(snapshot);
            RenderSceneNode instance = scene.nodes().stream()
                    .filter(node -> node.objectId() == 2)
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("the fixture has no instance with object id 2"));

            NodeMaterial blue = instance.sourceNode().material();
            assertNotNull(blue, "the fixture's first instance carries no material");
            assertEquals(0.0f, blue.red(), 1e-6f);
            assertEquals(0.6f, blue.blue(), 1e-6f);
            assertEquals(0.3f, blue.alpha(), 1e-6f);
            assertEquals(blue, instance.material(), "the instance does not draw with its own colour");

            SceneSession.SceneNode target = instance.sourceNode().instanceTarget();
            RenderSceneNode part = instance.children().stream()
                    .filter(child -> child.objectId() == target.objectId())
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("the instance does not show its target"));
            assertNull(part.sourceNode().material(), "the part carries its own colour, so nothing was inherited");
            assertEquals(blue, part.material(), "the part did not inherit the colour of its instance");

            long colours = scene.nodes().stream().map(RenderSceneNode::material).distinct().count();
            assertTrue(colours > 1, "every node resolved to the same colour, so the tree is not carrying them");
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

    @Test
    void everyEditLivesOnTheSessionRatherThanTheViewerNode() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            SceneSession session = SceneSession.of(snapshot);
            RenderScene scene = RenderScene.fromSession(session);
            assertEquals(0, scene.editCount());

            RenderSceneNode node = scene.nodes().get(0);
            node.setVisible(false);

            assertTrue(node.hiddenByEdit(), "the hide was not recorded as an edit");
            assertEquals(1, scene.editCount(), "the session did not record the hide");
            assertTrue(session.isEditedHidden(node.sourceNode().id()), "the session lost the hide");
            assertSame(session, node.session());
        }
    }

    @Test
    void movingTheSelectedNodeStacksOnTopOfTheFilesTransform() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = sceneOf(snapshot);
            RenderSceneNode node = scene.nodes().get(0);
            Matrix4x4f fileTransform = node.sourceNode().fileWorldTransform();
            assertTrue(scene.modelTransform(node).equals(fileTransform),
                    "an unedited node should draw with the transform from the file");

            scene.select(node);
            scene.nudgeSelected(2.0f, 3.0f, -4.0f);

            assertEquals(1, scene.editCount());
            assertEquals(fileTransform, node.sourceNode().fileWorldTransform(),
                    "moving a node must not touch what the file said");
            Matrix4x4f moved = node.sourceNode().worldTransform();
            assertFalse(moved.equals(fileTransform), "the world transform did not move");
            assertEquals(moved, scene.modelTransform(node), "the draw transform is not the hub transform");

            // A second nudge composes onto the first rather than replacing it.
            scene.nudgeSelected(1.0f, 0.0f, 0.0f);
            assertEquals(1, scene.editCount(), "two nudges of one node are one edit");
            assertEquals(fileTransform.multiply(Matrix4x4f.translation(3.0f, 3.0f, -4.0f)),
                    node.sourceNode().worldTransform(), "the nudges did not stack");
        }
    }

    /**
     * The scene's orientation is a statement about the model, not about the file: it turns what is
     * drawn while leaving everything the file said - and therefore any export - exactly as it was.
     */
    @Test
    void turningTheSceneTurnsTheDrawTransformButNotTheFile() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = sceneOf(snapshot);
            RenderSceneNode node = scene.nodes().stream()
                    .filter(candidate -> candidate.mesh() != null)
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("the fixture has no geometry"));

            Matrix4x4f fileTransform = node.fileDisplayTransform();
            assertEquals(fileTransform, scene.modelTransform(node),
                    "with no orientation the scene draws what the file stores");

            scene.setOrientation(RenderScene.UpAxis.Z.orientation());

            assertEquals(RenderScene.UpAxis.Z.orientation().multiply(fileTransform), scene.modelTransform(node),
                    "the orientation is not applied above the transform from the file");
            assertEquals(fileTransform, node.fileDisplayTransform(),
                    "turning the view must not rewrite what the file said");
            assertEquals(fileTransform, node.sourceNode().fileWorldTransform(),
                    "turning the view must not rewrite the session");
        }
    }

    @Test
    void resettingANodeAndDiscardingEditsRestoresTheFile() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = sceneOf(snapshot);
            List<RenderSceneNode> nodes = scene.nodes();
            RenderSceneNode first = nodes.get(0);
            RenderSceneNode second = nodes.size() > 1 ? nodes.get(1) : first;

            scene.select(first);
            scene.nudgeSelected(5.0f, 0.0f, 0.0f);
            first.setVisible(false);
            if (second != first) {
                scene.select(second);
                scene.nudgeSelected(0.0f, 5.0f, 0.0f);
            }
            assertTrue(scene.editCount() >= 2, "expected an edit on each of two nodes");

            scene.select(first);
            scene.resetSelected();
            assertEquals(first.sourceNode().fileWorldTransform(), first.sourceNode().worldTransform(),
                    "resetting the node left a transform behind");
            assertTrue(first.visible(), "resetting a node should show it again");

            scene.discardAllEdits();
            assertEquals(0, scene.editCount(), "discarding left edits behind");
            for (RenderSceneNode node : nodes) {
                assertEquals(node.sourceNode().fileWorldTransform(), node.sourceNode().worldTransform(),
                        node.label() + " kept a transform edit");
            }
        }
    }

    @Test
    void aViewerEditSurvivesIntoTheWrittenJt() throws IOException {
        Path directory = Files.createTempDirectory("voyager-viewer-save");
        Path target = directory.resolve("edited.jt");
        try {
            int movedId;
            int hiddenId;
            Matrix4x4f expectedWorld;
            try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
                RenderScene scene = sceneOf(snapshot);
                RenderSceneNode moved = scene.nodes().stream().filter(RenderSceneNode::hasGeometry).findFirst()
                        .orElseThrow(() -> new AssertionError("the fixture has no geometry"));
                // A JT assembly is one root, so the node to hide has to be found deeper in the tree:
                // any subtree that draws something and does not hold the moved node will do.
                RenderSceneNode hidden = scene.nodes().stream()
                        .filter(node -> !node.children().isEmpty())
                        .filter(node -> !drawnIn(subtreeOf(node), scene.visibleGeometryNodes()).isEmpty())
                        .filter(node -> !subtreeOf(node).contains(moved))
                        .findFirst()
                        .orElseThrow(() -> new AssertionError("no subtree that holds a mesh and not the moved node"));

                expectedWorld = moved.sourceNode().worldTransform().multiply(Matrix4x4f.translation(10.0f, 0.0f,
                        0.0f));
                movedId = moved.objectId();
                hiddenId = hidden.objectId();

                scene.select(moved);
                scene.nudgeSelected(10.0f, 0.0f, 0.0f);
                hidden.setVisible(false);
                assertEquals(2, scene.editCount());

                JtWriter.writeHub(scene.sessions().get(0), target);
                assertTrue(Files.isRegularFile(target), "no file was written");
            }

            // A moved node gains a transform element, so the rebuilt file has one more node than the
            // source and the hub indices shift. Object ids are the stable handle across the round trip.
            try (JtSnapshot roundTrip = JtFile.open(target)) {
                SceneSession reloaded = SceneSession.of(roundTrip);
                SceneSession.SceneNode movedAgain = reloaded.byObjectId(movedId);
                SceneSession.SceneNode hiddenAgain = reloaded.byObjectId(hiddenId);
                assertNotNull(movedAgain, "the moved node is missing from the written file");
                assertNotNull(hiddenAgain, "the hidden node is missing from the written file");
                assertMatrixClose(expectedWorld, movedAgain.worldTransform(),
                        "the move did not reach the written file");
                assertFalse(hiddenAgain.visible(), "the hide did not reach the written file");
            }
        } finally {
            deleteQuietly(directory);
        }
    }

    /**
     * The save dialog picks the writer from the extension, so a scene that arrived as glTF can still
     * leave as a JT. The authored file has to reopen with the same geometry.
     */
    @Test
    void anImportedSceneSavesAsAJtFileWhenAskedForOne() throws IOException {
        Path directory = Files.createTempDirectory("voyager-viewer-gltf-save");
        Path glb = directory.resolve("scene.glb");
        Path target = directory.resolve("scene.jt");
        try {
            try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
                GltfExporter.export(SceneSession.of(snapshot), glb, "finest",
                        GltfExporter.NormalMode.NORMALIZED, GltfExporter.Format.GLB);
            }
            try (JtSnapshot imported = GltfFile.open(glb)) {
                assertFalse(imported.isJtBacked(), "a glb should not report as JT backed");
                SceneGraphWindow.writeScene(SceneSession.of(imported), target);
                assertTrue(Files.isRegularFile(target), "no jt written for the imported scene");
            }
            try (JtSnapshot written = JtFile.open(target)) {
                assertTrue(written.isJtBacked(), "the authored file is not JT backed");
                assertTrue(written.geometryCount() > 0, "the authored file holds no geometry");
            }
        } finally {
            deleteQuietly(directory);
        }
    }

    private static void assertMatrixClose(Matrix4x4f expected, Matrix4x4f actual, String message) {
        float[] want = expected.storage();
        float[] got = actual.storage();
        for (int i = 0; i < want.length; i++) {
            if (Math.abs(want[i] - got[i]) > 1e-5f) {
                fail(message + System.lineSeparator() + "expected " + expected + System.lineSeparator() + "actual  "
                        + actual);
            }
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            if (Files.isDirectory(path)) {
                try (var children = Files.list(path)) {
                    for (Path child : children.toList()) {
                        Files.deleteIfExists(child);
                    }
                }
            }
            Files.deleteIfExists(path);
        } catch (IOException stillMapped) {
            // Released when the mapping is garbage collected.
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
