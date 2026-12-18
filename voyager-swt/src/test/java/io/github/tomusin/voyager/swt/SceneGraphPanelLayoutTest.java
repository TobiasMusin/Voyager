package io.github.tomusin.voyager.swt;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.hub.RenderScene;

/**
 * How much room the tree half of the view asks for.
 *
 * <p>A {@link SashForm} cannot drag its divider past a child's minimum size, so a panel whose controls
 * sit in one long row freezes the divider at the row's width and pushes the tail of the row out of
 * sight. The same row also decides how tall the panel wants to be, which is height the tree does not
 * get. These tests pin the two promises that keep the split usable: the panel stays narrower than a
 * modest window, and hiding the controls hands their height to the tree rather than leaving a gap.</p>
 */
class SceneGraphPanelLayoutTest {

    private Display display;
    private Shell shell;

    @BeforeEach
    void openShell() {
        display = new Display();
        shell = new Shell(display);
        shell.setLayout(new FillLayout());
        shell.setSize(900, 600);
    }

    @AfterEach
    void closeShell() {
        shell.dispose();
        display.dispose();
    }

    @Test
    void thePanelStaysNarrowerThanAModestWindow() {
        SceneGraphPanel panel = new SceneGraphPanel(shell, RenderScene.fromSessions(List.of()));
        shell.open();

        int preferredWidth = panel.computeSize(-1, -1).x;

        assertTrue(preferredWidth < 600,
                "the panel wants " + preferredWidth + " px, which would freeze a sash in a normal window");
    }

    @Test
    void hidingTheControlsGivesTheirHeightToTheTree() {
        SceneGraphPanel panel = new SceneGraphPanel(shell, RenderScene.fromSessions(List.of()));
        shell.open();
        panel.layout(true);
        int treeHeight = treeOf(panel).getSize().y;
        int panelHeight = panel.computeSize(-1, -1).y;

        panel.setControlsVisible(false);

        int hiddenTreeHeight = treeOf(panel).getSize().y;
        assertTrue(hiddenTreeHeight > treeHeight + 100,
                "hiding the controls left the tree at " + hiddenTreeHeight + " of " + treeHeight);
        assertTrue(panel.computeSize(-1, -1).y < panelHeight,
                "the panel still asks for the height of controls it is not showing");

        panel.setControlsVisible(true);
        assertTrue(treeOf(panel).getSize().y < hiddenTreeHeight,
                "showing the controls again did not take the height back");
    }

    private static org.eclipse.swt.widgets.Tree treeOf(SceneGraphPanel panel) {
        for (org.eclipse.swt.widgets.Control child : panel.getChildren()) {
            if (child instanceof org.eclipse.swt.widgets.Tree tree) {
                return tree;
            }
        }
        throw new IllegalStateException("the panel has no tree");
    }
}
