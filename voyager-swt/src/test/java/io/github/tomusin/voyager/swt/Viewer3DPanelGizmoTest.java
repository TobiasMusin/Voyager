package io.github.tomusin.voyager.swt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.swt.SWT;
import org.eclipse.swt.events.MouseEvent;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.core.render.CameraPose;
import io.github.tomusin.voyager.core.render.FramingMode;
import io.github.tomusin.voyager.core.render.GraphicsSurface;
import io.github.tomusin.voyager.core.render.OrbitPose;
import io.github.tomusin.voyager.core.render.Projection;
import io.github.tomusin.voyager.core.render.RenderCapture;
import io.github.tomusin.voyager.core.render.RendererFactory;
import io.github.tomusin.voyager.core.render.RendererHandle;
import io.github.tomusin.voyager.core.render.Viewport;
import io.github.tomusin.voyager.core.render.gizmo.GizmoHandle;
import io.github.tomusin.voyager.core.render.gizmo.GizmoHandleType;

/**
 * What the mouse does while a gizmo handle is on the screen.
 *
 * <p>A handle is only useful if grabbing it moves the part and nothing else. Three things can go wrong,
 * and each is pinned here. The camera must not orbit under a handle that was meant to be dragged â€” the
 * two gestures share the left button. The release must not also pick, because a handle sits over the
 * geometry it belongs to and a pick there would replace the selection the user is busy editing. And Alt
 * must keep working: it is the documented "move the part freely" modifier, and a handle that swallowed
 * it would take a gesture away from users who never wanted a gizmo.</p>
 */
class Viewer3DPanelGizmoTest {

    private static final Path FIXTURE =
            Path.of("../core/src/main/resources/example_block_jt10.3.jt").toAbsolutePath().normalize();

    /** A handle long enough along X to be unmistakable in the assertions. */
    private static final GizmoHandle X_ARROW = new GizmoHandle(
            GizmoHandleType.MOVE_AXIS, RenderScene.Axis.X, null,
            0.0f, 0.0f, 0.0f, 10.0f, 0.0f, 0.0f, 0.5f);

    private Display display;
    private Shell shell;

    @BeforeEach
    void openShell() {
        display = new Display();
        shell = new Shell(display);
        shell.setLayout(new FillLayout());
        shell.setSize(320, 240);
    }

    @AfterEach
    void closeShell() {
        shell.dispose();
        display.dispose();
    }

    private static RenderScene openFixture() throws IOException {
        return RenderScene.fromSession(SceneSession.of(JtFile.open(FIXTURE)));
    }

    /** Shows the shell and pumps until the widget has its renderer, or gives up. */
    private void realize(Viewer3DPanel panel) {
        shell.setVisible(true);
        for (int wait = 0; wait < 60 && !panel.isRealized(); wait++) {
            if (!display.readAndDispatch()) {
                display.sleep();
            }
        }
        Assumptions.assumeTrue(panel.failureReason() == null,
                "no OpenGL context available here: " + panel.failureReason());
        Assumptions.assumeTrue(panel.isRealized(), "the widget was never asked to paint");
    }

