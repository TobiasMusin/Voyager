package io.github.tomusin.voyager.swt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Display;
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

/**
 * What a fit is measured against, and when the camera is allowed to follow the canvas.
 *
 * <p>A fit answers "how far back do I have to be for the part to fit in this window", so the window it
 * is asked about has to be the one on screen. The renderer only knows the viewport of the frame it last
 * drew, which is a fact from the past: a widget that has been laid out, split or resized since then
 * would otherwise be fitted to a canvas that no longer exists, and a part loaded into a canvas that is
 * still being arranged lands at the size of whatever placeholder was measured. These tests pin the two
 * halves of the promise: a fit draws a frame first so it measures the canvas as it is now, and a resize
 * re-frames only while the widget still owns the camera, so a view somebody moved stays put.</p>
 */
class Viewer3DPanelFitTest {

    private static final Path FIXTURE =
            Path.of("../core/src/main/resources/example_block_jt10.3.jt").toAbsolutePath().normalize();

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

    /** Runs the display until nothing is queued. */
    private void pump() {
        for (int round = 0; round < 20; round++) {
            while (display.readAndDispatch()) {
                // drain the queue
            }
        }
    }

    /** A renderer that records the order it was asked to do things in. */
    private static final class RecordingHandle implements RendererHandle {
        private final List<String> calls = new ArrayList<>();
        private FramingMode framing = FramingMode.AUTO;

        private void note(String call) {
            calls.add(call);
        }

        @Override
        public void draw() {
            note("draw");
        }

        @Override
        public void fitAll() {
            note("fitAll");
        }

        @Override
        public void fitSelection() {
            note("fitSelection");
        }

        @Override
        public void flyTo() {
            note("flyTo");
        }

        @Override
        public void fitVisible() {
            note("fitVisible");
        }

        @Override
        public void setFramingMode(FramingMode mode) {
            framing = mode;
        }

        @Override
        public FramingMode framingMode() {
            return framing;
        }

        @Override
        public RenderScene scene() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void rotateBy(float dX, float dY) {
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
            return new Viewport(960, 600);
        }

        @Override
        public void panBy(float dxPixels, float dyPixels) {
        }

        @Override
        public void moveSelectedBy(float dxPixels, float dyPixels) {
        }

        @Override
        public void moveSelectedTowardsViewer(float pixels) {
        }

        @Override
        public void resetView() {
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
            return null;
        }

        @Override
        public GizmoHandle gizmoHandleAt(int x, int y) {
            return null;
        }

        @Override
        public GizmoHandle beginGizmoDragAt(int x, int y) {
            return null;
        }

        @Override
        public void endGizmoDrag() {
        }

        @Override
        public void dragGizmoBy(GizmoHandle handle, float dxPixels, float dyPixels) {
        }

        @Override
        public RenderCapture capture(int width, int height) {
            return new RenderCapture(width, height, new int[width * height]);
        }

        @Override
        public void close() {
        }
    }

    /** A factory that hands out one recording handle, so the test can read what it was asked for. */
    private static final class RecordingFactory implements RendererFactory {
        private RecordingHandle handle;

        @Override
        public RendererHandle create(RenderScene scene, GraphicsSurface surface) {
            handle = new RecordingHandle();
            return handle;
        }
    }

    private static RenderScene openFixture() throws IOException {
        return RenderScene.fromSession(SceneSession.of(JtFile.open(FIXTURE)));
    }

    /**
     * A fit is a question about the window, and the renderer's only knowledge of the window is the
     * frame it last drew. So the widget has to put a frame up first: a fit asked for after a layout
     * pass would otherwise measure a viewport from before it, which is how a freshly loaded part ends
     * up a thumbnail in a canvas that has since grown tall.
     */
    @Test
    void aFitDrawsTheFrameItIsMeasuredAgainst() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RecordingFactory factory = new RecordingFactory();
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, openFixture(), factory);
            realize(panel);
            pump();
            factory.handle.calls.clear();

            panel.fitAll();

            assertEquals(List.of("draw", "fitVisible"), factory.handle.calls,
                    "a fit that does not draw first measures a viewport that may no longer exist");
        }
    }

    /**
     * "Fit all" means "make the part I am looking at fill the canvas". An assembly carries hardware
     * that was switched off in the tree, and framing that as well leaves the visible part a thumbnail,
     * so the widget asks for the fit of the geometry that is switched on.
     */
    @Test
    void fittingAllFramesTheVisibleGeometryNotTheWholeLoadedScene() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RecordingFactory factory = new RecordingFactory();
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, openFixture(), factory);
            realize(panel);
            pump();
            factory.handle.calls.clear();

            panel.fitAll();

            assertTrue(factory.handle.calls.contains("fitVisible"),
                    "fitting all framed the hidden parts too");
            assertTrue(!factory.handle.calls.contains("fitAll"),
                    "fitting all measured the whole loaded scene");
        }
    }

    /**
     * The same promise for a fit of the selection, which is the button a user presses after picking a
     * part in a tree.
     */
    @Test
    void aFitOfTheSelectionDrawsTheFrameItIsMeasuredAgainst() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RecordingFactory factory = new RecordingFactory();
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, openFixture(), factory);
            realize(panel);
            pump();
            factory.handle.calls.clear();

            panel.fitSelection();

            assertEquals(List.of("draw", "fitSelection"), factory.handle.calls,
                    "a fit of the selection that does not draw first measures a stale viewport");
        }
    }

    /**
     * While the widget owns the camera, the part is meant to fill the canvas, so a canvas that changes
     * shape needs a new distance: a part fitted to a wide canvas overflows a tall one. Once somebody
     * has taken the camera over — a pan, a wheel zoom, a camera the host set — the picture is theirs
     * and a resize must leave it exactly where they put it.
     */
    @Test
    void aResizeReframesOnlyWhileTheWidgetOwnsTheCamera() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RecordingFactory factory = new RecordingFactory();
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, openFixture(), factory);
            realize(panel);
            pump();

            shell.setSize(300, 600);
            pump();
            assertTrue(factory.handle.calls.contains("fitVisible"),
                    "a canvas that grew tall left the part at the size the old canvas asked for");

            factory.handle.calls.clear();
            panel.setFramingMode(FramingMode.MANUAL);
            pump();
            factory.handle.calls.clear();

            shell.setSize(900, 300);
            pump();
            assertTrue(!factory.handle.calls.contains("fitVisible"),
                    "a resize took back a camera the host had already taken over");
        }
    }
}
