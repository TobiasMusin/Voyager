package io.github.tomusin.voyager.viewer.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.Matrix4x4f;
import io.github.tomusin.voyager.core.hub.RenderMesh;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.core.render.Projection;

/**
 * Picking is the reverse of drawing, so it is tested the same way drawing is: with no context and no
 * display. The geometry here is a hand-made square so the expected pixel is exact; the fixture is
 * used once, to show a real file picks a real node.
 */
class PickerTest {

    private static final Path FIXTURE = Path.of("..", "core", "src", "main", "resources", "9.5",
            "CoffeeMaker.jt").toAbsolutePath().normalize();

    private static final int WIDTH = 800;
    private static final int HEIGHT = 600;

    /**
     * Kept open for the whole test so the nodes handed to the picker stay attached to a live
     * snapshot; the picker only compares their identity, but a closed file is a needless trap.
     */
    private static JtSnapshot fixtureSnapshot;

    @BeforeAll
    static void openTheFixture() throws IOException {
        assertTrue(Files.isRegularFile(FIXTURE), "missing " + FIXTURE);
        fixtureSnapshot = JtFile.open(FIXTURE);
    }

    @AfterAll
    static void closeTheFixture() throws IOException {
        if (fixtureSnapshot != null) {
            fixtureSnapshot.close();
        }
    }

    /** A square from -1..1 in x and y at z=0, as two triangles. */
    private static RenderMesh squareAtOrigin() {
        return new RenderMesh(
                new float[] {-1, -1, 0, 1, -1, 0, 1, 1, 0, -1, 1, 0},
                new int[] {0, 1, 2, 0, 2, 3});
    }

    private static DrawList.Entry entry(RenderSceneNode node, RenderMesh mesh, Matrix4x4f model) {
        return new DrawList.Entry(node, mesh, false, model.storage());
    }

    /** The camera the picker will use: the default pose framed on the draw list, as {@code render} does. */
    private static Camera framedOn(DrawList draw) {
        Camera camera = new Camera();
        camera.frame(draw.centerX(), draw.centerY(), draw.centerZ(), draw.extent());
        return camera;
    }

    /** The pixel a world point lands in, which is the forward half of what the picker inverts. */
    private static int[] pixelOf(Camera camera, float x, float y, float z) {
        Matrix4f view = camera.viewMatrix(new Matrix4f());
        Matrix4f projection = camera.projectionMatrix(new Matrix4f(), (float) WIDTH / HEIGHT);
        Vector3f ndc = new Vector3f();
        projection.mul(view, new Matrix4f()).transformProject(x, y, z, ndc);
        assertTrue(ndc.z >= -1.0f && ndc.z <= 1.0f, "the point is outside the frustum: " + ndc);
        int column = (int) Math.round((ndc.x + 1.0f) * 0.5f * WIDTH - 0.5f);
        int row = (int) Math.round((1.0f - (ndc.y + 1.0f) * 0.5f) * HEIGHT - 0.5f);
        return new int[] {column, row};
    }

    @Test
    void aPointOnTheGeometryPicksItsNodeAndAPointBesideItPicksNothing() {
        RenderSceneNode node = nodeFromFixture();
        DrawList draw = DrawList.of(List.of(entry(node, squareAtOrigin(), Matrix4x4f.IDENTITY)),
                boundsOf(squareAtOrigin(), Matrix4x4f.IDENTITY));
        Camera camera = framedOn(draw);

        int[] here = pixelOf(camera, 0.0f, 0.0f, 0.0f);
        assertSame(node, Picker.pickAt(draw, camera, WIDTH, HEIGHT, here[0], here[1]));

        // Beside the square means a pixel clear of its own, not a far away world point: out there the
        // point can sit behind the eye, where its pixel says nothing about the surface.
        int[] beside = new int[] {here[0] + WIDTH / 4, here[1]};
        assertTrue(beside[0] < WIDTH, "the beside pixel has to stay on the surface");
        assertNull(Picker.pickAt(draw, camera, WIDTH, HEIGHT, beside[0], beside[1]));
    }

    @Test
    void bothFacesOfATriangleAreHitSoAClickCannotPassThroughANearWall() {
        RenderSceneNode node = nodeFromFixture();
        // The same square, wound the other way, so the face points away from the camera.
        RenderMesh reversed = new RenderMesh(
                new float[] {-1, -1, 0, 1, -1, 0, 1, 1, 0, -1, 1, 0},
                new int[] {0, 2, 1, 0, 3, 2});
        DrawList draw = DrawList.of(List.of(entry(node, reversed, Matrix4x4f.IDENTITY)),
                boundsOf(reversed, Matrix4x4f.IDENTITY));
        Camera camera = framedOn(draw);

        int[] pixel = pixelOf(camera, 0.3f, -0.2f, 0.0f);
        assertSame(node, Picker.pickAt(draw, camera, WIDTH, HEIGHT, pixel[0], pixel[1]));
    }

