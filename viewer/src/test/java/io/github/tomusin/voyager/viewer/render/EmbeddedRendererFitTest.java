package io.github.tomusin.voyager.viewer.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.opengl.GL;

import io.github.tomusin.voyager.core.BoundingBox;
import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.core.render.CameraPose;

/**
 * What a fit is for: the part the user is looking at.
 *
 * <p>An assembly carries more than is shown. Hidden hardware, alternative hierarchies and parts
 * switched off in the tree all still arrived with the file, and {@link RendererHandle#fitAll()}
 * measures them on purpose so that hiding something never jumps the camera. That is the right answer
 * for a button labelled "fit all" and the wrong one for a host that has just opened one part of an
 * assembly and switched the rest off: the part it asked to see is a fraction of the box, so it lands
 * as a thumbnail in the middle of the canvas, off to one side because the hidden remainder pulls the
 * centre away. These tests pin the other fit — the one that frames what is switched on — and pin that
 * it agrees with {@code fitAll()} when nothing is hidden, so the two only differ when they should.</p>
 *
 * <p>Like the capture tests, these need a real OpenGL context and skip where there is none.</p>
 */
class EmbeddedRendererFitTest {

    private static final Path FIXTURE = Path.of("..", "core", "src", "main", "resources", "9.5",
            "CoffeeMaker.jt").toAbsolutePath().normalize();

    private static long window;

    @BeforeAll
    static void openAContextWithoutAWindow() throws Exception {
        assumeTrue(Files.isRegularFile(FIXTURE), "missing " + FIXTURE);
        GLFWErrorCallback.createPrint(System.err).set();
        assumeTrue(GLFW.glfwInit(), "no GLFW on this machine");
        GLFW.glfwDefaultWindowHints();
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_FORWARD_COMPAT, GLFW.GLFW_TRUE);
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        window = GLFW.glfwCreateWindow(64, 64, "voyager-fit-test", 0, 0);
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

    /**
     * The smallest box in the file, which is the part that shows the framing most clearly. A leaf is
     * used rather than an arbitrary node so that switching everything else off leaves exactly one thing
     * on screen.
     */
    private static RenderSceneNode smallestGeometryNode(RenderScene scene) {
        RenderSceneNode best = null;
        float bestExtent = Float.MAX_VALUE;
        for (RenderSceneNode node : scene.nodes()) {
            if (!node.hasGeometry()) {
                continue;
            }
            DrawList.BoundingBox box = DrawList.boundsOf(node);
            if (!box.isEmpty() && box.extent() < bestExtent) {
                best = node;
                bestExtent = box.extent();
            }
        }
        return best;
    }

    /** Switches off everything except {@code node} and the branches above it. */
    private static void showOnly(RenderScene scene, RenderSceneNode node) {
        for (RenderSceneNode candidate : scene.nodes()) {
            candidate.setVisible(false);
        }
        for (RenderSceneNode walker = node; walker != null; walker = walker.parent()) {
            walker.setVisible(true);
        }
    }

    /**
     * The part that is switched on has to fill the canvas, not the box the whole file arrived in. The
     * distance is compared against the fit of the whole scene, so the assertion is about the difference
     * between the two fits rather than about any particular number.
     */
    @Test
    void fittingTheVisibleGeometryFramesThePartThatIsSwitchedOn() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(RenderScene.fromSession(SceneSession.of(snapshot)),
                        widget)) {
            widget.resize(120, 90);
            renderer.draw();

            RenderSceneNode one = smallestGeometryNode(renderer.scene());
            assumeTrue(one != null, "the fixture carries no geometry");
            renderer.fitAll();
            float whole = renderer.cameraPose().distance();
            assertTrue(whole > 0.0f, "a fit of the whole file has a distance");

            showOnly(renderer.scene(), one);
            renderer.fitVisible();

            CameraPose pose = renderer.cameraPose();
            BoundingBox visible = renderer.scene().visibleGeometryBounds();
            System.out.println("FITTEST whole=" + whole + " visible=" + pose.distance()
                    + " nodeExtent=" + visible.extent() + " fullExtent="
                    + DrawList.from(renderer.scene()).extent());
            assertTrue(pose.distance() < whole * 0.5f,
                    "a fit of one part sat at " + pose.distance() + " while a fit of the whole file sat at "
                            + whole);
            // Framing happens around the pivot, so the pivot has to be where the part is. Left at the
            // centre of the whole file, the part would be sized for its own box and still sit off the
            // edge of the canvas.
            assertEquals(visible.centerX(), pose.pivotX(), 1.0f, "the fit did not look at the part");
            assertEquals(visible.centerY(), pose.pivotY(), 1.0f, "the fit did not look at the part");
            assertEquals(visible.centerZ(), pose.pivotZ(), 1.0f, "the fit did not look at the part");
        }
    }

    /**
     * With nothing hidden, the two fits have to agree, so switching to the visible fit cannot change
     * what a plain "fit all" does to a scene that is entirely on screen.
     */
    @Test
    void fittingTheVisibleGeometryFramesEverythingWhenEverythingIsOn() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(RenderScene.fromSession(SceneSession.of(snapshot)),
                        widget)) {
            widget.resize(120, 90);
            renderer.draw();

            renderer.fitAll();
            CameraPose all = renderer.cameraPose();

            renderer.resetView();
            renderer.fitVisible();
            CameraPose visible = renderer.cameraPose();

            assertEquals(all.distance(), visible.distance(), all.distance() * 0.01f,
                    "the visible fit framed a different box than fitAll on a scene with nothing hidden");
            assertEquals(all.pivotX(), visible.pivotX(), 1.0f);
            assertEquals(all.pivotY(), visible.pivotY(), 1.0f);
            assertEquals(all.pivotZ(), visible.pivotZ(), 1.0f);
        }
    }

    /**
     * A scene with nothing switched on has no box to frame. It must still end up with a usable camera
     * rather than a fit of an empty box, which would leave the eye wherever it happened to be.
     */
    @Test
    void fittingNothingFramesTheWholeSceneInstead() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(RenderScene.fromSession(SceneSession.of(snapshot)),
                        widget)) {
            widget.resize(120, 90);
            renderer.draw();

            List<RenderSceneNode> roots = renderer.scene().nodes();
            for (RenderSceneNode node : roots) {
                if (node.parent() == null) {
                    node.setVisible(false);
                }
            }
            assumeTrue(!renderer.scene().visibleGeometryBounds().isValid(),
                    "the fixture has no root that can be switched off");

            renderer.fitVisible();
            assertTrue(renderer.cameraPose().distance() > 0.0f, "a fit of nothing left the camera unusable");
        }
    }
}