    /**
     * Dragging an arrow moves the selection and leaves the camera alone.
     *
     * <p>The drag session has to be open before the first amount is written, otherwise the size the
     * edit is measured against is whatever the scene happened to hold after that first move, and the
     * handle stops being worth the distance the cursor travelled.</p>
     */
    @Test
    void draggingAHandleMovesTheSelectionInsteadOfTheCamera() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            scene.select(scene.nodes().get(1));
            RecordingHandle renderer = new RecordingHandle(X_ARROW, scene);
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, scene, factoryFor(renderer));
            realize(panel);

            press(panel, 20, 20, BUTTON_LEFT, 0);
            assertTrue(scene.isDragging(), "pressing a handle did not open a drag session");
            move(panel, 40, 20, BUTTON_LEFT, 0);
            move(panel, 60, 20, BUTTON_LEFT, 0);

            // The panel scales the cursor distance into device pixels, so the size of a step belongs to
            // the display; what is pinned here is that each equal step of the cursor is worth one equal
            // step of the handle, which is what makes a drag read as stepless.
            assertEquals(2, renderer.dragSteps.size(), "the handle was not dragged once per move");
            assertTrue(renderer.dragSteps.get(0) > 0.0f, "dragging right moved the handle by "
                    + renderer.dragSteps.get(0));
            assertEquals(renderer.dragSteps.get(0), renderer.dragSteps.get(1), 0.001f,
                    "two equal cursor steps were worth different amounts to the handle");
            assertEquals(0, renderer.rotations, "the camera orbited under a grabbed handle");
            assertEquals(0, renderer.pans, "the camera panned under a grabbed handle");

            release(panel, 60, 20, BUTTON_LEFT, 0);
            assertTrue(!scene.isDragging(), "releasing left the drag session open");
            assertEquals(0, renderer.picks, "the release also picked, replacing the selection being edited");
        }
    }

    /**
     * Out and back puts the part exactly where it was.
     *
     * <p>The scene can only do this if the drag session was already open when the first amount was
     * written: otherwise the size and position the edit is measured against are taken after that first
     * move, and returning the cursor to where it started leaves the part displaced. So the promise is
     * really the panel's, and it is checked through the panel.</p>
     */
    @Test
    void draggingAHandleOutAndBackRestoresThePoseExactly() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            RenderSceneNode node = scene.nodes().get(1);
            scene.select(node);
            RecordingHandle renderer = new RecordingHandle(X_ARROW, scene);
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, scene, factoryFor(renderer));
            realize(panel);

            press(panel, 20, 20, BUTTON_LEFT, 0);
            move(panel, 45, 20, BUTTON_LEFT, 0);
            move(panel, 70, 24, BUTTON_LEFT, 0);
            move(panel, 45, 24, BUTTON_LEFT, 0);
            move(panel, 20, 20, BUTTON_LEFT, 0);
            release(panel, 20, 20, BUTTON_LEFT, 0);

            assertTrue(renderer.dragSteps.size() >= 4, "the drag was too short to prove anything");
            assertEquals(0, scene.editCount(),
                    "a handle dragged out and back left " + scene.editCount() + " edits behind");
        }
    }

    /**
     * A press that hits nothing behaves exactly as it always did: the release picks.
     *
     * <p>The gizmo must not cost anything in select mode, where the scene reports no handles at all and
     * the user only ever wants to highlight a part.</p>
     */
    @Test
    void aPressOffAHandleStillPicks() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            RecordingHandle renderer = new RecordingHandle(null, scene);
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, scene, factoryFor(renderer));
            realize(panel);

            press(panel, 30, 30, BUTTON_LEFT, 0);
            assertEquals(1, renderer.handleQueries, "the panel did not ask what handle was under the cursor");
            release(panel, 30, 30, BUTTON_LEFT, 0);

            assertEquals(1, renderer.picks, "a click away from a handle stopped picking");
            assertTrue(!scene.isDragging(), "a click with no handle opened a drag session");
        }
    }

    /**
     * Alt over a handle still moves the part freely.
     *
     * <p>Alt is the modifier that has meant "move the selection" since before gizmos existed, and it
     * works in every mode. A handle that claimed the press would leave users unable to move a part in
     * any direction the gizmo does not offer.</p>
     */
    @Test
    void altOverAHandleKeepsTheFreeMoveGesture() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            scene.select(scene.nodes().get(1));
            RecordingHandle renderer = new RecordingHandle(X_ARROW, scene);
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, scene, factoryFor(renderer));
            realize(panel);

            press(panel, 20, 20, BUTTON_LEFT, SWT.ALT);
            move(panel, 40, 30, BUTTON_LEFT, SWT.ALT);
            release(panel, 40, 30, BUTTON_LEFT, SWT.ALT);

            assertTrue(renderer.moves > 0, "Alt over a handle lost the free move gesture");
            assertEquals(0, renderer.dragSteps.size(), "Alt grabbed a gizmo handle");
        }
    }

    /**
     * The right button never grabs a handle.
     *
     * <p>It is the pan button today and the context-menu button from the next task on; either way a
     * handle under the cursor must not steal it.</p>
     */
    @Test
    void theRightButtonNeverGrabsAHandle() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            scene.select(scene.nodes().get(1));
            RecordingHandle renderer = new RecordingHandle(X_ARROW, scene);
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, scene, factoryFor(renderer));
            realize(panel);

            press(panel, 20, 20, 2, 0);
            move(panel, 40, 20, 2, 0);
            release(panel, 40, 20, 2, 0);

            assertEquals(0, renderer.dragSteps.size(), "the right button grabbed a gizmo handle");
            assertTrue(renderer.pans > 0, "the right button stopped panning");
        }
    }

    /**
     * Moving the cursor over a handle lights it up without starting a drag.
     *
     * <p>The highlight is the only answer a handle can give before it is grabbed: without it a user cannot
     * tell which of six grips a press would take, and the gizmo reads as a decoration. The hover must also
     * cost nothing while the cursor stays put, so the panel only repeats the question when the grip under
     * the cursor really changed — a cursor sliding along one arrow asks once.</p>
     */
    @Test
    void movingOverAHandleLightsItUpWithoutDraggingIt() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            scene.select(scene.nodes().get(1));
            RecordingHandle renderer = new RecordingHandle(X_ARROW, scene);
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, scene, factoryFor(renderer));
            realize(panel);

            move(panel, 20, 20, 0, 0);
            assertEquals(1, renderer.hovers, "moving over a handle did not light it up");
            assertEquals(X_ARROW, renderer.hovered, "the wrong handle was lit up");
            assertTrue(!scene.isDragging(), "hovering a handle opened a drag session");
            assertEquals(0, renderer.dragSteps.size(), "hovering a handle dragged the selection");

            move(panel, 24, 21, 0, 0);
            move(panel, 28, 22, 0, 0);
            assertEquals(1, renderer.hovers, "a cursor that stayed on the same grip was asked again");

            renderer.handle = null; // the cursor has left the arrow
            move(panel, 120, 120, 0, 0);
            assertEquals(2, renderer.hovers, "leaving the handle did not put it back to rest");
            assertNull(renderer.hovered, "a handle was left lit up after the cursor moved away");
        }
    }

    /**
     * A press does not ask what the cursor is resting on.
     *
     * <p>The press already asks that question once, as a grab. A second answer would be a second hit test
     * for the same pixel, and a hover written at press time would light a handle the press might refuse.</p>
     */
    @Test
    void aPressAsksAboutTheHandleOnce() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            scene.select(scene.nodes().get(1));
            RecordingHandle renderer = new RecordingHandle(X_ARROW, scene);
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, scene, factoryFor(renderer));
            realize(panel);

            press(panel, 20, 20, BUTTON_LEFT, 0);
            assertEquals(0, renderer.hovers, "the press also wrote a hover");
            release(panel, 20, 20, BUTTON_LEFT, 0);
        }
    }

    private static final int BUTTON_LEFT = 1;

    private static void press(Viewer3DPanel panel, int x, int y, int button, int stateMask) {
        panel.mouseDown(event(panel, x, y, button, stateMask));
    }

    private static void move(Viewer3DPanel panel, int x, int y, int button, int stateMask) {
        panel.mouseMove(event(panel, x, y, button, stateMask));
    }

    private static void release(Viewer3DPanel panel, int x, int y, int button, int stateMask) {
        panel.mouseUp(event(panel, x, y, button, stateMask));
    }

    private static MouseEvent event(Viewer3DPanel panel, int x, int y, int button, int stateMask) {
        Event source = new Event();
        source.widget = panel;
        source.x = x;
        source.y = y;
        source.button = button;
        source.stateMask = stateMask;
        return new MouseEvent(source);
    }

    private static RendererFactory factoryFor(RecordingHandle handle) {
        return (scene, surface) -> handle;
    }

    /** A renderer that records which gesture each mouse move turned into. */
    private static final class RecordingHandle implements RendererHandle {

        private GizmoHandle handle;
        private final RenderScene scene;
        private final List<Float> dragSteps = new ArrayList<>();
        private int handleQueries;
        private int rotations;
        private int pans;
        private int moves;
        private int picks;
        /** How often the panel said which handle the cursor is resting on, and what it said last. */
        private int hovers;
        private GizmoHandle hovered;

        private RecordingHandle(GizmoHandle handle, RenderScene scene) {
            this.handle = handle;
            this.scene = scene;
        }

        @Override
        public RenderScene scene() {
            return scene;
        }

        @Override
        public void draw() {
        }

        @Override
        public void rotateBy(float dX, float dY) {
            rotations++;
        }

        @Override
        public void zoomBy(float factor) {
        }

        @Override
        public void zoomAt(float factor, float xPx, float yPx) {
        }

        @Override
        public boolean hasMeasuredScene() {
            return true;
        }

        @Override
        public Viewport viewport() {
            return new Viewport(320, 240);
        }

        @Override
        public void panBy(float dxPixels, float dyPixels) {
            pans++;
        }

        @Override
        public void moveSelectedBy(float dxPixels, float dyPixels) {
            moves++;
        }

        @Override
        public void moveSelectedTowardsViewer(float pixels) {
            moves++;
        }

        @Override
        public void resetView() {
        }

        @Override
        public void fitAll() {
        }

        @Override
        public void fitSelection() {
        }

        @Override
        public void flyTo() {
        }

        @Override
        public void fitVisible() {
        }

        @Override
        public void setCamera(CameraPose pose, Projection projection) {
        }

        @Override
        public OrbitPose orbitPose() {
            return new OrbitPose(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 1.0f);
        }

        @Override
        public CameraPose cameraPose() {
            return new CameraPose(0.0f, 0.0f, 0.0f, 1.0f, 0.0f, 0.0f);
        }

        @Override
        public Projection projection() {
            return new Projection.Perspective(60.0f);
        }

        @Override
        public void setProjection(Projection projection) {
        }

        @Override
        public FramingMode framingMode() {
            return FramingMode.AUTO;
        }

        @Override
        public void setFramingMode(FramingMode mode) {
        }

        @Override
        public void setFaces(boolean enabled) {
        }

        @Override
        public void setEdges(boolean enabled) {
        }

        @Override
        public void setVertices(boolean enabled) {
        }

        @Override
        public void setCoordinateColors(boolean enabled) {
        }

        @Override
        public void setBackgroundColor(float red, float green, float blue, float alpha) {
        }

        @Override
        public void setBackgroundGradient(float bottomRed, float bottomGreen, float bottomBlue,
                float topRed, float topGreen, float topBlue, float alpha) {
        }

        @Override
        public void setGroundGrid(boolean enabled) {
        }

        @Override
        public boolean groundGrid() {
            return false;
        }

        @Override
        public RenderSceneNode pickAt(int x, int y) {
            picks++;
            return null;
        }

        @Override
        public GizmoHandle gizmoHandleAt(int x, int y) {
            handleQueries++;
            return handle;
        }

        @Override
        public GizmoHandle beginGizmoDragAt(int x, int y) {
            handleQueries++;
            if (handle == null || !scene.beginDrag()) {
                return null;
            }
            return handle;
        }

        @Override
        public void setHoveredGizmoHandle(GizmoHandle handle) {
            hovers++;
            hovered = handle;
        }

        @Override
        public void endGizmoDrag() {
            scene.endDrag();
        }

        @Override
        public void dragGizmoBy(GizmoHandle grabbed, float dxPixels, float dyPixels) {
            assertNotNull(grabbed, "the panel dragged a handle it never grabbed");
            dragSteps.add(dxPixels);
            // Stands in for the real renderer's mapping from cursor pixels to scene units: the amount
            // is always measured from the start of the drag, never piled onto the previous one.
            dragged += dxPixels * 0.1f;
            scene.translateSelectedTo(grabbed.axis(), dragged);
        }

        private float dragged;

        @Override
        public RenderCapture capture(int width, int height) {
            return new RenderCapture(width, height, new int[width * height]);
        }

        @Override
        public void close() {
        }
    }
}
