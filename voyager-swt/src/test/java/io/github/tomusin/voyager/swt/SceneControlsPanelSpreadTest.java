package io.github.tomusin.voyager.swt;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Slider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.hub.SceneSession;

/**
 * When the spread slider may be dragged.
 *
 * <p>A spread needs a group of at least two things to move apart. With nothing selected and the whole
 * assembly unticked there is no such group, and a drag would silently do nothing â€” so the slider is
 * greyed out instead. The opposite promise matters just as much: the moment a group becomes available,
 * by selecting something or by ticking "Whole assembly", the slider has to come back to life. That
 * second one is easy to lose, because at 0% the scene has nothing to announce and never calls the panel
 * back, so the panel has to notice the change on its own.</p>
 */
class SceneControlsPanelSpreadTest {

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

    /**
     * Nothing picked, nothing ticked: there is no group to open, so the slider says so rather than
     * swallowing the drag.
     */
    @Test
    void theSliderIsDisabledWhileThereIsNothingToSpread() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            shell.open();

            assertFalse(slider(panel).isEnabled(),
                    "the slider is draggable although no group is open and nothing is selected");
        }
    }

    /**
     * Ticking "Whole assembly" is what creates the group. The scene cannot tell the panel about it,
     * because a 0% spread changes nothing, so the panel has to re-enable the slider itself.
     */
    @Test
    void tickingWholeAssemblyMakesTheSliderDraggable() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            shell.open();

            wholeAssembly(panel).setSelection(true);
            wholeAssembly(panel).notifyListeners(SWT.Selection, new org.eclipse.swt.widgets.Event());

            assertTrue(slider(panel).isEnabled(),
                    "the slider stayed greyed out after the whole assembly was offered to it");
        }
    }

    /**
     * Selecting one element is the other way of naming a group: the panel widens it to what sits under
     * it, so the slider has to become draggable.
     */
    @Test
    void selectingAnElementMakesTheSliderDraggable() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            shell.open();

            List<RenderSceneNode> roots = scene.roots();
            assertFalse(roots.isEmpty(), "the fixture has no root to select");
            scene.select(roots.get(0));
            pump();

            assertTrue(slider(panel).isEnabled(),
                    "the slider stayed greyed out although an element is selected");
        }
    }

    /** Runs the display until nothing is queued, which is how an announced change reaches the panel. */
    private void pump() {
        for (int round = 0; round < 20; round++) {
            while (display.readAndDispatch()) {
                // drain the queue
            }
        }
    }

    private static Slider slider(SceneControlsPanel panel) {
        for (Control child : panel.getChildren()) {
            if (child instanceof Slider sliderControl) {
                return sliderControl;
            }
        }
        throw new IllegalStateException("the controls have no slider");
    }

    private static Button wholeAssembly(SceneControlsPanel panel) {
        for (Control child : panel.getChildren()) {
            if (child instanceof Button button && "Whole assembly".equals(button.getText())) {
                return button;
            }
        }
        throw new IllegalStateException("the controls have no \"Whole assembly\" tickbox");
    }
}
