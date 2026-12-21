package io.github.tomusin.voyager.swt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.BoundingBox;
import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.core.render.CameraPose;
import io.github.tomusin.voyager.core.render.FramingMode;
import io.github.tomusin.voyager.core.render.OrbitPose;
import io.github.tomusin.voyager.core.render.Projection;
import io.github.tomusin.voyager.viewer.render.ViewerRendererFactory;

/**
 * What a host is allowed to ask a view before it has ever drawn a frame.
 *
 * <p>An application builds its workbench and configures the 3D view in the same pass: it sets a
 * background, chooses a projection, asks where the camera is so it can line a second view up with the
 * first. None of that may depend on a paint having happened, because the workbench does the asking
 * before the shell is on screen. These tests pin the two promises the widget makes to make that
 * possible: it holds whatever the host handed it until there is a renderer to hand it to, and it can
 * answer a camera question out of the scene itself.</p>
 */
class Viewer3DPanelViewStateTest {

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

    /** Shows the shell and pumps until the widget has its context, or gives up. */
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

    @Test
    void aViewThatHasNeverDrawnStillAnswersWhereTheCameraIs() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            Viewer3DPanel panel = new Viewer3DPanel(shell, openFixture(), new ViewerRendererFactory());
            assertNull(panel.renderer(), "the widget built its renderer before it was shown");

