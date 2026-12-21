package io.github.tomusin.voyager.swt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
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
 * Who is allowed to ask the widget for a frame.
 *
 * <p>The widget draws on demand, which is the right economy right up until something the user can see
 * changes and nobody asks: a selection made in a model tree, a part hidden by a handler, a saved
 * selection restored. The scene is re-read every frame, so those changes are not missed — they are
 * merely late, and only appear when the mouse next moves the camera. These tests pin the promise that
 * the scene itself is a caller: it says what changed, and the widget turns that into one frame request
 * however many nodes were involved.</p>
 */
class Viewer3DPanelRedrawTest {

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

    /** Opens the shipped fixture; the caller closes the snapshot when done. */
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

    /** Runs the display until nothing is queued, which is how a queued frame gets its turn. */
    private void pump() {
        for (int round = 0; round < 20; round++) {
            while (display.readAndDispatch()) {
                // drain the queue
            }
        }
    }

    /** Counts the frames the widget asked its renderer for. */
    private static final class CountingFactory implements RendererFactory {
        private int draws;

        @Override
        public RendererHandle create(RenderScene scene, GraphicsSurface surface) {
            return new CountingHandle(scene, this);
        }
    }

    /** A renderer that does nothing but report that it drew, so a test can count frames. */
    private record CountingHandle(RenderScene scene, CountingFactory factory) implements RendererHandle {

        @Override
        public void draw() {
            factory.draws++;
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
            return false;
        }

        @Override
        public Viewport viewport() {
            return new Viewport(0, 0);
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

    @Test
    void aSelectionMadeOutsideTheWidgetAsksForAFrame() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            CountingFactory factory = new CountingFactory();
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, scene, factory);
            realize(panel);
            RenderSceneNode node = scene.nodes().get(1);
            pump();
            int framesBefore = factory.draws;

            scene.select(node);
            pump();

            assertTrue(factory.draws > framesBefore,
                    "a selection nobody drew for stays invisible until the camera next moves");
        }
    }

    /**
     * A file load announces a change per node, and a tree selection can arrive as a batch. One frame
     * per announcement would redraw the whole part once per shape, so the widget collapses a burst
     * into a single frame — and still asks again for the next one.
     */
    @Test
    void aBurstOfSceneChangesCostsOneFrame() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            Assumptions.assumeTrue(scene.nodes().size() > 4, "the fixture has too few nodes to batch");
            CountingFactory factory = new CountingFactory();
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, scene, factory);
            realize(panel);
            List<RenderSceneNode> nodes = scene.nodes().subList(1, 5);
            pump();
            int framesBefore = factory.draws;

            for (RenderSceneNode node : nodes) {
                scene.addToSelection(node);
            }
            pump();
            int afterBurst = factory.draws;
            assertTrue(afterBurst > framesBefore, "a burst of scene changes asked for no frame at all");
            assertTrue(afterBurst - framesBefore <= 1,
                    "four scene changes drew " + (afterBurst - framesBefore) + " frames");

            scene.clearSelection();
            pump();

            assertTrue(factory.draws > afterBurst,
                    "the frame already taken left the widget deaf to the next change");
        }
    }

    @Test
    void aSceneSwapListensToTheNewSceneAndNotTheOldOne() throws IOException {
        try (JtSnapshot firstFile = JtFile.open(FIXTURE); JtSnapshot secondFile = JtFile.open(FIXTURE)) {
            RenderScene first = RenderScene.fromSession(SceneSession.of(firstFile));
            RenderScene second = RenderScene.fromSession(SceneSession.of(secondFile));
            CountingFactory factory = new CountingFactory();
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, first, factory);
            realize(panel);
            RenderSceneNode retired = first.nodes().get(1);

            panel.setScene(second);
            RenderSceneNode loaded = second.nodes().get(1);
            pump();
            int framesBefore = factory.draws;

            second.select(loaded);
            pump();
            assertTrue(factory.draws > framesBefore, "the scene handed over was never listened to");

            int afterSwap = factory.draws;
            first.select(retired);
            pump();
            assertEquals(afterSwap, factory.draws,
                    "the scene that was replaced still asks this widget for frames");
        }
    }
}
