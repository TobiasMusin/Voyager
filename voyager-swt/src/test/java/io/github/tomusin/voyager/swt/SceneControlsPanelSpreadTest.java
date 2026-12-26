package io.github.tomusin.voyager.swt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Slider;
import org.eclipse.swt.widgets.Text;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.hub.SceneSession;

/**
 * When the spread menu may be used, and what the number in it is allowed to be.
 *
 * <p>A spread needs a group of at least two things to move apart. With nothing selected and "All"
 * unticked there is no such group, and opening the menu would silently do nothing — so the button is
 * greyed out instead. The opposite promise matters just as much: the moment a group becomes available,
 * by selecting something or by ticking "All", the button has to come back to life. That second one
 * is easy to lose, because at 0% the scene has nothing to announce and never calls the panel back, so
 * the panel has to notice the change on its own.</p>
 *
 * <p>The last two tests are about the number. A track can only reach its own end, and someone who wants
 * a part two model-widths away is entitled to type it, so the field has to take a value the slider
 * could never show and still put it into the scene.</p>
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
     * Nothing picked, nothing ticked: there is no group to open, so the button says so rather than
     * swallowing the press.
     */
    @Test
    void theButtonIsDisabledWhileThereIsNothingToSpread() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            shell.open();

            assertFalse(spreadButton(panel).isEnabled(),
                    "the menu opens although no group is open and nothing is selected");
        }
    }

    /**
     * Ticking "All" is what creates the group. The scene cannot tell the panel about it, because a
     * 0% spread changes nothing, so the panel has to re-enable the button itself.
     */
    @Test
    void tickingWholeAssemblyMakesTheButtonUsable() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            shell.open();

            tick(wholeAssembly(panel));

            assertTrue(spreadButton(panel).isEnabled(),
                    "the button stayed greyed out after the whole assembly was offered to it");
        }
    }

    @Test
    void spreadingRequiresSeparateBranches() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            shell.open();

            List<RenderSceneNode> roots = scene.roots();
            assertFalse(roots.isEmpty(), "the fixture has no root to select");
            scene.select(roots.get(0));
            pump();

            assertFalse(spreadButton(panel).isEnabled());
            scene.setSelection(scene.nodes().stream().filter(RenderSceneNode::hasGeometry).limit(2).toList());
            pump();
            assertTrue(spreadButton(panel).isEnabled());
            tick(spreadButton(panel));
            var axis = Arrays.stream(spreadShell(panel).getChildren())
                    .filter(Combo.class::isInstance)
                    .map(Combo.class::cast).filter(c -> c.indexOf("Y") >= 0)
                    .findFirst().orElseThrow();
            axis.select(axis.indexOf("Y"));
            axis.notifyListeners(SWT.Selection, new Event());
            field(panel).setText("100");
            field(panel).notifyListeners(SWT.FocusOut, new Event());
            assertEquals(RenderScene.Axis.Y, scene.explosionAxis());
            assertEquals(scene.selection(), scene.explosionTargets());
            assertEquals(RenderScene.SpreadMode.EQUAL_SPACING, scene.spreads().getFirst().mode());
            var mode = Arrays.stream(spreadShell(panel).getChildren()).filter(Combo.class::isInstance)
                    .map(Combo.class::cast).filter(c -> c.indexOf("Proportional") >= 0).findFirst().orElseThrow();
            mode.select(mode.indexOf("Proportional"));
            mode.notifyListeners(SWT.Selection, new Event());
            assertEquals(RenderScene.SpreadMode.PROPORTIONAL, scene.spreads().getFirst().mode());
            assertEquals(RenderScene.Axis.Y, scene.explosionAxis());
        }
    }

    @Test
    void aModifierCanBeEditedAndRemovedAfterDeselectingItsParts() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            var parts = scene.nodes().stream().filter(RenderSceneNode::hasGeometry).limit(3).toList();
            scene.setExplosionFactor(1, parts.subList(0, 2), RenderScene.Axis.X);
            scene.setExplosionFactor(2, parts.subList(1, 3), RenderScene.Axis.Z);
            var second = scene.spreads().getLast();
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            shell.open();
            tick(spreadButton(panel));
            var list = Arrays.stream(spreadShell(panel).getChildren()).filter(Combo.class::isInstance)
                    .map(Combo.class::cast).filter(c -> c.getItemCount() == 3).findFirst().orElseThrow();
            list.select(1);
            list.notifyListeners(SWT.Selection, new Event());
            field(panel).setText("250");
            field(panel).notifyListeners(SWT.FocusOut, new Event());
            pump();
            assertEquals(2.5f, scene.spreads().getFirst().factor());
            assertEquals(second, scene.spreads().getLast());
            Arrays.stream(spreadShell(panel).getChildren()).filter(Button.class::isInstance)
                    .map(Button.class::cast).filter(b -> "Remove".equals(b.getText()))
                    .findFirst().orElseThrow().notifyListeners(SWT.Selection, new Event());
            assertEquals(List.of(second), scene.spreads());
        }
    }

    /**
     * The field is the part of the control with no ceiling. A track ends where it ends; a typed number
     * has to reach the scene however far past the end of the track it sits.
     */
    @Test
    void aTypedNumberBeyondTheEndOfTheTrackStillSpreads() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            shell.open();
            tick(wholeAssembly(panel));
            tick(spreadButton(panel));

            Text field = field(panel);
            field.setText("9000");
            field.notifyListeners(SWT.FocusOut, new Event());

            assertEquals(90.0f, scene.explosionFactor(), 0.01f, "a typed percentage never reached the scene");
            pump();
            Slider track = slider(panel);
            assertTrue(track.getSelection() > track.getMaximum() / 2,
                    "the track was left somewhere in the middle of a spread it cannot show: "
                            + track.getSelection() + " of " + track.getMaximum());
            assertEquals("9000", field.getText(), "the field no longer says what was typed");
        }
    }

    /**
     * The track and the field are two ways of naming one number, so a drag has to be readable in the
     * field and the scene has to be readable in both.
     */
    @Test
    void theTrackAndTheFieldSayTheSameNumberAsTheScene() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            shell.open();
            tick(wholeAssembly(panel));
            tick(spreadButton(panel));

            Slider track = slider(panel);
            track.setSelection(track.getMaximum() / 2);
            track.notifyListeners(SWT.Selection, new Event());
            pump();

            float factor = scene.explosionFactor();
            assertTrue(factor > 0.0f, "a drag of the track did not spread anything");
            assertEquals(Math.round(factor * 100.0f) + "", field(panel).getText(),
                    "the field no longer says what the scene is at");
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

    /** Switches a drawn yes/no control on the way a mouse press would. */
    private static void tick(Button button) {
        button.setSelection(true);
        button.notifyListeners(SWT.Selection, new Event());
    }

    private static Button spreadButton(SceneControlsPanel panel) {
        for (Control child : panel.getChildren()) {
            if (child instanceof Button button && "Spread".equals(SceneControlsPanel.nameOf(button))) {
                return button;
            }
        }
        throw new IllegalStateException("the controls have no \"Spread\" button");
    }

    private static Button wholeAssembly(SceneControlsPanel panel) {
        for (Control child : panel.getChildren()) {
            if (child instanceof Button button && "All".equals(SceneControlsPanel.nameOf(button))) {
                return button;
            }
        }
        throw new IllegalStateException("the controls have no \"All\" switch");
    }

    /**
     * The menu the Spread button opened. The settings menu is built hidden in the same shell and holds a
     * number field too, so only the menu that is actually on screen counts.
     */
    private static Shell spreadShell(SceneControlsPanel panel) {
        for (Shell child : panel.getShell().getShells()) {
            if (!child.getVisible()) {
                continue;
            }
            for (Control control : child.getChildren()) {
                if (control instanceof Text) {
                    return child;
                }
            }
        }
        throw new IllegalStateException("the controls have no spread menu");
    }

    private static Slider slider(SceneControlsPanel panel) {
        for (Control control : spreadShell(panel).getChildren()) {
            if (control instanceof Slider sliderControl) {
                return sliderControl;
            }
        }
        throw new IllegalStateException("the spread menu has no track");
    }

    private static Text field(SceneControlsPanel panel) {
        for (Control control : spreadShell(panel).getChildren()) {
            if (control instanceof Text textField) {
                return textField;
            }
        }
        throw new IllegalStateException("the spread menu has no number field");
    }
}
