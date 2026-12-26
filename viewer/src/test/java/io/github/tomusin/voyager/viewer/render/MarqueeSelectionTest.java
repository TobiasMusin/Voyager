package io.github.tomusin.voyager.viewer.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.joml.Vector2f;

import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.Matrix4x4f;
import io.github.tomusin.voyager.core.render.CameraPose;
import io.github.tomusin.voyager.core.render.FramingMode;
import io.github.tomusin.voyager.core.render.MarqueeScope;
import io.github.tomusin.voyager.core.hub.RenderMesh;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.hub.SceneSession;

/**
 * The rubber band is a rectangle on the picture, so it is tested on the picture: hand-made squares at
 * known places, projected with the same camera the frame was drawn from, and no context needed.
 */
class MarqueeSelectionTest {

    private static final Path FIXTURE = Path.of("..", "core", "src", "main", "resources", "9.5",
            "CoffeeMaker.jt").toAbsolutePath().normalize();

    private static final int WIDTH = 800;
    private static final int HEIGHT = 600;

    /** Only the identity of a node matters to a marquee, so any few nodes of a real file will do. */
    private static JtSnapshot fixtureSnapshot;
    private static RenderSceneNode first;
    private static RenderSceneNode second;
    private static RenderSceneNode[] five;

    @BeforeAll
    static void openTheFixture() throws IOException {
        assertTrue(Files.isRegularFile(FIXTURE), "missing " + FIXTURE);
        fixtureSnapshot = JtFile.open(FIXTURE);
        List<RenderSceneNode> nodes = RenderScene.fromSession(SceneSession.of(fixtureSnapshot)).nodes();
        first = nodes.get(0);
        second = nodes.get(1);
        five = nodes.subList(0, 5).toArray(RenderSceneNode[]::new);
    }

    @AfterAll
    static void closeTheFixture() throws IOException {
        if (fixtureSnapshot != null) {
            fixtureSnapshot.close();
        }
    }

    /** A unit square centred on a point, in the z=0 plane. */
    private static RenderMesh squareAt(float cx, float cy) {
        return new RenderMesh(new float[] {
                cx - 0.5f, cy - 0.5f, 0, cx + 0.5f, cy - 0.5f, 0, cx + 0.5f, cy + 0.5f, 0,
                cx - 0.5f, cy + 0.5f, 0,
        }, new int[] {0, 1, 2, 0, 2, 3});
    }

    private static DrawList list(DrawList.Entry... entries) {
        DrawList.BoundingBox bounds = new DrawList.BoundingBox();
        for (DrawList.Entry entry : entries) {
            bounds.addAll(entry.mesh().positions(), entry.modelMatrix());
        }
        return DrawList.of(List.of(entries), bounds);
    }

    /** The camera a frame would use, which is the pose a query has to be measured against. */
    private static Camera framedOn(DrawList draw) {
        Camera camera = new Camera();
        camera.frame(draw.centerX(), draw.centerY(), draw.centerZ(), draw.extent(),
                draw.sizeX(), draw.sizeY(), draw.sizeZ());
        return camera;
    }

    private static Vector2f pixelOf(Camera camera, float x, float y, float z) {
        Vector2f pixel = camera.projectPoint(x, y, z, WIDTH, HEIGHT, new Vector2f());
        assertNotNull(pixel, "the point is off the picture");
        return pixel;
    }

