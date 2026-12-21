package io.github.tomusin.voyager.viewer.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.opengl.GL;

import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderScene.InteractionMode;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.core.render.CameraPose;
import io.github.tomusin.voyager.core.render.FramingMode;
import io.github.tomusin.voyager.core.render.gizmo.GizmoHandle;
import io.github.tomusin.voyager.core.render.gizmo.GizmoHandleType;

/**
 * What moving a part owes the camera.
 *
 * <p>A draw frames the camera on the scene, and in {@link FramingMode#AUTO} that means the point the
 * eye looks at is the scene's centre. So the moment a part is dragged, the centre moves and the eye
 * slides after it: the part the user is trying to place drifts away from where they put it, and a
 * placement read off the screen never matches the one that was asked for. Holding the camera still
 * while a part is being manipulated is the second mode, and it is the one a placement editor needs.
 * These tests drive a manipulation across a redraw, which is the only moment the follow happens.</p>
 *
 * <p>They need a real OpenGL context, because how wide a pixel is in scene units only exists once a
 * frame has been painted, and skip where there is none.</p>
 */
class EmbeddedRendererFramingTest {

    private static final Path FIXTURE = Path.of("..", "core", "src", "main", "resources", "9.5",
            "CoffeeMaker.jt").toAbsolutePath().normalize();

    private static final int BREITE = 160;
    private static final int HOEHE = 120;

    private static long window;

