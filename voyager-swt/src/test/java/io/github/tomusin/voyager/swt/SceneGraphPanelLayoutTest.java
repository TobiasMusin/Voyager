package io.github.tomusin.voyager.swt;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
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
 * get. These tests pin the promises that keep the split usable: the panel stays narrower than a modest
 * window, hiding the controls hands their height to the tree rather than leaving a gap, the tree keeps
 * a handful of rows however short the column is made, and a long description stays out of the way.</p>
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
        // A window tall enough that nothing is being squeezed out, so the height the controls hand back
        // is the height they actually occupy.
        shell.setSize(900, 760);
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

    /**
     * A short column is what a host leaves when it stacks several parts in one stack. Everything in the
     * panel except the tree wants its own height, so without a floor the tree is the row that vanishes
     * and the divider has nothing left to be grabbed by.
     */
    @Test
    void theTreeKeepsAHandfulOfRowsInAShortColumn() {
        shell.setSize(900, 320);
        SceneGraphPanel panel = new SceneGraphPanel(shell, RenderScene.fromSessions(List.of()));
        shell.open();
        panel.layout(true);

        org.eclipse.swt.widgets.Tree tree = treeOf(panel);

        assertTrue(tree.getSize().y >= tree.getItemHeight() * 5,
                "a short column left the tree " + tree.getSize().y + " px tall, which is fewer than five rows");
    }

    /**
     * The description of a node is one long run of attributes. Left to itself a wrapping label claims
     * enough height for the whole paragraph, which is height taken off the tree, so it is capped and the
     * rest of the text is on its tooltip.
     */
    @Test
    void aLongDescriptionStaysShortAndLeavesTheTreeItsRows() {
        SceneGraphPanel panel = new SceneGraphPanel(shell, RenderScene.fromSessions(List.of()));
        shell.open();
        panel.layout(true);
        int treeHeight = treeOf(panel).getSize().y;

        Label details = detailsLabelOf(panel);
        details.setText("Traverse  |  ID: 4711  |  Type: JT component  |  Geometry: yes  |  Visible: yes  |  "
                + "Name: Baugruppe  |  Material: S355  |  Colour: RAL 7016  |  Quantity: 4  |  "
                + "Modified: 2026-01-01  |  Path: /Assembly/Underframe/Frame  |  Owner: MBTI  |  "
                + "Status: released  |  Weight: 12.4 kg  |  Note: see drawing 3/77 for the torque table");
        panel.layout(true);

        int oneLine = oneLineOfFontIn(panel);
        assertTrue(details.getSize().y <= oneLine * 2 + 2,
                "the description took " + details.getSize().y + " px, more than the two lines it is capped to");
        assertTrue(treeOf(panel).getSize().y >= treeHeight,
                "a long description took height away from the tree");
    }

    /** One line of text in the font the panel's labels use. */
    private static int oneLineOfFontIn(Composite parent) {
        Label probe = new Label(parent, SWT.NONE);
        try {
            return probe.computeSize(SWT.DEFAULT, SWT.DEFAULT).y;
        } finally {
            probe.dispose();
        }
    }

    private static Label detailsLabelOf(SceneGraphPanel panel) {
        for (org.eclipse.swt.widgets.Control child : panel.getChildren()) {
            if (child instanceof Label label && (label.getStyle() & SWT.WRAP) != 0) {
                return label;
            }
        }
        throw new IllegalStateException("the panel has no wrapping details label");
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