            CameraPose pose = panel.cameraPose();
            BoundingBox bounds = panel.scene().visibleGeometryBounds();
            assertTrue(bounds.isValid(), "the fixture answered with no box");
            assertEquals(bounds.centerX(), pose.pivotX(), 1e-3f);
            assertEquals(bounds.centerY(), pose.pivotY(), 1e-3f);
            assertEquals(bounds.centerZ(), pose.pivotZ(), 1e-3f);
            assertEquals(OrbitPose.DEFAULT_ZOOM * bounds.extent(), pose.distance(), 1e-3f);
        }
    }

    @Test
    void aViewWithNothingMeasuredYetAnswersWithAUsableCamera() {
        Viewer3DPanel panel = new Viewer3DPanel(shell,
                RenderScene.fromSessions(List.of()), new ViewerRendererFactory());

        CameraPose pose = panel.cameraPose();
        assertTrue(pose.distance() > 0.0f, "an empty scene answered with a distance that cannot be used");
        assertEquals(pose, panel.cameraPose(), "asking twice gave two different cameras");
    }

    @Test
    void askingForAFrameTellsTheHostWhetherTheViewCanDraw() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            Viewer3DPanel panel = new Viewer3DPanel(shell, openFixture(), new ViewerRendererFactory());

            boolean drawn = panel.drawNow();

            Assumptions.assumeTrue(panel.failureReason() == null,
                    "no OpenGL context available here: " + panel.failureReason());
            assertTrue(drawn, "a canvas the platform accepted still answered that it could not draw");
            assertTrue(panel.isRealized(), "drawing a frame left the canvas reporting no renderer");
        }
    }

    @Test
    void aCameraTheHostSetWinsOverTheOneGuessedFromTheScene() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            Viewer3DPanel panel = new Viewer3DPanel(shell, openFixture(), new ViewerRendererFactory());
            CameraPose wanted = new CameraPose(1.0f, 2.0f, 3.0f, 25.0f, 10.0f, -70.0f);

            panel.setCamera(wanted, new Projection.Orthographic(40.0f));

            assertEquals(wanted, panel.cameraPose());
            assertEquals(new Projection.Orthographic(40.0f), panel.projection());
            assertEquals(FramingMode.MANUAL, panel.framingMode(),
                    "a handed-over camera left the view framing itself");
        }
    }

    @Test
    void aCameraSetBeforeTheFirstFrameSurvivesTheContextBeingBuilt() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            Viewer3DPanel panel = new Viewer3DPanel(shell, openFixture(), new ViewerRendererFactory());
            CameraPose wanted = new CameraPose(4.0f, 5.0f, 6.0f, 30.0f, -15.0f, 80.0f);
            panel.setBackgroundColor(0.25f, 0.5f, 0.75f, 1.0f);
            panel.setCamera(wanted, new Projection.Orthographic(40.0f));

            realize(panel);
            assertNotNull(panel.renderer());

            CameraPose drawn = panel.cameraPose();
            assertEquals(wanted.pivotX(), drawn.pivotX(), 1e-3f);
            assertEquals(wanted.pivotY(), drawn.pivotY(), 1e-3f);
            assertEquals(wanted.pivotZ(), drawn.pivotZ(), 1e-3f);
            assertEquals(wanted.distance(), drawn.distance(), 1e-3f);
            assertEquals(wanted.rotationX(), drawn.rotationX(), 1e-3f);
            assertEquals(wanted.rotationY(), drawn.rotationY(), 1e-3f);
            assertEquals(new Projection.Orthographic(40.0f), panel.projection());
            assertEquals(FramingMode.MANUAL, panel.framingMode());
        }
    }

    /**
     * Choosing a projection is not the same as taking over the camera. A host that switches to a
     * parallel view has said nothing about where the camera is, so the view must keep framing itself;
     * otherwise the projection is computed from a distance nobody measured and the part ends up outside
     * the picture with no fit able to bring it back.
     */
    @Test
    void choosingAProjectionDoesNotTakeOverTheCamera() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            Viewer3DPanel panel = new Viewer3DPanel(shell, openFixture(), new ViewerRendererFactory());
            realize(panel);

            panel.setProjection(new Projection.Orthographic(40.0f));

            assertEquals(new Projection.Orthographic(40.0f), panel.projection());
            assertEquals(FramingMode.AUTO, panel.framingMode(),
                    "switching the projection left the view framing itself over its own camera");
        }
    }

    @Test
    void aSceneSwapKeepsWhatTheHostConfigured() throws IOException {
        try (JtSnapshot first = JtFile.open(FIXTURE); JtSnapshot second = JtFile.open(FIXTURE)) {
            Viewer3DPanel panel = new Viewer3DPanel(shell,
                    RenderScene.fromSession(SceneSession.of(first)), new ViewerRendererFactory());
            realize(panel);
            CameraPose wanted = new CameraPose(7.0f, 8.0f, 9.0f, 12.0f, 3.0f, -4.0f);
            panel.setCamera(wanted, null);

            panel.setScene(RenderScene.fromSession(SceneSession.of(second)));

            CameraPose drawn = panel.cameraPose();
            assertEquals(wanted.pivotX(), drawn.pivotX(), 1e-3f);
            assertEquals(wanted.pivotY(), drawn.pivotY(), 1e-3f);
            assertEquals(wanted.pivotZ(), drawn.pivotZ(), 1e-3f);
            assertEquals(wanted.distance(), drawn.distance(), 1e-3f);
            assertEquals(FramingMode.MANUAL, panel.framingMode(),
                    "the new scene came up framing itself over the host's camera");
        }
    }

    /**
     * The grid is the view's, not the scene's, so a host that switched it on keeps it when it loads
     * another part — the same promise the camera makes, and the one a workbench with a saved "show the
     * grid" setting depends on.
     */
    @Test
    void theGroundGridSurvivesASceneSwap() throws IOException {
        try (JtSnapshot first = JtFile.open(FIXTURE); JtSnapshot second = JtFile.open(FIXTURE)) {
            Viewer3DPanel panel = new Viewer3DPanel(shell,
                    RenderScene.fromSession(SceneSession.of(first)), new ViewerRendererFactory());
            realize(panel);
            panel.setGroundGrid(true);

            panel.setScene(RenderScene.fromSession(SceneSession.of(second)));

            assertTrue(panel.groundGrid(), "loading another part switched the grid off");
        }
    }

    /**
     * A grid asked for before the widget has ever been shown has to reach the renderer that is built
     * later, exactly like a background colour: a workbench configures its view in the same pass that
     * restores a saved layout.
     */
    @Test
    void aGridAskedForBeforeTheFirstFrameSurvivesTheContextBeingBuilt() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            Viewer3DPanel panel = new Viewer3DPanel(shell, openFixture(), new ViewerRendererFactory());
            assertTrue(!panel.groundGrid(), "a view started out drawing a grid nobody asked for");
            panel.setGroundGrid(true);

            realize(panel);
            assertNotNull(panel.renderer());
            assertTrue(panel.groundGrid(), "the grid was forgotten when the context arrived");
        }
    }

    /**
     * The camera hold is how the user expects a drag to behave, so losing it on a scene swap would
     * silently change a gesture they are in the middle of practising.
     */
    @Test
    void theCameraHoldSurvivesASceneSwap() throws IOException {
        try (JtSnapshot first = JtFile.open(FIXTURE); JtSnapshot second = JtFile.open(FIXTURE)) {
            Viewer3DPanel panel = new Viewer3DPanel(shell,
                    RenderScene.fromSession(SceneSession.of(first)), new ViewerRendererFactory());
            realize(panel);
            panel.setCameraHoldsWhileManipulating(false);

            panel.setScene(RenderScene.fromSession(SceneSession.of(second)));

            assertTrue(!panel.cameraHoldsWhileManipulating(), "loading another part took the camera back");
        }
    }

    /**
     * A host that picks the mode while building its view — the common case, a saved preference applied
     * in the same pass that restores a layout — has to land on that mode once the context exists.
     */
    @Test
    void aCameraHoldAskedForBeforeTheFirstFrameSurvivesTheContextBeingBuilt() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            Viewer3DPanel panel = new Viewer3DPanel(shell, openFixture(), new ViewerRendererFactory());
            assertTrue(panel.cameraHoldsWhileManipulating(),
                    "a view started out with the camera free to follow the part");
            panel.setCameraHoldsWhileManipulating(false);

            realize(panel);
            assertNotNull(panel.renderer());
            assertTrue(!panel.cameraHoldsWhileManipulating(),
                    "the mode was forgotten when the context arrived");
        }
    }
}