package io.github.tomusin.voyager.swt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.nio.file.Path;

import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Combo;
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
import io.github.tomusin.voyager.core.render.AntiAliasing;

/**
 * The anti-aliasing combo in the controls.
 *
 * <p>The count is scene state, so the combo has to work in both directions: choosing a row has to tell
 * the scene, and a scene told by something else — the host, or a saved view restored later — has to
 * move the combo. A combo that only ever writes would leave the controls offering a count the canvas is
 * not drawing with, which is exactly the kind of thing a person cannot verify for themselves because the
 * difference is a few soft pixels along an edge.</p>
 */
class SceneControlsPanelAntiAliasingTest {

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

    /** Choosing a row changes the scene. */
    @Test
    void choosingARowSetsTheSceneSampleCount() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            shell.open();

            Combo combo = antiAliasingCombo(panel);
            combo.select(indexOf(8));
            combo.notifyListeners(SWT.Selection, new Event());

            assertEquals(8, scene.sampleCount(), "choosing 8x did not reach the scene");
        }
    }

    @Test
    void aHostCanKeepItsSampleCountReadOnlyAcrossSceneChanges() throws IOException {
        SceneControlsPanel panel = new SceneControlsPanel(shell, openFixture());
        panel.setAntiAliasingEditable(false);
        RenderScene loaded = openFixture();
        loaded.setSampleCount(16);
        panel.setScene(loaded);
        Combo combo = antiAliasingCombo(panel);
        assertFalse(combo.isEnabled());
        assertEquals(indexOf(16), combo.getSelectionIndex());
    }

    /** "Off" means no multisampling, not a count of one. */
    @Test
    void choosingOffTurnsMultisamplingOff() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            scene.setSampleCount(8);
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            shell.open();

            Combo combo = antiAliasingCombo(panel);
            combo.select(indexOf(0));
            combo.notifyListeners(SWT.Selection, new Event());

            assertEquals(0, scene.sampleCount());
        }
    }

    /**
     * A count set by someone else moves the combo.
     *
     * <p>The scene announces the change, so the controls have no excuse for showing a count the canvas
     * is not drawing with.</p>
     */
    @Test
    void aCountSetOutsideThePanelSelectsTheRow() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            shell.open();

            scene.setSampleCount(16);
            pump();

            Combo combo = antiAliasingCombo(panel);
            assertEquals(indexOf(16), combo.getSelectionIndex(),
                    "the controls still offered " + combo.getText() + " although the scene asked for 16");
        }
    }

    /** The count the scene starts with is the row the controls open on. */
    @Test
    void theControlsOpenOnTheCountTheSceneStartsWith() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            shell.open();

            Combo combo = antiAliasingCombo(panel);
            assertEquals(AntiAliasing.label(RenderScene.DEFAULT_SAMPLE_COUNT), combo.getText(),
                    "the controls did not open on the scene's default");
        }
    }

    private static int indexOf(int count) {
        int[] counts = AntiAliasing.SUPPORTED_SAMPLE_COUNTS;
        for (int i = 0; i < counts.length; i++) {
            if (counts[i] == count) {
                return i;
            }
        }
        throw new IllegalStateException(count + " is not an offered count");
    }

    /**
     * The anti-aliasing combo.
     *
     * <p>Found by what it offers rather than by position: it is the only combo anywhere under the panel
     * with an "Off" row, and matching on position would break the moment another control joins the
     * list. The combos live in the settings panel rather than in the row, so the search starts at the
     * windows the panel's shell owns.</p>
     */
    private static Combo antiAliasingCombo(SceneControlsPanel panel) {
        for (Shell window : panel.getShell().getShells()) {
            for (Control child : window.getChildren()) {
                if (child instanceof Combo combo) {
                    for (String item : combo.getItems()) {
                        if ("Off".equals(item)) {
                            return combo;
                        }
                    }
                }
            }
        }
        throw new IllegalStateException("the controls have no anti-aliasing combo");
    }
}
