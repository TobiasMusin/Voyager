package io.github.tomusin.voyager.viewer.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import io.github.tomusin.voyager.core.Matrix4x4f;
import io.github.tomusin.voyager.core.NodeMaterial;
import io.github.tomusin.voyager.core.Units;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.core.hub.RenderMesh;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;

/**
 * The draw list is the seam between the scene model and OpenGL, so it is exercised with no context
 * and no display: the same path an embedding host runs before its widget is realized.
 */
class DrawListTest {

    private static final Path FIXTURE = Path.of("..", "core", "src", "main", "resources", "9.5",
            "CoffeeMaker.jt").toAbsolutePath().normalize();

    private static final float[] IDENTITY = Matrix4x4f.IDENTITY.storage();

    @BeforeAll
    static void fixtureIsShippedWithTheCoreArtifact() {
        assertTrue(Files.isRegularFile(FIXTURE), "missing " + FIXTURE);
    }

    @Test
    void hiddenNodesLeaveTheDrawListButStillHoldTheCamera() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            DrawList before = DrawList.from(scene);
            assertFalse(before.entries().isEmpty(), "the fixture has no geometry");
            assertEquals(scene.nodes().stream().filter(node -> node.mesh() != null && node.visible()).count(),
                    before.entries().size(), "the draw list is not the visible geometry");