    @Test
    void theNodeNearestTheEyeWins() {
        List<RenderSceneNode> nodes = nodesFromFixture(2);
        RenderSceneNode near = nodes.get(0);
        RenderSceneNode far = nodes.get(1);

        DrawList draw = DrawList.of(List.of(
                entry(near, squareAtOrigin(), Matrix4x4f.translation(0.0f, 0.0f, 0.5f)),
                entry(far, squareAtOrigin(), Matrix4x4f.translation(0.0f, 0.0f, -0.5f))),
                boundsOf(squareAtOrigin(), Matrix4x4f.translation(0.0f, 0.0f, 0.5f)));
        Camera camera = framedOn(draw);

        Vector3f eye = camera.eye(new Vector3f());
        float nearDistance = eye.distance(new Vector3f(0.0f, 0.0f, 0.5f));
        float farDistance = eye.distance(new Vector3f(0.0f, 0.0f, -0.5f));
        RenderSceneNode expected = nearDistance < farDistance ? near : far;

        int[] pixel = pixelOf(camera, 0.0f, 0.0f, 0.0f);
        assertSame(expected, Picker.pickAt(draw, camera, WIDTH, HEIGHT, pixel[0], pixel[1]));
    }

    @Test
    void aNodeLeftOffTheDrawListIsNotPickable() {
        List<RenderSceneNode> nodes = nodesFromFixture(2);
        RenderSceneNode front = nodes.get(0);
        RenderSceneNode behind = nodes.get(1);

        DrawList both = DrawList.of(List.of(
                entry(front, squareAtOrigin(), Matrix4x4f.translation(0.0f, 0.0f, 0.5f)),
                entry(behind, squareAtOrigin(), Matrix4x4f.translation(0.0f, 0.0f, -0.5f))),
                boundsOf(squareAtOrigin(), Matrix4x4f.translation(0.0f, 0.0f, 0.5f)));
        Camera camera = framedOn(both);
        int[] pixel = pixelOf(camera, 0.0f, 0.0f, 0.0f);

        Vector3f eye = camera.eye(new Vector3f());
        RenderSceneNode expected = eye.distance(new Vector3f(0, 0, 0.5f)) < eye.distance(new Vector3f(0, 0, -0.5f))
                ? front
                : behind;
        assertSame(expected, Picker.pickAt(both, camera, WIDTH, HEIGHT, pixel[0], pixel[1]));

        // Hiding the winner leaves the draw list entirely, so the click reaches what is behind it.
        DrawList onlyBehind = DrawList.of(List.of(
                entry(behind, squareAtOrigin(), Matrix4x4f.translation(0.0f, 0.0f, -0.5f))),
                boundsOf(squareAtOrigin(), Matrix4x4f.translation(0.0f, 0.0f, -0.5f)));
        assertSame(behind, Picker.pickAt(onlyBehind, framedOn(onlyBehind), WIDTH, HEIGHT, pixel[0], pixel[1]));
    }

    @Test
    void aMovedNodeIsPickedWhereItNowIs() {
        RenderSceneNode node = nodeFromFixture();
        Matrix4x4f moved = Matrix4x4f.translation(0.0f, 4.0f, 0.0f);
        DrawList draw = DrawList.of(List.of(entry(node, squareAtOrigin(), moved)),
                boundsOf(squareAtOrigin(), moved));
        Camera camera = framedOn(draw);

        int[] here = pixelOf(camera, 0.0f, 4.0f, 0.0f);
        assertSame(node, Picker.pickAt(draw, camera, WIDTH, HEIGHT, here[0], here[1]));
        assertNull(Picker.pickAt(draw, camera, WIDTH, HEIGHT,
                pixelOf(camera, 0.0f, 0.0f, 0.0f)[0], pixelOf(camera, 0.0f, 0.0f, 0.0f)[1]));
    }

    @Test
    void aPointOutsideTheSurfaceOrOverNothingPicksNothing() {
        RenderSceneNode node = nodeFromFixture();
        DrawList draw = DrawList.of(List.of(entry(node, squareAtOrigin(), Matrix4x4f.IDENTITY)),
                boundsOf(squareAtOrigin(), Matrix4x4f.IDENTITY));
        Camera camera = framedOn(draw);

        assertNull(Picker.pickAt(draw, camera, 0, 0, 0, 0), "a surface with no pixels has nothing to pick");
        assertNull(Picker.pickAt(draw, camera, WIDTH, HEIGHT, -1, 10));
        assertNull(Picker.pickAt(draw, camera, WIDTH, HEIGHT, 10, HEIGHT));
        assertNull(Picker.pickAt(draw, camera, WIDTH, HEIGHT, WIDTH, 10));
        assertNull(Picker.pickAt(draw, camera, WIDTH, HEIGHT, WIDTH - 1, HEIGHT - 1));

        // The bare-coordinate demo draws geometry that belongs to no node, so a hit there is no node.
        DrawList ownerless = DrawList.of(List.of(new DrawList.Entry(null, squareAtOrigin(), false,
                Matrix4x4f.IDENTITY.storage())), boundsOf(squareAtOrigin(), Matrix4x4f.IDENTITY));
        assertNull(Picker.pickAt(ownerless, framedOn(ownerless), WIDTH, HEIGHT, WIDTH / 2, HEIGHT / 2));
    }

