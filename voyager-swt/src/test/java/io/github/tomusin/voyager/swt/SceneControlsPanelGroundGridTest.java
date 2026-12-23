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
 * The ground grid tick in the controls.
 *
 * <p>Every other control in this panel reads and writes the scene, which is why they stay in step on
 * their own. The grid belongs to the 3D widget instead, so nothing announces it when it changes and the
 * panel has to be handed the widget's setter. That makes one mistake easy: a tick that both writes to
 * the widget and is written by it can send the value straight back, so a host restoring a saved setting
 * ends up calling its own setter again. Both halves are pinned here.</p>
 */
class SceneControlsPanelGroundGridTest {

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

    /** Clicking the tick tells the view, which is the only thing that can draw a grid. */
    @Test
    void clickingTheTickTellsTheView() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            SceneControlsPanel panel = new SceneControlsPanel(shell, openFixture());
            List<Boolean> asked = new ArrayList<>();
            panel.setGroundGridToggle(asked::add);
            shell.open();

            Button tick = gridTick(panel);
            assertTrue(!panel.groundGridSelected(), "the controls opened with the grid switched on");

            tick.setSelection(true);
            tick.notifyListeners(SWT.Selection, new Event());

            assertEquals(List.of(Boolean.TRUE), asked, "clicking the tick did not reach the view");
        }
    }

    /**
     * A view that reports its own state — the {@code g} key, or a host's toolbar — moves the tick
     * without the tick answering back.
     *
     * <p>Without the guard, a host that wires the tick to the widget and the widget back to the tick
     * would have its setter called again with the value it just set, which looks like a loop the moment
     * the setter does anything more expensive than remembering a boolean.</p>
     */
    @Test
    void aGridChangedOutsideThePanelMovesTheTickWithoutEchoing() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            SceneControlsPanel panel = new SceneControlsPanel(shell, openFixture());
            List<Boolean> asked = new ArrayList<>();
            panel.setGroundGridToggle(asked::add);
            shell.open();

            panel.setGroundGridSelected(true);

            assertTrue(panel.groundGridSelected(), "the tick still shows the grid as off");
            assertTrue(asked.isEmpty(), "mirroring the view's state sent it back to the view: " + asked);
        }
    }

    /**
     * The grid tick is not a thin button among wide ones.
     *
     * <p>It is captioned "Grid", the shortest word on the panel, so measured on its own it would come out
     * narrower than every row beside it and read as a different kind of control. The panel therefore
     * floors each group at the middle width of the panel, and this is what keeps the floor in place.</p>
     */
    @Test
    void theTickIsNotNarrowerThanTheOtherButtons() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            SceneControlsPanel panel = new SceneControlsPanel(shell, openFixture());
            shell.open();
            for (int round = 0; round < 20; round++) {
                while (display.readAndDispatch()) {
                    // drain the queue
                }
            }

            List<Integer> widths = new ArrayList<>();
            for (Control child : panel.getChildren()) {
                if (child instanceof Button button && !SceneControlsPanel.nameOf(button).isEmpty()) {
                    widths.add(button.getSize().x);
                }
            }
            widths.sort(null);
            int median = widths.get(widths.size() / 2);

            int tick = gridTick(panel).getSize().x;
            assertTrue(tick >= median,
                    "the grid tick is " + tick + " wide while half the buttons on the panel are "
                            + median + " wide: " + widths);
        }
    }

    private static Button gridTick(SceneControlsPanel panel) {
        for (Control child : panel.getChildren()) {
            if (child instanceof Button button && "Grid".equals(SceneControlsPanel.nameOf(button))) {
                return button;
            }
        }
        throw new IllegalStateException("the controls have no ground grid tick");
    }
}
