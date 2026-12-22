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
 * The mode radio in the controls.
 *
 * <p>Which mode the scene is in decides whether the 3D view draws a gizmo at all, so the radio has to
 * work in both directions: clicking it has to tell the scene, and a scene told by something else — a
 * host, or a shortcut key added later — has to move the radio. The second half is the easy one to lose,
 * because a radio that only ever writes leaves the controls claiming a mode the view is not honouring.</p>
 */
class SceneControlsPanelModeTest {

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

    /** Runs the display until nothing is queued, which is how an announced change reaches the panel. */
    private void pump() {
        for (int round = 0; round < 20; round++) {
            while (display.readAndDispatch()) {
                // drain the queue
            }
        }
    }

    /** Clicking "Move" puts the scene into translate mode. */
    @Test
    void clickingMovePutsTheSceneIntoTranslateMode() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            shell.open();

            Button move = modeButton(panel, RenderScene.InteractionMode.TRANSLATE);
            move.setSelection(true);
            move.notifyListeners(SWT.Selection, new Event());

            assertEquals(RenderScene.InteractionMode.TRANSLATE, scene.interactionMode(),
                    "clicking Move did not change what a drag on the canvas does");
        }
    }

    /**
     * A scene told by someone else moves the highlight.
     *
     * <p>The scene announces the change, so the panel has no excuse for showing a mode it is not in —
     * and the user would have no way of knowing the gizmo they expect is not being drawn.</p>
     */
    @Test
    void aModeSetOutsideThePanelSelectsTheRadio() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            shell.open();

            scene.setInteractionMode(RenderScene.InteractionMode.SCALE);
            pump();

            assertTrue(modeButton(panel, RenderScene.InteractionMode.SCALE).getSelection(),
                    "the controls still offered Select although the scene is scaling");
            assertTrue(!modeButton(panel, RenderScene.InteractionMode.SELECT).getSelection(),
                    "two mode buttons are on at once");
        }
    }

    /** The mode the scene starts in is the mode the controls show. */
    @Test
    void theControlsOpenOnTheModeTheSceneStartsIn() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            shell.open();

            assertTrue(modeButton(panel, scene.interactionMode()).getSelection(),
                    "the controls did not open on " + scene.interactionMode().label());
        }
    }

    /**
     * The button for {@code mode}.
     *
     * <p>The mode buttons are toggles like the panel's other switches, so style alone does not pick
     * them out; the name each was given does. Their words are painted into the picture rather than set
     * as the button's text, which is what makes them the same shape as every other button here, so text
     * is not something a caller can match on.</p>
     */
    private static Button modeButton(SceneControlsPanel panel, RenderScene.InteractionMode mode) {
        for (Control child : panel.getChildren()) {
            if (child instanceof Button button && (button.getStyle() & SWT.TOGGLE) != 0
                    && mode.label().equals(SceneControlsPanel.nameOf(button))) {
                return button;
            }
        }
        throw new IllegalStateException("the controls offer no button for the " + mode + " mode");
    }
}