    /**
     * A parallel projection has no eye, so the ray the picker casts starts on the near plane. The
     * unprojection is the same maths either way, which is what this pins: a projection branch added
     * later would have to be added here too, and a mismatch would silently pick the wrong pixel.
     */
    @Test
    void pickingThroughAnOrthographicProjectionHitsTheSameNode() {
        RenderSceneNode node = nodeFromFixture();
        DrawList draw = DrawList.of(List.of(entry(node, squareAtOrigin(), Matrix4x4f.IDENTITY)),
                boundsOf(squareAtOrigin(), Matrix4x4f.IDENTITY));
        Camera camera = framedOn(draw);
        camera.setProjection(Projection.orthographic(3.0f));

        int[] here = pixelOf(camera, 0.0f, 0.0f, 0.0f);
        assertSame(node, Picker.pickAt(draw, camera, WIDTH, HEIGHT, here[0], here[1]));

        // The pixel beside the square is beside it at every depth in a parallel projection, which is
        // what makes this check mean something it does not in perspective.
        int[] beside = new int[] {here[0] + WIDTH / 4, here[1]};
        assertTrue(beside[0] < WIDTH, "the beside pixel has to stay on the surface");
        assertNull(Picker.pickAt(draw, camera, WIDTH, HEIGHT, beside[0], beside[1]));
    }

    /**
     * A parallel ray starts on the near plane, so the shell that wins is the one nearest the viewer
     * along the view axis - not the one nearest a point. The perspective test above cannot tell the
     * two apart, because there the eye is a point and the measures agree.
     */
    @Test
    void anOrthographicPickStillReturnsTheShellNearestTheViewer() {
        List<RenderSceneNode> nodes = nodesFromFixture(2);
        RenderSceneNode near = nodes.get(0);
        RenderSceneNode far = nodes.get(1);

        DrawList draw = DrawList.of(List.of(
                entry(near, squareAtOrigin(), Matrix4x4f.translation(0.0f, 0.0f, 0.5f)),
                entry(far, squareAtOrigin(), Matrix4x4f.translation(0.0f, 0.0f, -0.5f))),
                boundsOf(squareAtOrigin(), Matrix4x4f.translation(0.0f, 0.0f, 0.5f)));
        Camera camera = framedOn(draw);
        camera.setProjection(Projection.orthographic(4.0f));

        int[] pixel = pixelOf(camera, 0.0f, 0.0f, 0.0f);
        assertSame(near, Picker.pickAt(draw, camera, WIDTH, HEIGHT, pixel[0], pixel[1]),
                "a parallel ray must hit the nearer shell first");
    }

    @Test
    void pickingARealFileSelectsANodeInTheScene() {
        RenderScene scene = RenderScene.fromSession(SceneSession.of(fixtureSnapshot));
        DrawList draw = DrawList.from(scene);
        assertTrue(draw.entries().size() > 1, "the fixture is too small to prove anything");

        Camera camera = framedOn(draw);
        RenderSceneNode picked = Picker.pickAt(draw, camera, WIDTH, HEIGHT, WIDTH / 2, HEIGHT / 2);
        assertNotNull(picked, "the middle of the fixture draws nothing");
        assertTrue(draw.entries().stream().anyMatch(entry -> entry.node() == picked),
                "the picker returned a node that is not on the draw list");

        // The tree follows the click through the scene's own notification, with no call back to the panel.
        List<RenderScene.Change> changes = new ArrayList<>();
        scene.addListener(changes::add);
        scene.select(picked);
        assertEquals(List.of(new RenderScene.Change(RenderScene.Change.Kind.SELECTION, picked)), changes);
        assertSame(picked, scene.selectedNode());
    }

    private static DrawList.BoundingBox boundsOf(RenderMesh mesh, Matrix4x4f model) {
        DrawList.BoundingBox bounds = new DrawList.BoundingBox();
        bounds.addAll(mesh.positions(), model.storage());
        return bounds;
    }

    /**
     * Nodes to stand in for picked parts. Only their identity matters to the picker, which reads the
     * mesh and the matrix from the entry, so any nodes from the fixture will do.
     */
    private static List<RenderSceneNode> nodesFromFixture(int count) {
        List<RenderSceneNode> nodes = RenderScene.fromSession(SceneSession.of(fixtureSnapshot)).nodes();
        assertTrue(nodes.size() >= count, "the fixture tree is smaller than the test needs");
        return nodes.subList(0, count);
    }

    private static RenderSceneNode nodeFromFixture() {
        return nodesFromFixture(1).get(0);
    }
}