    @Test
    void aRectangleAroundASquareSelectsItAndOneInTheGapBetweenTwoSelectsNothing() {
        DrawList draw = list(
                new DrawList.Entry(first, squareAt(-2.0f, 0.0f), false, Matrix4x4f.IDENTITY.storage()),
                new DrawList.Entry(second, squareAt(2.0f, 0.0f), false, Matrix4x4f.IDENTITY.storage()));
        Camera camera = framedOn(draw);

        Vector2f pixel = pixelOf(camera, -2.0f, 0.0f, 0.0f);
        assertEquals(List.of(first), MarqueeSelection.nodesWithin(draw, camera, WIDTH, HEIGHT,
                pixel.x - 20.0f, pixel.y - 20.0f, pixel.x + 20.0f, pixel.y + 20.0f, MarqueeScope.GROUPS));

        // The gap between the two squares is empty of geometry, and a band there must select nothing.
        Vector2f gap = pixelOf(camera, 0.0f, 0.0f, 0.0f);
        List<RenderSceneNode> none = MarqueeSelection.nodesWithin(draw, camera, WIDTH, HEIGHT,
                gap.x - 5.0f, gap.y - 5.0f, gap.x + 5.0f, gap.y + 5.0f, MarqueeScope.GROUPS);
        assertTrue(none.isEmpty(), "a band in the gap selects nothing: " + none);
    }

    @Test
    void aRectangleThatOnlyCatchesACornerStillSelectsTheNode() {
        DrawList draw = list(new DrawList.Entry(first, squareAt(0.0f, 0.0f), false, Matrix4x4f.IDENTITY.storage()));
        Camera camera = framedOn(draw);

        Vector2f ecke = pixelOf(camera, -0.5f, 0.5f, 0.0f);
        // A band whose bottom-right corner lands exactly on the square's top-left corner.
        assertEquals(List.of(first), MarqueeSelection.nodesWithin(draw, camera, WIDTH, HEIGHT,
                ecke.x - 60.0f, ecke.y - 60.0f, ecke.x, ecke.y, MarqueeScope.GROUPS));
    }

    @Test
    void aBandDrawnTheOtherWayRoundSelectsTheSameNodes() {
        DrawList draw = list(new DrawList.Entry(first, squareAt(0.0f, 0.0f), false, Matrix4x4f.IDENTITY.storage()));
        Camera camera = framedOn(draw);
        Vector2f pixel = pixelOf(camera, 0.0f, 0.0f, 0.0f);

        List<RenderSceneNode> vorwaerts = MarqueeSelection.nodesWithin(draw, camera, WIDTH, HEIGHT,
                pixel.x - 30.0f, pixel.y - 30.0f, pixel.x + 30.0f, pixel.y + 30.0f, MarqueeScope.GROUPS);
        List<RenderSceneNode> rueckwaerts = MarqueeSelection.nodesWithin(draw, camera, WIDTH, HEIGHT,
                pixel.x + 30.0f, pixel.y + 30.0f, pixel.x - 30.0f, pixel.y - 30.0f, MarqueeScope.GROUPS);
        assertEquals(vorwaerts, rueckwaerts);
        assertEquals(List.of(first), rueckwaerts);
    }

    @Test
    void anEmptyRectangleSelectsNothing() {
        DrawList draw = list(new DrawList.Entry(first, squareAt(0.0f, 0.0f), false, Matrix4x4f.IDENTITY.storage()));
        Camera camera = framedOn(draw);

        assertTrue(MarqueeSelection.nodesWithin(draw, camera, WIDTH, HEIGHT, 10, 10, 10, 40, MarqueeScope.GROUPS).isEmpty());
        assertTrue(MarqueeSelection.nodesWithin(draw, camera, WIDTH, HEIGHT, 10, 10, 40, 10, MarqueeScope.GROUPS).isEmpty());
        assertTrue(MarqueeSelection.nodesWithin(null, camera, WIDTH, HEIGHT, 0, 0, 100, 100,
                MarqueeScope.GROUPS).isEmpty());
    }

    @Test
    void aNodeWithoutGeometryIsNeverReported() {
        // A group node carries no mesh of its own; its entry is built from a child's geometry, and a
        // bare entry with an empty mesh must not be reported for a band that covers the whole screen.
        RenderMesh leer = new RenderMesh(new float[0], new int[0]);
        DrawList draw = DrawList.of(List.of(new DrawList.Entry(first, leer, false, Matrix4x4f.IDENTITY.storage())),
                new DrawList.BoundingBox());
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 1.0f);