    @BeforeAll
    static void openAContextWithoutAWindow() throws Exception {
        assumeTrue(Files.isRegularFile(FIXTURE));
        GLFWErrorCallback.createPrint(System.err).set();
        assumeTrue(GLFW.glfwInit(), "no GLFW on this machine");
        GLFW.glfwDefaultWindowHints();
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_FORWARD_COMPAT, GLFW.GLFW_TRUE);
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        window = GLFW.glfwCreateWindow(64, 64, "voyager-framing-test", 0, 0);
        if (window == 0) {
            GLFW.glfwTerminate();
        }
        assumeTrue(window != 0, "no OpenGL context available here");
        GLFW.glfwMakeContextCurrent(window);
        GL.createCapabilities();
    }

    @AfterAll
    static void closeTheContext() throws Exception {
        if (window != 0) {
            GL.setCapabilities(null);
            GLFW.glfwDestroyWindow(window);
            GLFW.glfwTerminate();
            window = 0;
        }
    }

    private static boolean haveContext() {
        return window != 0;
    }

    /** A scene with one geometry node selected. */
    private static RenderScene selectSomething(RenderScene scene) {
        RenderSceneNode target = null;
        for (RenderSceneNode node : scene.nodes()) {
            if (node.hasGeometry()) {
                target = node;
                break;
            }
        }
        assertNotNull(target, "the fixture holds no geometry to select");
        scene.select(target);
        return scene;
    }

    /** Paints a first frame, so a pixel is worth a known distance and a part can be moved. */
    private static void framed(OffscreenSurface widget, EmbeddedRenderer renderer) {
        widget.resize(BREITE, HOEHE);
        renderer.draw();
    }

    /** How far the selection has been shifted along any axis, summed. Only says anything mid-drag. */
    private static float verschoben(RenderScene scene) {
        float summe = 0.0f;
        for (RenderScene.Axis axis : RenderScene.Axis.values()) {
            summe += Math.abs(scene.translateAmount(axis));
        }
        return summe;
    }

    /** Where the selection sits, which is what a move of the part changes. */
    private static float[] mitte(RenderScene scene) {
        var bounds = scene.selectionBounds();
        return new float[] {bounds.centerX(), bounds.centerY(), bounds.centerZ()};
    }

    /** How far the selection's middle travelled between two readings. */
    private static float gewandert(float[] vorher, float[] nachher) {
        return Math.abs(vorher[0] - nachher[0]) + Math.abs(vorher[1] - nachher[1])
                + Math.abs(vorher[2] - nachher[2]);
    }

    /**
     * Moving a part leaves the eye exactly where it was.
     *
     * <p>The default. A drag that is answered by moving the part and then pulling the camera after its
     * new centre shows the part jumping away from the cursor on the redraw, so the user aims at one
     * place and lands in another. Nothing about the view may change: not the point looked at, not the
     * distance, not the turn.</p>
     */
    @Test
    void movingAPartLeavesTheCameraAlone() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(
                        selectSomething(RenderScene.fromSession(SceneSession.of(snapshot))), widget)) {
            framed(widget, renderer);
            CameraPose vorher = renderer.cameraPose();
            float[] mitteVorher = mitte(renderer.scene());

            renderer.moveSelectedBy(24.0f, 12.0f);
            renderer.draw();

            assertTrue(gewandert(mitteVorher, mitte(renderer.scene())) > 0.001f,
                    "the move did not move the part, so this test proves nothing");
            CameraPose nachher = renderer.cameraPose();
            assertEquals(vorher.pivotX(), nachher.pivotX(), 0.001f, "moving a part slid the pivot in x");
            assertEquals(vorher.pivotY(), nachher.pivotY(), 0.001f, "moving a part slid the pivot in y");
            assertEquals(vorher.pivotZ(), nachher.pivotZ(), 0.001f, "moving a part slid the pivot in z");
            assertEquals(vorher.distance(), nachher.distance(), 0.001f, "moving a part changed the distance");
            assertEquals(vorher.rotationX(), nachher.rotationX(), 0.001f, "moving a part turned the view");
            assertEquals(vorher.rotationY(), nachher.rotationY(), 0.001f, "moving a part turned the view");
        }
    }

    /**
     * The same for a gizmo drag, which is the path a user actually takes.
     *
     * <p>A gizmo drag goes through a different method than a plain move, and it is the one that runs
     * between every two mouse moves, so a camera that follows there is the complaint the user sees.</p>
     */
    @Test
    void draggingAHandleLeavesTheCameraAlone() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(
                        selectSomething(RenderScene.fromSession(SceneSession.of(snapshot))), widget)) {
            framed(widget, renderer);
            renderer.scene().setInteractionMode(InteractionMode.TRANSLATE);
            renderer.draw();

            GizmoHandle grabbed = null;
            outer:
            for (int y = 4; y < HOEHE; y += 3) {
                for (int x = 4; x < BREITE; x += 3) {
                    GizmoHandle at = renderer.gizmoHandleAt(x, y);
                    if (at != null && at.type() == GizmoHandleType.MOVE_AXIS) {
                        grabbed = renderer.beginGizmoDragAt(x, y);
                        break outer;
                    }
                }
            }
            assumeTrue(grabbed != null, "no move handle was grabbable in the frame that was drawn");
            CameraPose vorher = renderer.cameraPose();

            renderer.dragGizmoBy(grabbed, 20.0f, 10.0f);
            renderer.draw();
            renderer.dragGizmoBy(grabbed, 30.0f, -6.0f);
            renderer.draw();

            assertTrue(verschoben(renderer.scene()) > 0.0f,
                    "the drag did not move the part, so this test proves nothing");
            CameraPose nachher = renderer.cameraPose();
            assertEquals(vorher.pivotX(), nachher.pivotX(), 0.001f, "a gizmo drag slid the pivot in x");
            assertEquals(vorher.pivotY(), nachher.pivotY(), 0.001f, "a gizmo drag slid the pivot in y");
            assertEquals(vorher.pivotZ(), nachher.pivotZ(), 0.001f, "a gizmo drag slid the pivot in z");
            assertEquals(vorher.distance(), nachher.distance(), 0.001f, "a gizmo drag changed the distance");
            renderer.endGizmoDrag();
        }
    }

    /**
     * A held camera means the host owns the pivot from then on, which is what a pan and a zoom already
     * do, and what makes the camera stop following.
     *
     * <p>Without this, the next draw would re-centre and the hold would last exactly one frame.</p>
     */
    @Test
    void holdingTheCameraTakesOverTheFraming() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(
                        selectSomething(RenderScene.fromSession(SceneSession.of(snapshot))), widget)) {
            framed(widget, renderer);
            assertEquals(FramingMode.AUTO, renderer.framingMode(),
                    "a renderer that has drawn a scene and manipulated nothing should still frame it");

            renderer.moveSelectedBy(24.0f, 12.0f);
            renderer.draw();
            assertEquals(FramingMode.MANUAL, renderer.framingMode(),
                    "manipulating a part left the camera to be reframed, so it followed the part");
        }
    }

    /**
     * Turning the hold off gives the old behaviour back: the camera follows the part.
     *
     * <p>A host that wants the scene kept in frame however its parts move - a viewer that only inspects,
     * never places - asks for this, and the mode has to be a real choice rather than a one-way door.</p>
     */
    @Test
    void aHostThatLetsGoOfTheCameraGetsItBack() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(
                        selectSomething(RenderScene.fromSession(SceneSession.of(snapshot))), widget)) {
            renderer.setCameraHoldsWhileManipulating(false);
            framed(widget, renderer);
            CameraPose vorher = renderer.cameraPose();
            float[] mitteVorher = mitte(renderer.scene());

            renderer.moveSelectedBy(24.0f, 12.0f);
            renderer.draw();

            assertTrue(gewandert(mitteVorher, mitte(renderer.scene())) > 0.001f,
                    "the move did not move the part, so this test proves nothing");
            assertEquals(FramingMode.AUTO, renderer.framingMode(),
                    "a host that turned the hold off was left owning the camera");
            float mitgegangen = nachherDiff(vorher, renderer.cameraPose());
            assertTrue(mitgegangen > 0.001f,
                    "the camera did not follow the part, so turning the hold off changed nothing");
        }
    }

    /** The largest pivot difference between two poses. */
    private static float nachherDiff(CameraPose a, CameraPose b) {
        return Math.max(Math.abs(a.pivotX() - b.pivotX()),
                Math.max(Math.abs(a.pivotY() - b.pivotY()), Math.abs(a.pivotZ() - b.pivotZ())));
    }
}
