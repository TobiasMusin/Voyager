package io.github.tomusin.voyager.viewer.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import io.github.tomusin.voyager.core.render.RenderCapture;
import io.github.tomusin.voyager.core.render.gizmo.GizmoHandle;

/**
 * What dragging a gizmo handle owes the user.
 *
 * <p>A drag outlives the frame it started in. A widget redraws between mouse moves, and every frame
 * re-derives the gizmo from where the selection now sits, so the handle answered at the button press
 * describes handles that are no longer on screen a moment later. Matching a drag's handle against the
 * drawn gizmo by value therefore lets the first step through and silently ignores every one after it -
 * the part stops under the cursor. These tests drive a drag across a redraw, which is the only way to
 * see that failure.</p>
 *
 * <p>They need a real OpenGL context, because a handle is only answerable against the pixels of a real
 * frame, and skip where there is none.</p>
 */
class EmbeddedRendererGizmoTest {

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
        window = GLFW.glfwCreateWindow(64, 64, "voyager-gizmo-test", 0, 0);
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

    /** A scene with one geometry node selected, framed, and a gizmo drawn around it. */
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

    /**
     * Puts the whole part in the window at a fixed distance, the way a host that owns its camera does.
     *
     * <p>A frame comes first, and that is not decoration: a fit measures the box the camera has been
     * told about and the rectangle the last frame went into, so fitting a renderer that has never painted
     * answers with nothing. The gizmo is then as long as the fitted view makes it, which is what a user
     * grabbing a handle would be looking at.</p>
     */
    private static void framedInManualMode(OffscreenSurface widget, EmbeddedRenderer renderer) {
        renderer.setFramingMode(io.github.tomusin.voyager.core.render.FramingMode.MANUAL);
        widget.resize(BREITE, HOEHE);
        renderer.draw();
        renderer.fitAll();
        renderer.draw();
    }

    /**
     * The first pixel that holds a handle of {@code wanted}, or null if the gizmo offers none that can
     * be hit. The scan is coarse on purpose: a handle is tens of pixels long, so finding one needs no
     * more than a grid.
     */
    private static int[] pixelWithAHandle(EmbeddedRenderer renderer) {
        for (int y = 4; y < HOEHE; y += 3) {
            for (int x = 4; x < BREITE; x += 3) {
                if (renderer.gizmoHandleAt(x, y) != null) {
                    return new int[] {x, y};
                }
            }
        }
        return null;
    }

