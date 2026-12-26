package io.github.tomusin.voyager.swt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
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
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Widget;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.JtReadOptions;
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
 * The menu the right button opens over the canvas.
 *
 * <p>A context menu is two promises. The first is about the gesture: the right button asks for the menu
 * and takes no other gesture away, while the buttons that already do something keep doing it. The
 * second is about the items: they are the commands the controls strip and the keyboard already offer,
 * they describe the selection as it is now rather than as it was when the menu was built, and choosing
 * one does exactly what the same command does anywhere else in the widget.</p>
 *
 * <p>The menu is never actually shown here. On Windows, showing a popup runs a nested message loop that
 * only ends when someone dismisses the menu, and nothing in a test can reach out and dismiss it. So the
 * tests press the button and look at what the press left behind — the menu the widget created — and they
 * drive the menu's own listeners directly, which is the call the window system makes when a menu is
 * shown or an item is chosen.</p>
 */
class Viewer3DPanelContextMenuTest {

    private static final Path FIXTURE =
            Path.of("../core/src/main/resources/example_block_jt10.3.jt").toAbsolutePath().normalize();

    private static final int BUTTON_LEFT = 1;
    private static final int BUTTON_PAN = 2;
    private static final int BUTTON_MENU = 3;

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

    private static RenderScene openFixture() throws IOException {
        return RenderScene.fromSession(SceneSession.of(JtFile.open(FIXTURE)));
    }

    /**
     * The same file with every tessellation of its {@code RangeLOD} span switched on. The default read
     * keeps only the finest tier that has geometry, so a scene built from it holds one part; a test that
     * needs several things to choose between asks for them by name.
     */
    private static RenderScene openEveryLod() throws IOException {
        return RenderScene.fromSession(
                SceneSession.of(JtFile.open(FIXTURE, JtReadOptions.defaults().withLod("all"))));
    }

    /** The parts of the fixture that draw triangles, in tree order. */
    private static List<RenderSceneNode> geometryOf(RenderScene scene) {
        List<RenderSceneNode> geometry = new ArrayList<>();
        for (RenderSceneNode node : scene.nodes()) {
            if (node.hasGeometry()) {
                geometry.add(node);
            }
        }
        return geometry;
    }

    // ------------------------------------------------------------- the gesture

