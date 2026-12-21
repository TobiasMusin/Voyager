package io.github.tomusin.voyager.swt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.SceneSession;

/**
 * The camera-hold tick in the controls.
 *
 * <p>Whether the view follows a part being moved is a property of the 3D widget rather than of the
 * scene, so nothing announces it when it changes and this panel has to be handed the widget's setter —
 * exactly the shape that makes an echo loop easy to build. It also starts out on, unlike the grid, so a
 * test that assumes the tick opens unchecked would pass for the wrong reason.</p>
 */
class SceneControlsPanelCameraHoldTest {

    private static final Path FIXTURE =
            Path.of("../core/src/main/resources/9.5/CoffeeMaker.jt").toAbsolutePath().normalize();

    private Display display;
    private Shell shell;

    @BeforeEach
    void openShell() {
        display = new Display();
        shell = new Shell(display);
        shell.setLayout(new FillLayout());
        shell.setSize(600, 400);
    }

    @AfterEach
    void closeShell() {
        shell.dispose();
        display.dispose();
    }

    private static RenderScene openFixture() throws IOException {
        return RenderScene.fromSession(SceneSession.of(JtFile.open(FIXTURE)));
    }

    /** Clicking the tick tells the view, which is the only thing that owns the camera. */
    @Test
    void clickingTheTickTellsTheView() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            SceneControlsPanel panel = new SceneControlsPanel(shell, openFixture());
            List<Boolean> asked = new ArrayList<>();
            panel.setCameraHoldToggle(asked::add);
            shell.open();

            Button tick = holdTick(panel);
            assertTrue(tick.getSelection(), "the controls opened with the camera free to follow");

            tick.setSelection(false);
            tick.notifyListeners(SWT.Selection, new Event());

            assertEquals(List.of(Boolean.FALSE), asked, "clicking the tick did not reach the view");
        }
    }

    /**
     * A view that reports its own state — the context menu, or a host's toolbar — moves the tick without
     * the tick answering back.
     */
    @Test
    void aHoldChangedOutsideThePanelMovesTheTickWithoutEchoing() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            SceneControlsPanel panel = new SceneControlsPanel(shell, openFixture());
            List<Boolean> asked = new ArrayList<>();
            panel.setCameraHoldToggle(asked::add);
            shell.open();

            panel.setCameraHoldSelected(false);

            assertTrue(!panel.cameraHoldSelected(), "the tick still shows the camera as held");
            assertTrue(asked.isEmpty(), "mirroring the view's state sent it back to the view: " + asked);
        }
    }

    /**
     * The tick has to start out agreeing with the widget. A control that opens showing a mode the viewer
     * is not in is worse than no control, because the user's first click then changes nothing they can
     * see.
     */
    @Test
    void theTickOpensInStepWithTheViewer() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            Viewer3DPanel viewer = new Viewer3DPanel(shell, SWT.NONE, openFixture());
            SceneControlsPanel controls = new SceneControlsPanel(shell, SWT.NONE, openFixture());
            shell.open();

            controls.setCameraHoldToggle(viewer::setCameraHoldsWhileManipulating);
            viewer.setCameraHoldListener(controls::setCameraHoldSelected);
            controls.setCameraHoldSelected(viewer.cameraHoldsWhileManipulating());

            assertTrue(controls.cameraHoldSelected(), "the tick disagrees with the viewer's mode");

            holdTick(controls).setSelection(false);
            holdTick(controls).notifyListeners(SWT.Selection, new Event());
            assertTrue(!viewer.cameraHoldsWhileManipulating(), "the tick did not reach the viewer");
        }
    }

    private static Button holdTick(SceneControlsPanel panel) {
        for (Control child : panel.getChildren()) {
            if (child instanceof Button button && "Hold camera".equals(button.getText())) {
                return button;
            }
        }
        throw new IllegalStateException("the controls have no camera-hold tick");
    }
}