        assertTrue(MarqueeSelection.nodesWithin(draw, camera, WIDTH, HEIGHT,
                0, 0, WIDTH, HEIGHT, MarqueeScope.GROUPS).isEmpty());
    }

    @Test
    void theProjectionAgreesWithThePixelThePickerUses() {
        DrawList draw = list(new DrawList.Entry(first, squareAt(0.0f, 0.0f), false, Matrix4x4f.IDENTITY.storage()));
        Camera camera = framedOn(draw);

        // The middle of the square has to pick, and it has to pick at the pixel projectPoint reports.
        Vector2f pixel = pixelOf(camera, 0.0f, 0.0f, 0.0f);
        assertSame(first, Picker.pickAt(draw, camera, WIDTH, HEIGHT,
                Math.round(pixel.x), Math.round(pixel.y)));
    }

    /**
     * The bug this guards: framing is learned, so measuring a band against the live camera re-framed
     * the picture it had just been asked about. The next band was then measured against pixels that no
     * longer matched what was on the screen, and a fit-to-visible model started selecting nothing after
     * a couple of drags.
     */
    @Test
    void aQueryLeavesTheCameraExactlyAsItFoundItAndAnswersTheSameTwice() {
        DrawList draw = list(
                new DrawList.Entry(first, squareAt(-2.0f, 0.0f), false, Matrix4x4f.IDENTITY.storage()),
                new DrawList.Entry(second, squareAt(2.0f, 0.0f), false, Matrix4x4f.IDENTITY.storage()));
        Camera camera = framedOn(draw);
        camera.setFramingMode(FramingMode.MANUAL);
        camera.movePivotBy(0.7f, -0.3f, 0.0f);
        camera.zoomBy(1.4f);
        CameraPose vorher = camera.pose();

        Vector2f pixel = pixelOf(camera, -2.0f, 0.0f, 0.0f);
        List<RenderSceneNode> erstes = MarqueeSelection.nodesWithin(draw, camera, WIDTH, HEIGHT,
                pixel.x - 20.0f, pixel.y - 20.0f, pixel.x + 20.0f, pixel.y + 20.0f, MarqueeScope.GROUPS);
        List<RenderSceneNode> zweites = MarqueeSelection.nodesWithin(draw, camera, WIDTH, HEIGHT,
                pixel.x - 20.0f, pixel.y - 20.0f, pixel.x + 20.0f, pixel.y + 20.0f, MarqueeScope.GROUPS);

        assertEquals(List.of(first), erstes);
        assertEquals(erstes, zweites, "the same band asked twice gives the same answer");
        assertEquals(vorher, camera.pose(), "measuring a band must not move the picture");
    }

    /**
     * The other half of the complaint: a band around one part of a spread-out model must report that
     * part and not the whole picture. It did report everything while the projection collapsed every
     * world point onto the middle of the picture, which left each part's pixel box a single point.
     */
    @Test
    void aSmallBandOnASpreadOutModelSelectsOnlyThePartsItCovers() {
        DrawList.Entry[] weiter = new DrawList.Entry[five.length];
        for (int i = 0; i < five.length; i++) {
            weiter[i] = new DrawList.Entry(five[i], squareAt((i - 2) * 50.0f, 0.0f), false,
                    Matrix4x4f.IDENTITY.storage());
        }
        DrawList draw = list(weiter);
        Camera camera = framedOn(draw);

        Vector2f pixel = pixelOf(camera, 50.0f, 0.0f, 0.0f);
        List<RenderSceneNode> hits = MarqueeSelection.nodesWithin(draw, camera, WIDTH, HEIGHT,
                pixel.x - 15.0f, pixel.y - 15.0f, pixel.x + 15.0f, pixel.y + 15.0f, MarqueeScope.GROUPS);
        assertEquals(List.of(five[3]), hits, "a small band answers with the part it covers");

        List<RenderSceneNode> alles = MarqueeSelection.nodesWithin(draw, camera, WIDTH, HEIGHT,
                0, 0, WIDTH, HEIGHT, MarqueeScope.GROUPS);
        assertEquals(5, alles.size(), "a band over the whole picture answers with every part");
    }

    /**
     * A group that carries geometry of its own is both an answer to "what did I ring?" and a way of
     * saying "all of these", which is why the default scope stops at the parts underneath it.
     */
    @Test
    void theDefaultScopeReportsThePartsUnderAGroupRatherThanTheGroup() {
        RenderSceneNode gruppe = null;
        RenderSceneNode blatt = null;
        for (RenderSceneNode node : RenderScene.fromSession(SceneSession.of(fixtureSnapshot)).nodes()) {
            if (gruppe == null && !node.children().isEmpty() && MarqueeScope.GROUPS.includes(node)
                    && !MarqueeScope.LEAVES.includes(node)) {
                gruppe = node;
            }
            if (blatt == null && MarqueeScope.LEAVES.includes(node)) {
                blatt = node;
            }
        }
        assertNotNull(gruppe, "the fixture has a group that heads geometry below it");
        assertNotNull(blatt, "the fixture has a part with nothing below it");

        DrawList draw = list(
                new DrawList.Entry(gruppe, squareAt(0.0f, 0.0f), false, Matrix4x4f.IDENTITY.storage()),
                new DrawList.Entry(blatt, squareAt(0.0f, 0.0f), false, Matrix4x4f.IDENTITY.storage()));
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 1.0f);

        assertEquals(List.of(gruppe, blatt), MarqueeSelection.nodesWithin(draw, camera, WIDTH, HEIGHT,
                0, 0, WIDTH, HEIGHT, MarqueeScope.GROUPS));
        assertEquals(List.of(blatt), MarqueeSelection.nodesWithin(draw, camera, WIDTH, HEIGHT,
                0, 0, WIDTH, HEIGHT, MarqueeScope.LEAVES));
    }

    /**
     * A "groups only" band answers with the group above what it covered, once, even though the group may
     * not be drawn at all.
     *
     * <p>A group with no geometry of its own has no entry in the draw list, so filtering the entries by
     * "is a group" would answer with nothing over an ordinary pile of parts. Asking each covered part
     * which group it sits in is what makes the setting usable, and two parts of one assembly must give
     * one answer rather than two.</p>
     */
    @Test
    void aGroupsOnlyBandAnswersWithTheGroupAboveThePartsItCovers() {
        RenderSceneNode gruppe = null;
        RenderSceneNode blatt = null;
        for (RenderSceneNode node : RenderScene.fromSession(SceneSession.of(fixtureSnapshot)).nodes()) {
            RenderSceneNode ueber = MarqueeScope.GROUPS_ONLY.groupOf(node);
            if (ueber != null && ueber != node) {
                gruppe = ueber;
                blatt = node;
                break;
            }
        }
        assertNotNull(gruppe, "the fixture has a part sitting under a group");

        DrawList beide = list(
                new DrawList.Entry(gruppe, squareAt(0.0f, 0.0f), false, Matrix4x4f.IDENTITY.storage()),
                new DrawList.Entry(blatt, squareAt(0.0f, 0.0f), false, Matrix4x4f.IDENTITY.storage()));
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 1.0f);

        assertEquals(List.of(gruppe), MarqueeSelection.nodesWithin(beide, camera, WIDTH, HEIGHT,
                0, 0, WIDTH, HEIGHT, MarqueeScope.GROUPS_ONLY));

        DrawList nurBlatt = list(new DrawList.Entry(blatt, squareAt(0.0f, 0.0f), false,
                Matrix4x4f.IDENTITY.storage()));
        assertEquals(List.of(gruppe), MarqueeSelection.nodesWithin(nurBlatt, camera, WIDTH, HEIGHT,
                0, 0, WIDTH, HEIGHT, MarqueeScope.GROUPS_ONLY),
                "a part with no group entry of its own still names its group");
        assertEquals(List.of(blatt), MarqueeSelection.nodesWithin(nurBlatt, camera, WIDTH, HEIGHT,
                0, 0, WIDTH, HEIGHT, MarqueeScope.GROUPS), "and the other scopes still answer with it");
    }
}