    /**
     * The right button is the one no gesture uses, so it is free to mean "show me the menu" — and it
     * must mean nothing else: a press that also armed a pan would slide the view under a menu the user
     * is trying to read.
     *
     * <p>The display is never pumped after the right-button press. SWT only shows a queued popup in its
     * next {@code runPopups()} pass, and on Windows that call is {@code TrackPopupMenu}, a nested
     * message loop that does not return until the menu is dismissed — which nothing in a test can do.
     * The press itself is what builds the menu, so the test looks at that instead.</p>
     */
    @Test
    void theRightButtonOpensTheMenuAndArmsNothingElse() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RecordingFactory factory = new RecordingFactory();
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, openFixture(), factory);
            realize(panel);
            pump();

            assertNull(panel.createdContextMenu(), "a menu was built before anyone asked for one");

            press(panel, 20, 20, BUTTON_MENU);
            move(panel, 60, 40, BUTTON_MENU);

            assertSame(panel.contextMenu(), panel.createdContextMenu(),
                    "the right button did not open a menu");
            RecordingHandle renderer = factory.handle;
            assertEquals(0, renderer.pans, "the right button both opened a menu and started a pan");
            assertEquals(0, renderer.handleGrabs, "the right button grabbed a gizmo handle");
        }
    }

    /**
     * The two buttons that already do something must not be interrupted by a menu, or the menu would
     * take the widget over: the middle button pans and the left one orbits and picks.
     */
    @Test
    void theOtherButtonsKeepTheirOwnGestures() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RecordingFactory factory = new RecordingFactory();
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, openFixture(), factory);
            realize(panel);
            pump();

            press(panel, 20, 20, BUTTON_PAN);
            move(panel, 40, 20, BUTTON_PAN);
            release(panel, 40, 20, BUTTON_PAN);

            assertNull(panel.createdContextMenu(), "the middle button opened a menu");
            assertTrue(factory.handle.pans > 0, "the middle button stopped panning");

            press(panel, 20, 20, BUTTON_LEFT);
            move(panel, 40, 20, BUTTON_LEFT);
            release(panel, 40, 20, BUTTON_LEFT);

            assertNull(panel.createdContextMenu(), "the left button opened a menu");
            assertTrue(factory.handle.rotations > 0, "the left button stopped orbiting");

            press(panel, 30, 30, BUTTON_LEFT);
            release(panel, 30, 30, BUTTON_LEFT);

            assertEquals(1, factory.handle.picks, "a left click stopped picking");
        }
    }

    // --------------------------------------------------------------- the items

    /**
     * The menu is the same commands the rest of the widget offers, in the order a person reaches for
     * them: look at the whole thing, look at this part, clear the rest away, take it apart. The grid
     * comes last, behind a separator, because it is a property of the view rather than something done
     * to a selection.
     */
    @Test
    void theMenuOffersTheFiveCommandsInOrder() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, openFixture(), new RecordingFactory());
            realize(panel);

            assertEquals(List.of("Fit all", "Fly to", "Hide all others", "",
                    "Explode selected", "Explode selected and children", "", "Ground grid",
                    "Hold camera while manipulating"),
                    texts(panel.contextMenu()));
        }
    }

    /**
     * The grid item is a tick that says what is on screen and switches it, so the right-click menu can
     * answer "is the grid on?" without the host having wired anything up.
     */
    @Test
    void theGridItemShowsAndChangesWhatTheWidgetIsDrawing() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, openFixture(), new RecordingFactory());
            realize(panel);

            Menu menu = panel.contextMenu();
            show(menu);
            MenuItem grid = item(menu, "Ground grid");
            assertTrue(!grid.getSelection(), "the grid started out switched on");

            grid.setSelection(true);
            choose(grid);
            assertTrue(panel.groundGrid(), "choosing the grid item did not switch it on");
            show(menu);
            assertTrue(grid.getSelection(), "the tick lost the state the widget has");

            panel.setGroundGrid(false);
            show(menu);
            assertTrue(!grid.getSelection(), "the tick kept a state the widget no longer has");
        }
    }

    /**
     * The camera hold is offered in the same place as the grid because it is the other property of the
     * view. It starts out held, which is the mode that keeps a part still under the cursor.
     */
    @Test
    void theCameraHoldItemShowsAndChangesWhatTheWidgetWillDo() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, openFixture(), new RecordingFactory());
            realize(panel);

            Menu menu = panel.contextMenu();
            show(menu);
            MenuItem hold = item(menu, "Hold camera while manipulating");
            assertTrue(hold.getSelection(), "the camera started out free to follow the part");

            hold.setSelection(false);
            choose(hold);
            assertTrue(!panel.cameraHoldsWhileManipulating(), "choosing the hold item did not let go");
            show(menu);
            assertTrue(!hold.getSelection(), "the tick lost the state the widget has");

            panel.setCameraHoldsWhileManipulating(true);
            show(menu);
            assertTrue(hold.getSelection(), "the tick kept a state the widget no longer has");
        }
    }

    /**
     * A control panel showing the hold has to hear about a menu click, otherwise the tick in the toolbar
     * keeps promising the mode the right-click menu just turned off. A host that only sets the hold
     * itself must not hear it back.
     */
    @Test
    void aMenuClickOnTheHoldReportsToTheControlsAndAHostSetterDoesNot() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, openFixture(), new RecordingFactory());
            realize(panel);

            List<Boolean> heard = new ArrayList<>();
            panel.setCameraHoldListener(heard::add);

            MenuItem hold = item(panel.contextMenu(), "Hold camera while manipulating");
            hold.setSelection(false);
            choose(hold);
            assertEquals(List.of(Boolean.FALSE), heard);

            panel.setCameraHoldsWhileManipulating(true);
            assertEquals(1, heard.size(), "a host's own call was echoed back to it: " + heard);
        }
    }

    /**
     * A menu is a window-system resource, so it is built once and its items are kept; rebuilding on
     * every right click would be easier to read and would throw away the item state the user is about
     * to look at.
     */
    @Test
    void theMenuIsBuiltOnceAndReused() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, openFixture(), new RecordingFactory());
            realize(panel);

            assertSame(panel.contextMenu(), panel.contextMenu());
        }
    }

    /**
     * A menu is a window-system resource that SWT only frees with the widget when it was installed
     * through {@code setMenu}. This one is a popup built with {@code new Menu(panel)}, so the panel has
     * to free it itself — otherwise every panel that was ever right-clicked leaks a menu.
     */
    @Test
    void disposingThePanelDisposesTheMenu() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, openFixture(), new RecordingFactory());
            realize(panel);

            Menu menu = panel.contextMenu();
            assertTrue(!menu.isDisposed(), "the menu was gone before the panel was");
            panel.dispose();
            assertTrue(menu.isDisposed(), "the panel left its menu behind");
        }
    }

    /**
     * Four of the six items answer a question about a selection, so they are greyed out when there is
     * none — and their state is settled each time the menu is about to show, not when it was built,
     * because the selection moves between right clicks.
     */
    @Test
    void itemsThatNeedASelectionAreGreyedOutWithoutOne() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, scene, new RecordingFactory());
            realize(panel);
            Menu menu = panel.contextMenu();

            show(menu);
            assertTrue(item(menu, "Fit all").getEnabled(), "fitting the whole scene never needs a selection");
            for (String text : List.of("Fly to", "Hide all others", "Explode selected",
                    "Explode selected and children")) {
                assertTrue(!item(menu, text).getEnabled(), text + " was offered with nothing selected");
            }

            scene.select(geometryOf(scene).get(0));
            show(menu);
            assertTrue(!item(menu, "Explode selected").getEnabled());
            for (String text : List.of("Fly to", "Hide all others", "Explode selected and children")) {
                assertTrue(item(menu, text).getEnabled(), text + " stayed greyed out once a part was selected");
            }
        }
    }

    // ------------------------------------------------------------ what they do

    /**
     * Choosing an item runs the panel's own command, which is the same one the controls strip calls:
     * "Fly to" frames the selection and points the camera at it, drawing a frame first so the fit
     * measures the canvas that is on screen.
     */
    @Test
    void flyToFramesTheSelection() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            RecordingFactory factory = new RecordingFactory();
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, scene, factory);
            realize(panel);
            pump();

            scene.select(geometryOf(scene).get(0));
            Menu menu = panel.contextMenu();
            show(menu);
            factory.handle.calls.clear();
            choose(item(menu, "Fly to"));

            assertEquals(List.of("draw", "flyTo"), factory.handle.calls);
        }
    }

    /**
     * "Fit all" is the way out of a view the user has flown into a single part, so it works with no
     * selection at all, and it frames what is switched on rather than everything the file carried.
     */
    @Test
    void fitAllFramesTheVisibleScene() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            RecordingFactory factory = new RecordingFactory();
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, scene, factory);
            realize(panel);
            pump();

            Menu menu = panel.contextMenu();
            show(menu);
            factory.handle.calls.clear();
            choose(item(menu, "Fit all"));

            assertEquals(List.of("draw", "fitVisible"), factory.handle.calls);
        }
    }

    /**
     * "Hide all others" isolates the selection: the part the user clicked is the only geometry left
     * switched on, and the assemblies it hangs from stay so that the tree still reads.
     */
    @Test
    void hideAllOthersLeavesOnlyTheSelectedPartVisible() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openEveryLod();
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, scene, new RecordingFactory());
            realize(panel);

            List<RenderSceneNode> geometry = geometryOf(scene);
            assertEquals(3, geometry.size(), "the fixture no longer holds three parts");
            RenderSceneNode kept = geometry.get(1);
            scene.select(kept);

            Menu menu = panel.contextMenu();
            show(menu);
            choose(item(menu, "Hide all others"));

            assertEquals(List.of(kept), scene.visibleGeometryNodes(),
                    "isolating a part left other parts switched on");
        }
    }

    /**
     * Both explode entries spread the selected parts apart. Which parts a spread opens is the scene's
     * decision, pinned in the core tests; what is pinned here is that the menu reaches that decision at
     * all, since an item that only looks wired is the worst kind of dead button.
     *
     * <p>The fixture cannot tell the two entries apart: none of its parts has geometry beneath it, so
     * naming the descendants of a selection adds nothing to spread. That is a property of this file, not
     * of the commands.</p>
     */
    @Test
    void bothExplodeEntriesSpreadTheSelectedParts() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openEveryLod();
            Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, scene, new RecordingFactory());
            realize(panel);

            List<RenderSceneNode> geometry = geometryOf(scene);
            scene.setSelection(geometry);

            Menu menu = panel.contextMenu();
            show(menu);
            choose(item(menu, "Explode selected"));
            assertTrue(scene.explosionFactor() > 0.0f, "exploding the selection left the parts together");
            assertEquals(geometry, scene.explosionTargets());

            scene.setExplosionFactor(0.0f);
            show(menu);
            choose(item(menu, "Explode selected and children"));
            assertTrue(scene.explosionFactor() > 0.0f,
                    "exploding the selection with its children left the parts together");
            assertEquals(geometry, scene.explosionTargets());
        }
    }

    @Test
    void keyboardSpreadPreviewsLocksCancelsAndConfirmsWithoutPicking() throws IOException {
        RenderScene scene = openEveryLod();
        Viewer3DPanel panel = new Viewer3DPanel(shell, SWT.NONE, scene, new RecordingFactory());
        realize(panel);
        var parts = geometryOf(scene);
        scene.setSelection(parts);
        scene.setSelectedSpread(0.5f, RenderScene.Axis.Z);
        key(panel, 'e');
        Event move = new Event();
        int start = panel.toControl(display.getCursorLocation()).x;
        move.x = start + 15;
        panel.notifyListeners(SWT.MouseMove, move);
        assertEquals(0.815f, scene.explosionFactor(), 0.0001f);
        move.x = start + 150;
        panel.notifyListeners(SWT.MouseMove, move);
        assertEquals(5.0f, scene.explosionFactor());
        move.x = start - 15;
        panel.notifyListeners(SWT.MouseMove, move);
        assertEquals(0.185f, scene.explosionFactor(), 0.0001f);
        move.x = start;
        panel.notifyListeners(SWT.MouseMove, move);
        assertEquals(0.5f, scene.explosionFactor());
        key(panel, 'x');
        assertEquals(RenderScene.Axis.X, scene.explosionAxis());
        key(panel, 'x');
        assertNull(scene.explosionAxis());
        key(panel, (char) SWT.ESC);
        assertEquals(0.5f, scene.explosionFactor());
        assertEquals(RenderScene.Axis.Z, scene.explosionAxis());
        key(panel, 'e');
        key(panel, 'y');
        Event click = new Event();
        click.button = BUTTON_LEFT;
        panel.notifyListeners(SWT.MouseDown, click);
        panel.notifyListeners(SWT.MouseUp, click);
        assertEquals(RenderScene.Axis.Y, scene.explosionAxis());
        assertEquals(parts, scene.selection());
    }

    private static void key(Viewer3DPanel panel, char character) {
        Event event = new Event();
        event.character = character;
        panel.notifyListeners(SWT.KeyDown, event);
    }

    // ------------------------------------------------------------- the plumbing

    private static List<String> texts(Menu menu) {
        List<String> texts = new ArrayList<>();
        for (MenuItem item : menu.getItems()) {
            texts.add(item.getText());
        }
        return texts;
    }

    /** The item of {@code menu} labelled {@code text}. */
    private static MenuItem item(Menu menu, String text) {
        for (MenuItem item : menu.getItems()) {
            if (text.equals(item.getText())) {
                return item;
            }
        }
        throw new AssertionError("the menu has no item labelled " + text + ": " + texts(menu));
    }

    /**
     * Runs what SWT does when a menu is about to show, without showing it: on Windows a shown popup runs
     * a nested message loop until someone dismisses it, which a test cannot do.
     */
    private static void show(Menu menu) {
        for (Listener listener : menu.getListeners(SWT.Show)) {
            listener.handleEvent(event(SWT.Show, menu));
        }
    }

    /** Runs what SWT does when an item is chosen. */
    private static void choose(MenuItem item) {
        for (Listener listener : item.getListeners(SWT.Selection)) {
            listener.handleEvent(event(SWT.Selection, item));
        }
    }

    private static Event event(int type, Widget widget) {
        Event event = new Event();
        event.type = type;
        event.widget = widget;
        return event;
    }

    private static void press(Viewer3DPanel panel, int x, int y, int button) {
        panel.mouseDown(mouseEvent(panel, x, y, button));
    }

    private static void move(Viewer3DPanel panel, int x, int y, int button) {
        panel.mouseMove(mouseEvent(panel, x, y, button));
    }

    private static void release(Viewer3DPanel panel, int x, int y, int button) {
        panel.mouseUp(mouseEvent(panel, x, y, button));
    }

    private static MouseEvent mouseEvent(Viewer3DPanel panel, int x, int y, int button) {
        Event source = new Event();
        source.widget = panel;
        source.x = x;
        source.y = y;
        source.button = button;
        return new MouseEvent(source);
    }

    /** A factory that hands out one recording handle, so the test can read what it was asked for. */
    private static final class RecordingFactory implements RendererFactory {
        private RecordingHandle handle;

        @Override
        public RendererHandle create(RenderScene scene, GraphicsSurface surface) {
            handle = new RecordingHandle(scene);
            return handle;
        }
    }

    /** A renderer that records the order it was asked to do things in, and how often. */
    private static final class RecordingHandle implements RendererHandle {
        private final List<String> calls = new ArrayList<>();
        private final RenderScene scene;
        private int pans;
        private int rotations;
        private int picks;
        private int handleGrabs;
        private boolean groundGrid;
        private FramingMode framing = FramingMode.AUTO;

        private RecordingHandle(RenderScene scene) {
            this.scene = scene;
        }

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
            return scene;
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
            groundGrid = enabled;
        }

        @Override
        public boolean groundGrid() {
            return groundGrid;
        }

        @Override
        public RenderSceneNode pickAt(int x, int y) {
            picks++;
            return null;
        }

        @Override
        public GizmoHandle gizmoHandleAt(int x, int y) {
            return null;
        }

        @Override
        public GizmoHandle beginGizmoDragAt(int x, int y) {
            handleGrabs++;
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
}
