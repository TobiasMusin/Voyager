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