    /**
     * Nothing answers to a grab before the first frame has been painted.
     *
     * <p>The gizmo is derived from a frame: its length comes from the camera and the viewport of the
     * picture on screen. Asking a renderer that has never drawn for the handle under a pixel would
     * otherwise invent a gizmo out of a half-initialised camera and let a host open a drag on a handle
     * nobody can see.</p>
     */
    @Test
    void nothingIsGrabbableBeforeTheFirstFrame() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(
                        selectSomething(RenderScene.fromSession(SceneSession.of(snapshot))), widget)) {
            renderer.scene().setInteractionMode(InteractionMode.TRANSLATE);
            assertNull(renderer.gizmoHandleAt(20, 20), "a handle answered before anything was drawn");
            assertNull(renderer.beginGizmoDragAt(20, 20), "a drag opened before anything was drawn");
            assertTrue(!renderer.scene().isDragging(), "a drag session was open before anything was drawn");
        }
    }

    /**
     * A drag survives the redraws a widget performs between mouse moves.
     *
     * <p>The pull out and the pull back are the same distance, with a frame drawn between them, which is
     * what the panel does on every mouse move. A drag measured against the handle grabbed at the press
     * ends at zero; a drag that was ignored after the first step ends wherever the first step left it.</p>
     */
    @Test
    void aHandleStaysDraggableAcrossTheFramesDrawnWhileItMoves() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(
                        selectSomething(RenderScene.fromSession(SceneSession.of(snapshot))), widget)) {
            framedInManualMode(widget, renderer);
            renderer.scene().setInteractionMode(InteractionMode.TRANSLATE);
            renderer.draw();

            int[] at = pixelWithAHandle(renderer);
            assumeTrue(at != null, "no gizmo handle was grabbable in a fitted view");
            GizmoHandle grabbed = renderer.beginGizmoDragAt(at[0], at[1]);
            assertNotNull(grabbed, "a pixel holding a handle did not open a drag");
            assertTrue(renderer.scene().isDragging(), "grabbing a handle did not open the scene's drag session");

            renderer.dragGizmoBy(grabbed, 18.0f, 0.0f);
            renderer.draw();
            renderer.dragGizmoBy(grabbed, -18.0f, 0.0f);

            float verschoben = 0.0f;
            for (RenderScene.Axis axis : RenderScene.Axis.values()) {
                verschoben += Math.abs(renderer.scene().translateAmount(axis));
            }
            assertEquals(0.0f, verschoben, 0.001f,
                    "a handle pulled out and back by the same distance left the part " + verschoben
                            + " units away after a redraw");
            assertEquals(0, renderer.scene().editCount(),
                    "a handle dragged out and back left edits behind");
            renderer.endGizmoDrag();
            assertTrue(!renderer.scene().isDragging(), "ending the drag left the session open");
        }
    }

    /**
     * A handle that is no longer drawn stops the drag instead of moving the part.
     *
     * <p>Switching to select mode, or selecting something else, takes the gizmo away. A drag that kept
     * going on the strength of a remembered grip would move a part whose handles the user cannot see.</p>
     */
    @Test
    void aHandleThatWentAwayStopsTheDrag() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(
                        selectSomething(RenderScene.fromSession(SceneSession.of(snapshot))), widget)) {
            framedInManualMode(widget, renderer);
            renderer.scene().setInteractionMode(InteractionMode.TRANSLATE);
            renderer.draw();

            int[] at = pixelWithAHandle(renderer);
            assumeTrue(at != null, "no gizmo handle was grabbable in a fitted view");
            GizmoHandle grabbed = renderer.beginGizmoDragAt(at[0], at[1]);
            assertNotNull(grabbed, "a pixel holding a handle did not open a drag");

            renderer.scene().setInteractionMode(InteractionMode.SELECT);
            renderer.draw();
            renderer.dragGizmoBy(grabbed, 18.0f, 0.0f);

            for (RenderScene.Axis axis : RenderScene.Axis.values()) {
                assertEquals(0.0f, renderer.scene().translateAmount(axis), 0.001f,
                        "dragging a handle the select-mode gizmo no longer draws moved the part along "
                                + axis);
            }
            assertNull(renderer.gizmoHandleAt(at[0], at[1]), "select mode still offers a handle");
        }
    }

    /**
     * A capture is a picture of the part, not of the tools lying on top of it.
     *
     * <p>The same view captured in select mode and in move mode has to come back pixel for pixel the
     * same; anything else means a thumbnail for a report carries a red arrow across it.</p>
     */
    @Test
    void aCaptureCarriesNoHandles() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(
                        selectSomething(RenderScene.fromSession(SceneSession.of(snapshot))), widget)) {
            framedInManualMode(widget, renderer);
            renderer.setBackgroundColor(0.0f, 0.0f, 0.0f, 1.0f);

            renderer.scene().setInteractionMode(InteractionMode.SELECT);
            renderer.draw();
            RenderCapture ohne = renderer.capture(BREITE, HOEHE);

            renderer.scene().setInteractionMode(InteractionMode.TRANSLATE);
            renderer.draw();
            assertNotNull(pixelWithAHandle(renderer), "move mode drew no grabbable handle to compare against");
            RenderCapture mit = renderer.capture(BREITE, HOEHE);

            int unterschiede = 0;
            for (int i = 0; i < ohne.argb().length; i++) {
                if (ohne.argb()[i] != mit.argb()[i]) {
                    unterschiede++;
                }
            }
            assertEquals(0, unterschiede, "the gizmo was in " + unterschiede + " of " + mit.argb().length
                    + " captured pixels");
        }
    }

    /**
     * A handle is only grabbable where it is drawn.
     *
     * <p>The grab areas are measured in pixels, which needs the world units a pixel is worth in the
     * frame on screen. Working that out from the view matrix alone is wrong - a view matrix holds a
     * rotation, and the eye's distance is what decides the size of a pixel - and the answer comes out
     * tens of times too small, which turns every handle into a grab area hundreds of pixels wide. The
     * whole window then answers to a click, so a host can never rotate the view or select a part.</p>
     */
    @Test
    void grabAreasStayTheSizeOfTheHandlesTheyBelongTo() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(
                        selectSomething(RenderScene.fromSession(SceneSession.of(snapshot))), widget)) {
            framedInManualMode(widget, renderer);
            renderer.scene().setInteractionMode(InteractionMode.SCALE);
            renderer.draw();

            int greifbar = 0;
            for (int y = 0; y < HOEHE; y++) {
                for (int x = 0; x < BREITE; x++) {
                    if (renderer.gizmoHandleAt(x, y) != null) {
                        greifbar++;
                    }
                }
            }
            assertTrue(greifbar > 0, "a fitted scale gizmo offered nothing to grab");
            assertTrue(greifbar < BREITE * HOEHE / 4,
                    greifbar + " of " + BREITE * HOEHE + " pixels grabbed a handle: the gizmo has taken "
                            + "over the whole window");
            assertNull(renderer.gizmoHandleAt(1, 1), "the corner of the window is not a handle");
        }
    }

    /**
     * Every handle a cursor can grab is also painted.
     *
     * <p>A grab is answered from the screen rectangle of a handle and knows nothing about the geometry
     * in front of it. If the picture hides a handle inside the part, the user drags an invisible line -
     * which is exactly what happened when the handles were drawn with the depth test still on: the two
     * arrows pointing away from the viewer were buried in the part and only the third was visible.</p>
     */
    @Test
    void everyHandleIsPaintedWhereItCanBeGrabbed() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(
                        selectSomething(RenderScene.fromSession(SceneSession.of(snapshot))), widget)) {
            framedInManualMode(widget, renderer);
            renderer.setBackgroundColor(0.0f, 0.0f, 0.0f, 1.0f);

            renderer.scene().setInteractionMode(InteractionMode.SELECT);
            renderer.draw();
            int[] ohne = widget.readImage().getRGB(0, 0, BREITE, HOEHE, null, 0, BREITE);

            renderer.scene().setInteractionMode(InteractionMode.TRANSLATE);
            renderer.draw();
            int[] mit = widget.readImage().getRGB(0, 0, BREITE, HOEHE, null, 0, BREITE);

            int rot = 0;
            int gruen = 0;
            int blau = 0;
            for (int i = 0; i < mit.length; i++) {
                if (mit[i] == ohne[i]) {
                    continue;
                }
                int farbe = mit[i];
                int r = (farbe >> 16) & 0xFF;
                int g = (farbe >> 8) & 0xFF;
                int b = farbe & 0xFF;
                if (r > g + 60 && r > b + 60) {
                    rot++;
                } else if (g > r + 60 && g > b + 60) {
                    gruen++;
                } else if (b > r + 60 && b > g + 40) {
                    blau++;
                }
            }
            assertTrue(rot > 0 && gruen > 0 && blau > 0,
                    "the move gizmo painted rot=" + rot + " gruen=" + gruen + " blau=" + blau
                            + " pixels: an arrow the cursor can grab is hidden");
        }
    }

    /**
     * The handle under the cursor is painted more strongly than the handles resting beside it.
     *
     * <p>A gizmo whose six grips all shout equally is hard to read, and a user cannot tell which grip a
     * press would take. So the idle grips step back — paler and see-through — and only the grip the cursor
     * is on comes forward. The highlight has to reach the picture, not just the hit test, which is what
     * this compares: the same gizmo drawn twice, once with a hovered handle and once without.</p>
     */
    @Test
    void theHandleUnderTheCursorIsPaintedMoreStronglyThanTheOthers() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(
                        selectSomething(RenderScene.fromSession(SceneSession.of(snapshot))), widget)) {
            framedInManualMode(widget, renderer);
            renderer.setBackgroundColor(0.0f, 0.0f, 0.0f, 1.0f);
            renderer.scene().setInteractionMode(InteractionMode.TRANSLATE);

            renderer.draw();
            int[] ruhig = widget.readImage().getRGB(0, 0, BREITE, HOEHE, null, 0, BREITE);

            int[] at = pixelWithAHandle(renderer);
            assumeTrue(at != null, "no gizmo handle was grabbable in a fitted view");
            GizmoHandle over = renderer.gizmoHandleAt(at[0], at[1]);
            assertNotNull(over, "a pixel holding a handle answered no handle");
            renderer.setHoveredGizmoHandle(over);
            renderer.draw();
            int[] aktiv = widget.readImage().getRGB(0, 0, BREITE, HOEHE, null, 0, BREITE);

            int changed = 0;
            for (int i = 0; i < aktiv.length; i++) {
                if (aktiv[i] != ruhig[i]) {
                    changed++;
                }
            }
            assertTrue(changed > 20, "hovering a handle changed " + changed + " pixels of the picture");
            assertTrue(kraeftigeFarbe(aktiv) > kraeftigeFarbe(ruhig),
                    "the hovered gizmo held " + kraeftigeFarbe(aktiv) + " strong pixels against "
                            + kraeftigeFarbe(ruhig) + " for the idle one: nothing stepped forward");

            renderer.setHoveredGizmoHandle(null);
            renderer.draw();
            int[] wieder = widget.readImage().getRGB(0, 0, BREITE, HOEHE, null, 0, BREITE);
            assertArrayEquals(ruhig, wieder, "letting go of the hover left the gizmo changed");
        }
    }

    /**
     * Pixels whose colour is unmistakably one of the axis colours.
     *
     * <p>A strong difference between the brightest and the dullest channel is what separates a lit arrow
     * from a washed-out one; the background and the part are both nearly grey and never count.</p>
     */
    private static int kraeftigeFarbe(int[] bild) {
        int anzahl = 0;
        for (int farbe : bild) {
            int r = (farbe >> 16) & 0xFF;
            int g = (farbe >> 8) & 0xFF;
            int b = farbe & 0xFF;
            if (Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) > 120) {
                anzahl++;
            }
        }
        return anzahl;
    }

    /**
     * A scale handle pulled through the middle of the selection squashes the part instead of throwing.
     *
     * <p>Pulling past the centre asks for a factor of zero or less, which the scene rightly refuses; a
     * mouse-move handler that let that through would end the drag with an exception. The gesture has to
     * stop at a sliver and come back on its own.</p>
     */
    @Test
    void pullingAScaleHandleThroughTheCentreSquashesInsteadOfThrowing() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(
                        selectSomething(RenderScene.fromSession(SceneSession.of(snapshot))), widget)) {
            framedInManualMode(widget, renderer);
            renderer.scene().setInteractionMode(InteractionMode.SCALE);
            renderer.draw();

            int[] at = pixelWithAHandle(renderer);
            assumeTrue(at != null, "no gizmo handle was grabbable in a fitted view");
            GizmoHandle grabbed = renderer.beginGizmoDragAt(at[0], at[1]);
            assertNotNull(grabbed, "a pixel holding a handle did not open a drag");

            renderer.dragGizmoBy(grabbed, 400.0f, 400.0f);
            renderer.dragGizmoBy(grabbed, -900.0f, -900.0f);

            for (RenderScene.Axis axis : RenderScene.Axis.values()) {
                assertTrue(renderer.scene().scaleFactor(axis) > 0.0f,
                        "a scale drag through the centre left a factor of "
                                + renderer.scene().scaleFactor(axis) + " on " + axis);
            }
            renderer.endGizmoDrag();
        }
    }
}
