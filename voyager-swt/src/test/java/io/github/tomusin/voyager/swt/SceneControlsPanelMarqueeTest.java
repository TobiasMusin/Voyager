package io.github.tomusin.voyager.swt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Button;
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
import io.github.tomusin.voyager.core.render.MarqueeScope;

/**
 * The box-select toggle in the controls.
 *
 * <p>Box select is the 3D widget's state rather than the scene's, so unlike the mode buttons this one
 * has nothing to read the truth from: it has to be wired to the widget and told when the widget changed
 * its mind through the {@code b} key. Both directions are pinned here, plus the one thing a button in
 * the mode row has to keep doing — being the same size as its neighbours.</p>
 */
class SceneControlsPanelMarqueeTest {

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

    /** Clicking the toggle turns box select on in the widget it was paired with. */
    @Test
    void clickingTheToggleTurnsBoxSelectOnInTheView() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            List<Boolean> heard = new ArrayList<>();
            panel.setMarqueeToggle(heard::add);
            shell.open();

            Button box = marqueeButton(panel);
            assertFalse(panel.marqueeSelected(), "box select started on");
            box.setSelection(true);
            box.notifyListeners(SWT.Selection, new Event());

            assertEquals(List.of(Boolean.TRUE), heard, "clicking the toggle did not reach the view");
            assertTrue(panel.marqueeSelected(), "the toggle did not show itself lit");
        }
    }

    /**
     * A view that changed box select behind the panel's back lights the toggle without acting again.
     *
     * <p>The {@code b} key flips box select without going through the toolbar. A toggle left unlit while
     * the mouse is drawing bands contradicts the picture, and echoing the value back into the widget
     * would make the host's own setter look like a loop.</p>
     */
    @Test
    void aViewThatFlippedBoxSelectRelightsTheToggleWithoutActingAgain() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            List<Boolean> heard = new ArrayList<>();
            panel.setMarqueeToggle(heard::add);
            shell.open();

            panel.setMarqueeSelected(true);
            assertTrue(marqueeButton(panel).getSelection(),
                    "the toggle still showed itself off after the view turned box select on");
            assertEquals(List.of(), heard, "being told the state sent the same value back into the view");

            panel.setMarqueeSelected(false);
            assertFalse(marqueeButton(panel).getSelection(), "the toggle stayed lit");
            assertEquals(List.of(), heard, "being told the state sent the same value back into the view");
        }
    }

    /**
     * The toggle is the same size as the mode buttons beside it.
     *
     * <p>It was put in the mode group because it answers the same question — what does a left drag do —
     * and a fourth button in a row of three that is a different width reads as a mistake rather than as
     * part of the choice.</p>
     */
    @Test
    void theToggleIsTheSameSizeAsTheModeButtons() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            shell.open();
            for (int round = 0; round < 20; round++) {
                while (display.readAndDispatch()) {
                    // drain the queue
                }
            }

            Point box = marqueeButton(panel).getSize();
            for (RenderScene.InteractionMode mode : RenderScene.InteractionMode.values()) {
                assertEquals(box, modeButton(panel, mode).getSize(),
                        "the box-select toggle is not the size of the " + mode.label() + " button");
            }
        }
    }

    /**
     * The scope setting starts at parts only and a new choice reaches the view.
     *
     * <p>A band around a group used to report the group, which lights up its entire subtree — far more
     * than the pixels inside the band. Reporting only the geometry leaves is the useful default, and the
     * setting is how a host gets the old behaviour back, so it has to be wired in both directions.</p>
     */
    @Test
    void theScopeSettingStartsAtPartsOnlyAndSendsAChoiceToTheView() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            List<MarqueeScope> heard = new ArrayList<>();
            panel.setMarqueeScopeSink(heard::add);
            shell.open();

            Combo scope = scopeCombo(panel);
            assertEquals(0, scope.getSelectionIndex(),
                    "box select did not start at the parts-only scope");

            scope.select(1);
            scope.notifyListeners(SWT.Selection, new Event());
            assertEquals(List.of(MarqueeScope.GROUPS), heard, "choosing a scope did not reach the view");

            scope.select(2);
            scope.notifyListeners(SWT.Selection, new Event());
            assertEquals(List.of(MarqueeScope.GROUPS, MarqueeScope.GROUPS_ONLY), heard,
                    "choosing the groups-only scope did not reach the view");
        }
    }

    /**
     * A view that chose a scope behind the panel's back shows that choice without sending it back.
     *
     * <p>The setting survives a reload only if the panel can be told the stored value, and echoing it
     * into the sink would make the host's own setter look like a change the user made.</p>
     */
    @Test
    void aViewThatChoseAGroupScopeShowsItWithoutSendingItBack() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            List<MarqueeScope> heard = new ArrayList<>();
            panel.setMarqueeScopeSink(heard::add);
            shell.open();

            panel.setMarqueeScopeSelected(MarqueeScope.GROUPS);
            assertEquals(1, scopeCombo(panel).getSelectionIndex(), "the stored scope is not shown");
            assertEquals(MarqueeScope.GROUPS, panel.marqueeScopeSelected(), "the panel lost the scope");
            assertEquals(List.of(), heard, "being told the scope sent it back into the view");
        }
    }

    /** The box-select scope combo, inside the settings popup, found by the choices it offers. */
    private static Combo scopeCombo(SceneControlsPanel panel) {
        for (Shell child : panel.getShell().getShells()) {
            for (Control control : child.getChildren()) {
                if (control instanceof Combo combo && List.of(combo.getItems())
                        .containsAll(List.of("Parts only", "Parts and groups"))) {
                    return combo;
                }
            }
        }
        throw new IllegalStateException("the settings popup offers no box-select scope combo");
    }

    /** The box-select toggle, found by the name it was given. */
    private static Button marqueeButton(SceneControlsPanel panel) {
        for (Control child : panel.getChildren()) {
            if (child instanceof Button button && (button.getStyle() & SWT.TOGGLE) != 0
                    && "Box".equals(SceneControlsPanel.nameOf(button))) {
                return button;
            }
        }
        throw new IllegalStateException("the controls offer no box-select toggle");
    }

    /** The button for {@code mode}. */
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