            RenderSceneNode hidden = scene.roots().stream()
                    .filter(root -> !subtreeOf(root).stream().filter(node -> node.mesh() != null).toList().isEmpty())
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("no root whose subtree holds a mesh"));
            List<RenderSceneNode> subtree = subtreeOf(hidden);
            int drawnBefore = (int) before.entries().stream().filter(entry -> subtree.contains(entry.node())).count();
            assertTrue(drawnBefore > 0, "the chosen subtree holds nothing to draw");

            hidden.setVisible(false);
            DrawList after = DrawList.from(scene);

            assertEquals(before.entries().size() - drawnBefore, after.entries().size(),
                    "hiding a node changed the draw list outside its subtree");
            // The bounds cover hidden nodes too, so hiding geometry never jumps the camera.
            assertEquals(before.centerX(), after.centerX(), 1e-5f);
            assertEquals(before.centerY(), after.centerY(), 1e-5f);
            assertEquals(before.centerZ(), after.centerZ(), 1e-5f);
            assertEquals(before.extent(), after.extent(), 1e-5f);
        }
    }

    @Test
    void anEmptySceneStillGetsANonZeroExtent() {
        DrawList empty = DrawList.of(List.of(), new DrawList.BoundingBox());
        assertTrue(empty.entries().isEmpty());
        assertEquals(DrawList.MINIMUM_EXTENT, empty.extent());
        assertEquals(0.0f, empty.centerX());
    }

    @Test
    void aFlatPartStillGetsANonZeroExtent() {
        DrawList.BoundingBox bounds = new DrawList.BoundingBox();
        bounds.addAll(new float[] {0.0f, 0.0f, 0.0f, 4.0f, 0.0f, 0.0f, 4.0f, 0.0f, 3.0f}, IDENTITY);
        DrawList flat = DrawList.of(List.of(), bounds);
        assertEquals(4.0f, flat.extent(), 1e-5f);
        assertEquals(0.0f, flat.centerY(), 1e-5f);
    }

    @Test
    void theBoundingBoxFollowsTheModelMatrix() {
        DrawList.BoundingBox bounds = new DrawList.BoundingBox();
        bounds.addAll(new float[] {-1.0f, -1.0f, -1.0f, 1.0f, 1.0f, 1.0f},
                Matrix4x4f.translation(10.0f, -2.0f, 5.0f).storage());
        assertEquals(10.0f, bounds.centerX(), 1e-5f);
        assertEquals(-2.0f, bounds.centerY(), 1e-5f);
        assertEquals(5.0f, bounds.centerZ(), 1e-5f);
        assertEquals(2.0f, bounds.extent(), 1e-5f);
    }

    @Test
    void nonFiniteVerticesNeverDecideWhereTheCameraSits() {
        DrawList.BoundingBox bounds = new DrawList.BoundingBox();
        bounds.addAll(new float[] {0.0f, 0.0f, 0.0f, Float.NaN, 1.0f, 0.0f, Float.POSITIVE_INFINITY, 0.0f, 0.0f},
                IDENTITY);
        assertFalse(bounds.isEmpty());
        assertEquals(0.0f, bounds.extent(), 1e-6f);
    }

    /**
     * The colour travels with the entry rather than with the mesh: one shape instanced in two places
     * is uploaded once but has to draw twice in different colours.
     */
    @Test
    void eachEntryCarriesTheColourOfTheNodeItDraws() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            DrawList list = DrawList.from(scene);
            assertFalse(list.entries().isEmpty(), "the fixture has no geometry");

            assertTrue(list.entries().stream().anyMatch(entry -> entry.translucent()),
                    "the fixture's translucent parts reached the draw list as opaque");
            assertTrue(list.entries().stream().anyMatch(entry -> entry.rgba()[2] > 0.5f && entry.rgba()[0] < 0.1f),
                    "no entry drew with the fixture's blue");
            assertTrue(list.entries().stream()
                    .map(entry -> java.util.Arrays.toString(entry.rgba())).distinct().count() > 1,
                    "every entry carries the same colour");
            assertTrue(list.entries().stream().noneMatch(entry -> java.util.Arrays.equals(entry.rgba(),
                    DrawList.DEFAULT_RGBA)), "a part reached the driver still wearing the fallback grey");
        }
    }

    /**
     * The reflection travels with the entry too, and it is the scene's answer rather than the node's:
     * a part whose file states nothing still has to be drawn with a consistent response, and the scene
     * is the place that fills in the fallback.
     */
    @Test
    void eachEntryCarriesTheReflectionOfTheNodeItDraws() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            DrawList list = DrawList.from(scene);

            assertTrue(list.entries().stream().allMatch(entry -> entry.shading() != null
                            && entry.shading().length == 10),
                    "an entry reached the driver with no reflection to upload");
            assertTrue(list.entries().stream()
                    .map(entry -> java.util.Arrays.toString(entry.shading())).distinct().count() > 1,
                    "every entry carries the same reflection, so the file's factors were dropped");
            // The fixture's exponent is 15, not the 72 the shader used to hardcode.
            assertTrue(list.entries().stream().anyMatch(entry -> entry.shading()[9] == 15.0f),
                    "no entry carried the shininess the file authored");
            for (DrawList.Entry entry : list.entries()) {
                assertTrue(java.util.Arrays.equals(entry.shading(),
                                scene.shadingFor(entry.node()).toFloatArray()),
                        "the entry's reflection is not the scene's answer for that node");
            }
        }
    }

    /**
     * A caller with no scene behind it - the standalone demo, a test - passes bare coordinate arrays and
     * names no reflection. Such an entry still has to upload something, or the shader's uniform keeps
     * the driver's zeros and the part draws black.
     */
    @Test
    void anEntryWithoutASceneStillCarriesAReflection() {
        DrawList.Entry bare = new DrawList.Entry(null, new RenderMesh(new float[] {0.0f, 0.0f, 0.0f},
                new int[0]), false, IDENTITY);
        assertTrue(java.util.Arrays.equals(bare.shading(), DrawList.DEFAULT_SHADING),
                "a bare entry got no reflection to upload");

        DrawList.Entry coloured = new DrawList.Entry(null, new RenderMesh(new float[] {0.0f, 0.0f, 0.0f},
                new int[0]), false, IDENTITY, new float[] {0.1f, 0.2f, 0.3f, 1.0f});
        assertTrue(java.util.Arrays.equals(coloured.shading(), DrawList.DEFAULT_SHADING),
                "naming a colour but not a reflection left the reflection unset");
    }

    /**
     * A host repaints through the scene, so the override - not the file's attribute - is what has to
     * reach the entry the driver uploads.
     */
    @Test
    void anOverrideInTheSceneReachesTheEntry() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            RenderSceneNode node = scene.nodes().stream()
                    .filter(part -> part.mesh() != null && part.visible())
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("the fixture has nothing to draw"));
            NodeMaterial override = new NodeMaterial(0.05f, 0.95f, 0.05f, 0.5f);

            scene.setMaterial(node, override);
            DrawList list = DrawList.from(scene);

            DrawList.Entry entry = list.entries().stream()
                    .filter(candidate -> candidate.node() == node)
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("the repainted node left the draw list"));
            assertEquals(0.05f, entry.rgba()[0], 1e-5f);
            assertEquals(0.95f, entry.rgba()[1], 1e-5f);
            assertTrue(entry.translucent(), "a see-through override still drew as opaque");

            scene.clearMaterial(node);
            DrawList restored = DrawList.from(scene);
            DrawList.Entry again = restored.entries().stream()
                    .filter(candidate -> candidate.node() == node)
                    .findFirst()
                    .orElseThrow();
            assertTrue(java.util.Arrays.equals(node.material().rgba(), again.rgba()),
                    "clearing the override did not bring the file's colour back");
        }
    }

    @Test
    void meshesAreDistinctByIdentityRatherThanByContent() {
        RenderMesh shared = new RenderMesh(new float[] {0.0f, 0.0f, 0.0f}, new int[0]);
        RenderMesh sameContent = new RenderMesh(new float[] {0.0f, 0.0f, 0.0f}, new int[0]);
        DrawList list = DrawList.of(List.of(
                new DrawList.Entry(null, shared, false, IDENTITY),
                new DrawList.Entry(null, shared, false, IDENTITY),
                new DrawList.Entry(null, sameContent, false, IDENTITY)), new DrawList.BoundingBox());
        assertEquals(2, list.meshes().size(), "two arrays with equal content are still two uploads");
    }

    @Test
    void theBoxKeepsItsShapeRatherThanCollapsingToItsLongestSide() {
        DrawList.BoundingBox bounds = new DrawList.BoundingBox();
        bounds.addAll(new float[] {0.0f, 0.0f, 0.0f, 4.0f, 0.0f, 0.0f, 0.0f, 12.0f, 0.0f, 0.0f, 0.0f, 6.0f},
                IDENTITY);
        DrawList list = DrawList.of(List.of(), bounds);

        assertEquals(12.0f, list.extent(), "the extent stays the longest side, which sets the camera scale");
        assertEquals(4.0f, list.sizeX(), 1e-5f);
        assertEquals(12.0f, list.sizeY(), 1e-5f);
        assertEquals(6.0f, list.sizeZ(), 1e-5f);
    }

    /**
     * The camera frames the draw list, so the scene's orientation has to reach the bounds or a turned
     * model would be framed for the way it used to stand.
     */
    @Test
    void theBoundsFollowTheScenesOrientation() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            DrawList upright = DrawList.from(scene);
            assertTrue(upright.sizeY() > upright.sizeZ(),
                    "the fixture is tall in y, which is what makes the test worth running");

            scene.setOrientation(RenderScene.UpAxis.Z.orientation());
            DrawList turned = DrawList.from(scene);

            assertEquals(upright.sizeZ(), turned.sizeY(), 1e-3f,
                    "turning Z up has to move the file's z extent onto the screen's y");
            assertEquals(upright.sizeY(), turned.sizeZ(), 1e-3f);
            assertEquals(upright.sizeX(), turned.sizeX(), 1e-3f);
            assertEquals(upright.extent(), turned.extent(), 1e-3f, "the camera scale must not drift");

            scene.setOrientation(RenderScene.UpAxis.NEGATIVE_Y.orientation());
            DrawList flipped = DrawList.from(scene);
            assertEquals(-upright.centerY(), flipped.centerY(), 1e-3f, "flipping moves the centre off the top");
        }
    }

    /**
     * The camera frames the draw list, so the scene's scale has to reach the bounds or a model shown
     * in metres would be framed as if it were millimetres.
     */
    @Test
    void theBoundsFollowTheScenesScale() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            DrawList asFile = DrawList.from(scene);

            scene.setModelScale(Units.METRE.factorTo(Units.MILLIMETRE));
            DrawList scaled = DrawList.from(scene);

            assertEquals(1000.0f * asFile.extent(), scaled.extent(), 1e-2f,
                    "the camera scale must follow the unit the model is shown in");
            assertEquals(1000.0f * asFile.centerX(), scaled.centerX(), 1e-2f);
            assertEquals(1000.0f * asFile.sizeY(), scaled.sizeY(), 1e-2f);
        }
    }

    @Test
    void shaderConstantsAreBakedIntoTheSource() {
        DrawList list = new DrawList(List.of(), 1.5f, -2.5f, 3.0f, 40.0f);
        String substituted = Renderer.substituteShaderConstants("%CX% %CY% %CZ% %EXT%", list);
        assertEquals("1.5 -2.5 3.0 40.0", substituted);
    }

    /**
     * A zoom-to-selection measures one subtree, so the union has to stop at its edges. Measuring the
     * whole scene instead would leave the picture unchanged, which is the failure a user notices as
     * "nothing happened".
     */
    @Test
    void boundsOfASubtreeExcludeEverythingAboveAndBesideIt() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            DrawList whole = DrawList.from(scene);
            RenderSceneNode root = scene.roots().get(0);
            List<RenderSceneNode> withGeometry = subtreeOf(root).stream()
                    .filter(node -> node.mesh() != null)
                    .toList();
            assertTrue(withGeometry.size() > 1, "the fixture has no subtree worth selecting");

            DrawList.BoundingBox all = DrawList.boundsOf(root);
            assertFalse(all.isEmpty());
            assertEquals(whole.extent(), all.extent(), 1e-3f, "the root's box is not the scene's box");

            RenderSceneNode leaf = withGeometry.get(withGeometry.size() - 1);
            DrawList.BoundingBox small = DrawList.boundsOf(leaf);
            assertTrue(small.extent() < all.extent(), "a leaf's box is as large as the assembly's");
            assertTrue(small.extent() > 0.0f, "a node with geometry measured as nothing");
        }
    }

    /**
     * Hiding a bolt should not change how much of the assembly a fit shows, so the subtree box counts
     * hidden descendants exactly as {@link DrawList#from(RenderScene)} does.
     */
    @Test
    void boundsOfASubtreeStillCountHiddenDescendants() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            RenderSceneNode root = scene.roots().get(0);
            DrawList.BoundingBox before = DrawList.boundsOf(root);

            root.setVisible(false);
            DrawList.BoundingBox after = DrawList.boundsOf(root);

            assertEquals(before.extent(), after.extent(), 1e-5f);
            assertEquals(before.centerX(), after.centerX(), 1e-5f);
            assertTrue(DrawList.from(scene).entries().stream()
                    .noneMatch(entry -> subtreeOf(root).contains(entry.node())),
                    "hiding the root left its geometry on the draw list");
        }
    }

    /**
     * A fit frames where a part actually draws, so a move the user made has to reach the box. If the
     * file's matrix were used instead, the camera would look at where the part used to be.
     *
     * <p>A nudge is stated in the part's own axes, so the expected shift is the nudge vector pushed
     * through the transform the part had before it moved.</p>
     */
    @Test
    void boundsOfASubtreeFollowTheViewersMove() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            RenderSceneNode root = scene.roots().get(0);
            List<RenderSceneNode> withGeometry = subtreeOf(root).stream()
                    .filter(node -> node.mesh() != null)
                    .toList();
            RenderSceneNode leaf = withGeometry.get(withGeometry.size() - 1);

            DrawList.BoundingBox before = DrawList.boundsOf(leaf);
            float[] whereItStands = leaf.modelTransform().storage();

            scene.select(leaf);
            scene.nudgeSelected(25.0f, -10.0f, 4.0f);
            DrawList.BoundingBox moved = DrawList.boundsOf(leaf);

            // Column-major, and the translation column is dropped: a nudge is a direction, not a point.
            float shiftX = whereItStands[0] * 25.0f + whereItStands[4] * -10.0f + whereItStands[8] * 4.0f;
            float shiftY = whereItStands[1] * 25.0f + whereItStands[5] * -10.0f + whereItStands[9] * 4.0f;
            float shiftZ = whereItStands[2] * 25.0f + whereItStands[6] * -10.0f + whereItStands[10] * 4.0f;
            assertTrue(Math.abs(shiftX) + Math.abs(shiftY) + Math.abs(shiftZ) > 1.0f,
                    "the chosen part is not moved by this nudge, so the test proves nothing");

            assertEquals(before.centerX() + shiftX, moved.centerX(), 1e-3f);
            assertEquals(before.centerY() + shiftY, moved.centerY(), 1e-3f);
            assertEquals(before.centerZ() + shiftZ, moved.centerZ(), 1e-3f);
            assertEquals(before.extent(), moved.extent(), 1e-3f, "a slide must not resize the box");
        }
    }

    @Test
    void boundsOfNothingAreEmptyRatherThanZeroSizedAtTheOrigin() {
        assertTrue(DrawList.boundsOf(null).isEmpty());
    }

    /**
     * Picking an assembly row in a tree has to light up what is under it. The assembly itself has no
     * mesh, so a highlight that only follows the picked node would draw the old flat picture and read
     * as a click that did nothing.
     */
    @Test
    void selectingAGroupHighlightsEveryPartItDraws() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            RenderSceneNode group = groupWithGeometry(scene);
            List<RenderSceneNode> parts = new ArrayList<>();
            collectDrawers(group, parts);
            assertTrue(parts.size() > 1, "the chosen group draws only one part, so the test proves nothing");

            scene.select(group);
            DrawList frame = DrawList.from(scene);
            for (RenderSceneNode part : parts) {
                assertTrue(highlighted(frame, part), "a part under the selected group is not highlighted");
            }
            long lit = frame.entries().stream().filter(DrawList.Entry::selected).count();
            assertEquals(parts.size(), lit, "the highlight reached outside the selected subtree");
        }
    }

    /** A part picked directly still highlights, and nothing else does. */
    @Test
    void selectingOnePartHighlightsOnlyThatPart() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            RenderSceneNode part = scene.nodes().stream().filter(node -> node.mesh() != null)
                    .findFirst().orElseThrow();

            scene.select(part);
            DrawList frame = DrawList.from(scene);
            assertEquals(1, frame.entries().stream().filter(DrawList.Entry::selected).count());
            assertTrue(highlighted(frame, part));
        }
    }

    /**
     * Dropping the selection has to put the picture back. A highlight set that outlives the selection
     * would leave parts orange after the user clicked empty space.
     */
    @Test
    void clearingTheSelectionEndsTheHighlight() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            RenderSceneNode group = groupWithGeometry(scene);

            scene.select(group);
            assertTrue(DrawList.from(scene).entries().stream().anyMatch(DrawList.Entry::selected),
                    "the group highlighted nothing to begin with");

            scene.clearSelection();
            assertTrue(DrawList.from(scene).entries().stream().noneMatch(DrawList.Entry::selected),
                    "parts stayed highlighted after the selection was cleared");
            assertTrue(scene.highlightedNodes().isEmpty());
        }
    }

    /**
     * A part selected alongside its own assembly draws once. Two entries for one mesh would blend the
     * highlight over itself and move the part twice in a drag.
     */
    @Test
    void aPartUnderTwoSelectedAncestorsHighlightsOnce() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            RenderSceneNode group = groupWithGeometry(scene);
            RenderSceneNode part = group.children().stream()
                    .flatMap(child -> subtreeOf(child).stream())
                    .filter(node -> node.mesh() != null)
                    .findFirst().orElseThrow();

            scene.setSelection(List.of(group, part));
            DrawList frame = DrawList.from(scene);
            assertEquals(1, frame.entries().stream().filter(entry -> entry.node() == part).count(),
                    "the part is drawn twice");
            assertEquals(scene.highlightedNodes().size(),
                    frame.entries().stream().filter(DrawList.Entry::selected).count());
        }
    }

    /** The first node with no mesh of its own that has more than one element drawing under it. */
    private static RenderSceneNode groupWithGeometry(RenderScene scene) {
        for (RenderSceneNode node : scene.nodes()) {
            if (node.mesh() != null) {
                continue;
            }
            List<RenderSceneNode> parts = new ArrayList<>();
            collectDrawers(node, parts);
            if (parts.size() > 1) {
                return node;
            }
        }
        throw new AssertionError("the fixture has no assembly drawing more than one part");
    }

    private static boolean highlighted(DrawList frame, RenderSceneNode node) {
        return frame.entries().stream().anyMatch(entry -> entry.node() == node && entry.selected());
    }

    private static void collectDrawers(RenderSceneNode node, List<RenderSceneNode> out) {
        for (RenderSceneNode child : node.children()) {
            if (child.mesh() != null) {
                out.add(child);
            }
            collectDrawers(child, out);
        }
    }

    private static List<RenderSceneNode> subtreeOf(RenderSceneNode node) {
        List<RenderSceneNode> out = new ArrayList<>();
        collect(node, out);
        return out;
    }

    private static void collect(RenderSceneNode node, List<RenderSceneNode> out) {
        out.add(node);
        for (RenderSceneNode child : node.children()) {
            collect(child, out);
        }
    }
}
