package io.github.tomusin.voyager.swt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import io.github.tomusin.voyager.core.render.MarqueeScope;
import io.github.tomusin.voyager.core.render.OrbitPose;
import io.github.tomusin.voyager.core.render.Projection;
import io.github.tomusin.voyager.core.render.RenderCapture;
import io.github.tomusin.voyager.core.render.RendererFactory;
import io.github.tomusin.voyager.core.render.RendererHandle;
import io.github.tomusin.voyager.core.render.Viewport;
import io.github.tomusin.voyager.core.render.gizmo.GizmoHandle;

/**
 * What the mouse does while box select is on.
 *
 * <p>A rubber band takes the left drag away from the camera, which is the one gesture a 3D view uses
 * most, so the whole value of the feature is that it only does that when it was asked for and that a
 * click is still a click. Each test pins one way the two gestures could be confused.</p>
 */
class Viewer3DPanelMarqueeTest {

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
     * A band is painted while the button is down and the parts it covers are selected on release.
     *
     * <p>The camera must not move under the band: the two gestures share the left button, and a view
     * that orbits while being boxed around is unusable. The band is also dropped at the end, or the
     * rectangle would sit on the screen long after the user let go.</p>
     */
    @Test
    void aBandSelectsWhatItCoversAndLeavesTheCameraAlone() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            RenderSceneNode first = scene.nodes().get(1);
            RenderSceneNode second = scene.nodes().get(2);
            RecordingHandle renderer = new RecordingHandle(List.of(first, second));
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, scene, factoryFor(renderer));
            realize(panel);
            panel.setMarqueeSelecting(true);

            press(panel, 20, 20, BUTTON_LEFT, 0);
            move(panel, 60, 50, BUTTON_LEFT, 0);
            move(panel, 120, 100, BUTTON_LEFT, 0);
            assertTrue(renderer.bands.size() >= 2, "the band was not repainted as the cursor moved");
            int[] last = renderer.bands.get(renderer.bands.size() - 1);
            assertTrue(last[2] > last[0] && last[3] > last[1],
                    "the band did not follow the cursor: " + List.of(last[0], last[1], last[2], last[3]));
            assertEquals(0, renderer.rotations, "the camera orbited while a band was being dragged");

            release(panel, 120, 100, BUTTON_LEFT, 0);
            assertEquals(1, renderer.queries, "the release did not ask what the band covered");
            assertEquals(0, renderer.picks, "a band release also picked, replacing the group just built");
            assertEquals(List.of(first, second), List.copyOf(scene.selection()));
            assertEquals(1, renderer.cleared, "the band was left on screen after the release");
        }
    }

    /**
     * Ctrl keeps the group and adds the band to it.
     *
     * <p>Several bands are how anyone actually selects thirty parts, and a second band that threw the
     * first away would make the gesture useless.</p>
     */
    @Test
    void ctrlAddsTheBandToWhatWasAlreadySelected() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            RenderSceneNode kept = scene.nodes().get(1);
            RenderSceneNode found = scene.nodes().get(2);
            scene.select(kept);
            RecordingHandle renderer = new RecordingHandle(List.of(found));
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, scene, factoryFor(renderer));
            realize(panel);
            panel.setMarqueeSelecting(true);

            press(panel, 10, 10, BUTTON_LEFT, 0);
            move(panel, 150, 150, BUTTON_LEFT, SWT.CONTROL);
            release(panel, 150, 150, BUTTON_LEFT, SWT.CONTROL);

            assertTrue(scene.selection().contains(kept), "a band held with Ctrl dropped the earlier pick");
            assertTrue(scene.selection().contains(found), "a band held with Ctrl did not add what it found");
            assertTrue(renderer.bands.get(renderer.bands.size() - 1)[4] == 1,
                    "the band was not painted as an addition while Ctrl was held");
        }
    }

    /**
     * A press that is not moved is still a click, even with box select on.
     *
     * <p>Box select is a mode a user leaves on, and it must not cost them the ability to pick one part
     * the way they always did.</p>
     */
    @Test
    void aClickWithBoxSelectOnStillPicks() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            RecordingHandle renderer = new RecordingHandle(List.of(scene.nodes().get(1)));
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, scene, factoryFor(renderer));
            realize(panel);
            panel.setMarqueeSelecting(true);

            press(panel, 40, 40, BUTTON_LEFT, 0);
            release(panel, 40, 40, BUTTON_LEFT, 0);

            assertEquals(1, renderer.picks, "a click with box select on stopped picking");
            assertEquals(0, renderer.queries, "a click asked the whole scene what was near one pixel");
        }
    }

    /**
     * With box select off, which is how the view starts, a left drag orbits exactly as before.
     *
     * <p>The feature must cost nothing for a user who never heard of it.</p>
     */
    @Test
    void aDragWithBoxSelectOffStillOrbits() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            RecordingHandle renderer = new RecordingHandle(List.of(scene.nodes().get(1)));
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, scene, factoryFor(renderer));
            realize(panel);
            assertFalse(panel.marqueeSelecting(), "box select started on");

            press(panel, 20, 20, BUTTON_LEFT, 0);
            move(panel, 80, 60, BUTTON_LEFT, 0);
            release(panel, 80, 60, BUTTON_LEFT, 0);

            assertTrue(renderer.rotations > 0, "a left drag stopped orbiting");
            assertEquals(0, renderer.bands.size(), "a band was painted without being asked for");
            assertEquals(0, renderer.queries, "the scene was searched for a band that was never drawn");
        }
    }

    /**
     * Alt keeps the free move gesture even with box select on.
     *
     * <p>Alt has meant "move the selection" since before the gizmo existed and works in every mode; a
     * band that swallowed it would take a gesture away from users who turned box select on for other work.</p>
     */
    @Test
    void altStillMovesThePartWithBoxSelectOn() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            RecordingHandle renderer = new RecordingHandle(List.of(scene.nodes().get(1)));
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, scene, factoryFor(renderer));
            realize(panel);
            panel.setMarqueeSelecting(true);

            press(panel, 20, 20, BUTTON_LEFT, SWT.ALT);
            move(panel, 70, 40, BUTTON_LEFT, SWT.ALT);
            release(panel, 70, 40, BUTTON_LEFT, SWT.ALT);

            assertTrue(renderer.moves > 0, "Alt lost the free move gesture to the band");
            assertEquals(0, renderer.bands.size(), "Alt started a band instead of a move");
        }
    }

    /**
     * The {@code b} key flips box select and tells the host it did.
     *
     * <p>The key changes the state behind a toolbar button's back, and a button left showing the value
     * from before the key lies about what the mouse would do.</p>
     */
    @Test
    void theBKeyFlipsBoxSelectAndReportsIt() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            RecordingHandle renderer = new RecordingHandle(List.of());
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, scene, factoryFor(renderer));
            realize(panel);

            List<Boolean> heard = new ArrayList<>();
            panel.setMarqueeListener(heard::add);
            key(panel, 'b');
            assertTrue(panel.marqueeSelecting(), "b did not turn box select on");
            key(panel, 'b');
            assertFalse(panel.marqueeSelecting(), "b did not turn box select back off");
            assertEquals(List.of(Boolean.TRUE, Boolean.FALSE), heard);
        }
    }

    /**
     * Turning box select off while a band is open drops the band.
     *
     * <p>A host can flip the mode from its own toolbar with the mouse still down on the canvas; a
     * rectangle left floating over the picture would never come back.</p>
     */
    @Test
    void switchingBoxSelectOffDropsAnOpenBand() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            RecordingHandle renderer = new RecordingHandle(List.of());
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, scene, factoryFor(renderer));
            realize(panel);
            panel.setMarqueeSelecting(true);

            press(panel, 20, 20, BUTTON_LEFT, 0);
            move(panel, 90, 90, BUTTON_LEFT, 0);
            panel.setMarqueeSelecting(false);
            assertEquals(1, renderer.cleared, "a band survived being switched off");

            release(panel, 90, 90, BUTTON_LEFT, 0);
            assertEquals(0, renderer.queries, "a band that was switched off still selected");
        }
    }

    /**
     * The scope the toolbar offers has to reach the renderer with the query, and the answer has to
     * default to the parts rather than the whole structure.
     */
    @Test
    void aBandAsksAtTheScopeTheHostChoseAndAtThePartsByDefault() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            RecordingHandle renderer = new RecordingHandle(List.of());
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, scene, factoryFor(renderer));
            realize(panel);
            panel.setMarqueeSelecting(true);
            assertEquals(MarqueeScope.LEAVES, panel.marqueeScope(),
                    "a band defaults to the parts it was drawn around, not the structure above them");

            press(panel, 20, 20, BUTTON_LEFT, 0);
            move(panel, 90, 90, BUTTON_LEFT, 0);
            release(panel, 90, 90, BUTTON_LEFT, 0);
            assertEquals(MarqueeScope.LEAVES, renderer.scope);

            panel.setMarqueeScope(MarqueeScope.GROUPS);
            press(panel, 20, 20, BUTTON_LEFT, 0);
            move(panel, 90, 90, BUTTON_LEFT, 0);
            release(panel, 90, 90, BUTTON_LEFT, 0);
            assertEquals(MarqueeScope.GROUPS, renderer.scope, "the host's scope never reached the query");
        }
    }

    /**
     * The pointer is the only thing that tells a user the left drag has been taken away from the
     * camera, so it has to change while box select is armed and change back when it is not.
     */
    @Test
    void boxSelectArmedShowsTheCrossCursorAndGivesTheArrowBack() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, scene,
                    factoryFor(new RecordingHandle(List.of())));
            realize(panel);
            assertNull(panel.getCursor(), "an ordinary view keeps the system pointer");

            panel.setMarqueeSelecting(true);
            assertNotNull(panel.getCursor(), "box select armed left the pointer as an arrow");

            panel.setMarqueeSelecting(false);
            assertNull(panel.getCursor(), "the pointer stayed a cross after box select was switched off");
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

    private static void key(Viewer3DPanel panel, char character) {
        Event source = new Event();
        source.widget = panel;
        source.character = character;
        panel.notifyListeners(SWT.KeyDown, source);
    }

    private static RendererFactory factoryFor(RecordingHandle handle) {
        return (scene, surface) -> handle;
    }

    /**
     * A renderer that answers one band with a fixed list of parts and records the gesture.
     *
     * <p>The band is kept as five numbers — the two corners in device pixels and whether it was an
     * addition — because the widget, not the renderer, decides what a drag means.</p>
     */
    private static final class RecordingHandle implements RendererHandle {

        private final List<RenderSceneNode> found;
        private final List<int[]> bands = new ArrayList<>();
        private int queries;
        private MarqueeScope scope;
        private int cleared;
        private int rotations;
        private int picks;
        private int moves;

        private RecordingHandle(List<RenderSceneNode> found) {
            this.found = found;
        }

        @Override
        public RenderScene scene() {
            throw new UnsupportedOperationException("the panel never asks a renderer for its scene");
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
        public List<RenderSceneNode> nodesWithin(int x0, int y0, int x1, int y1, MarqueeScope scope) {
            queries++;
            this.scope = scope;
            return found;
        }

        @Override
        public void showMarquee(int x0, int y0, int x1, int y1, boolean additive) {
            bands.add(new int[] {x0, y0, x1, y1, additive ? 1 : 0});
        }

        @Override
        public void clearMarquee() {
            cleared++;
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
        public void setHoveredGizmoHandle(GizmoHandle handle) {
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
}
