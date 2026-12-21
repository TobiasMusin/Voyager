package io.github.tomusin.voyager.swt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.hub.RenderScene;

/**
 * How the three parts of a {@link VoyagerView} share the space.
 *
 * <p>The view used to be two parts, with the controls bolted under the tree. That cost the tree height
 * for every button, and left a host that wanted the controls elsewhere with no way to get them out. Now
 * the tree, the canvas and the controls are three parts, and the controls float over the canvas. These
 * tests pin what that arrangement promises: the canvas still owns its whole cell, the controls sit inside
 * it rather than beside it, the tree keeps its width, and the controls fold into more rows as the view
 * narrows instead of being cut off.</p>
 */
class VoyagerViewLayoutTest {

    private Display display;
    private Shell shell;

    @BeforeEach
    void openShell() {
        display = new Display();
        shell = new Shell(display);
        shell.setLayout(new org.eclipse.swt.layout.FillLayout());
        shell.setSize(1000, 700);
    }

    @AfterEach
    void closeShell() {
        shell.dispose();
        display.dispose();
    }

    /**
     * The controls are the third part, not a strip inside one of the other two. A host that wants them in
     * a part of its own has to be able to reach them.
     */
    @Test
    void theViewExposesThreeParts() {
        VoyagerView view = new VoyagerView(shell, RenderScene.fromSessions(List.of()));
        shell.open();

        assertNotNull(view.sceneGraph());
        assertNotNull(view.controls());
        assertNotNull(view.viewer());
        assertSame(view.sceneGraph().scene(), view.controls().scene());
        assertSame(view.viewer().scene(), view.controls().scene());
    }

    /**
     * Floating the controls must not be a polite way of taking area from the canvas: the canvas keeps
     * every pixel of its cell, which is the whole point of the overlay.
     */
    @Test
    void theCanvasKeepsItsWholeCellWhileTheControlsFloatOnIt() {
        VoyagerView view = new VoyagerView(shell, RenderScene.fromSessions(List.of()));
        shell.open();
        shell.layout(true);

        Composite canvasArea = view.viewer().getParent();
        assertEquals(canvasArea.getClientArea(), view.viewer().getBounds(),
                "the controls took area away from the render canvas");

        Rectangle floated = view.controls().getBounds();
        Rectangle client = canvasArea.getClientArea();
        assertEquals(client.x, floated.x, "the controls are not at the left of the canvas");
        assertEquals(client.y, floated.y, "the controls are not at the top of the canvas");
        assertTrue(floated.width <= client.width && floated.height <= client.height,
                "the controls overflow the canvas: " + floated + " in " + client);
    }

    /**
     * The controls are asked for their size at the canvas's width, so a row that no longer fits folds into
     * a second row. Cut off instead, the tail of the row — the colour picker, the spread slider — would be
     * unreachable in a narrow part.
     */
    @Test
    void theControlsFoldIntoMoreRowsAsTheViewNarrows() {
        VoyagerView view = new VoyagerView(shell, RenderScene.fromSessions(List.of()));
        shell.open();

        shell.setSize(1400, 700);
        shell.layout(true);
        int wideHeight = view.controls().getSize().y;
        int wideRows = rowsIn(view.controls());

        shell.setSize(420, 700);
        shell.layout(true);
        int narrowHeight = view.controls().getSize().y;
        int narrowRows = rowsIn(view.controls());

        assertTrue(narrowRows > wideRows,
                "narrowing the view left the controls at " + narrowRows + " rows, was " + wideRows);
        assertTrue(narrowHeight > wideHeight,
                "the controls stayed " + narrowHeight + " px tall when they should have wrapped");
        Rectangle client = view.viewer().getParent().getClientArea();
        assertTrue(narrowHeight <= client.height,
                "the wrapped controls are taller than the canvas: " + narrowHeight + " of " + client.height);
    }

    /**
     * The camera hold is wired the same way the grid is, and a forgotten line here is invisible: the tick
     * simply stops doing anything. Pinned because the toolbar tick has to open in the mode the viewer is
     * actually in, and a click on it has to reach the viewer.
     */
    @Test
    void theCameraHoldTickAndTheViewerAreWiredToEachOther() {
        VoyagerView view = new VoyagerView(shell, RenderScene.fromSessions(List.of()));
        shell.open();

        assertTrue(view.controls().cameraHoldSelected() == view.viewer().cameraHoldsWhileManipulating(),
                "the tick opened disagreeing with the viewer");

        Button tick = holdTick(view.controls());
        tick.setSelection(false);
        tick.notifyListeners(SWT.Selection, new Event());
        assertTrue(!view.viewer().cameraHoldsWhileManipulating(), "the tick never reached the viewer");

        view.viewer().setCameraHoldsWhileManipulating(true);
        MenuItem hold = menuItem(view.viewer().contextMenu(), "Hold camera while manipulating");
        hold.setSelection(false);
        hold.notifyListeners(SWT.Selection, new Event());
        assertTrue(!view.controls().cameraHoldSelected(), "the menu never reached the tick");
    }

    private static MenuItem menuItem(Menu menu, String text) {
        for (MenuItem item : menu.getItems()) {
            if (text.equals(item.getText())) {
                return item;
            }
        }
        throw new IllegalStateException("the menu has no item \"" + text + "\"");
    }

    private static Button holdTick(SceneControlsPanel panel) {
        for (Control child : panel.getChildren()) {
            if (child instanceof Button button && "Hold camera".equals(button.getText())) {
                return button;
            }
        }
        throw new IllegalStateException("the controls have no camera-hold tick");
    }

    /**
     * The tree is the part that must keep its width: it is a list of short labels whose rows the user
     * reads, and the controls no longer compete with it for height.
     */
    @Test
    void theTreeKeepsItsWidthAndItsRows() {
        shell.setSize(900, 320);
        VoyagerView view = new VoyagerView(shell, RenderScene.fromSessions(List.of()));
        shell.open();
        shell.layout(true);

        SceneGraphPanel tree = view.sceneGraph();
        assertTrue(tree.getSize().x > 100, "the tree was squeezed to " + tree.getSize().x + " px");
        org.eclipse.swt.widgets.Tree rows = treeOf(tree);
        assertTrue(rows.getSize().y >= rows.getItemHeight() * 5,
                "the tree kept " + rows.getSize().y + " px, fewer than five rows");
    }

    /**
     * Hiding the controls is a host's way of getting the geometry behind them out of the way. It must not
     * disturb the canvas, which already owns the area.
     */
    @Test
    void hidingTheControlsLeavesTheCanvasAlone() {
        VoyagerView view = new VoyagerView(shell, RenderScene.fromSessions(List.of()));
        shell.open();
        shell.layout(true);
        Rectangle before = view.viewer().getBounds();

        view.showControls(false);
        shell.layout(true);

        assertEquals(before, view.viewer().getBounds(), "hiding the controls moved the canvas");
        assertTrue(!view.controls().getVisible(), "the controls are still visible");

        view.showControls(true);
        shell.layout(true);
        assertTrue(view.controls().getVisible(), "the controls did not come back");
        assertEquals(before, view.viewer().getBounds(), "showing the controls moved the canvas");
    }

    /**
     * One scene for all three parts is what keeps them in step, so swapping the scene has to reach the
     * controls too — otherwise the spread slider would still be editing the previous file.
     */
    @Test
    void allThreePartsMoveToANewSceneTogether() {
        VoyagerView view = new VoyagerView(shell, RenderScene.fromSessions(List.of()));
        shell.open();
        RenderScene second = RenderScene.fromSessions(List.of());

        view.setScene(second);

        assertSame(second, view.sceneGraph().scene());
        assertSame(second, view.controls().scene());
        assertSame(second, view.viewer().scene());
    }

    /**
     * The sash is what lets a host rebalance the split, so the two cells have to be there under whatever
     * extra composite the overlay needs. {@code SashForm} keeps its dividers as children of its own, so
     * the cells are checked by identity rather than by counting children.
     */
    @Test
    void theSplitStillHoldsTwoCells() {
        VoyagerView view = new VoyagerView(shell, RenderScene.fromSessions(List.of()));
        shell.open();

        SashForm split = (SashForm) view.sceneGraph().getParent();
        Composite canvasArea = view.viewer().getParent();
        assertSame(split, canvasArea.getParent(), "the canvas is not a cell of the sash");

        List<Control> cells = List.of(view.sceneGraph(), canvasArea);
        for (Control cell : cells) {
            assertTrue(Arrays.asList(split.getChildren()).contains(cell),
                    cell.getClass().getSimpleName() + " is not a child of the sash");
        }
        // One divider between two cells, and nothing else hiding in the sash.
        assertEquals(cells.size() + 1, split.getChildren().length,
                "the sash holds " + split.getChildren().length + " children for two cells");

        Point size = view.computeSize(SWT.DEFAULT, SWT.DEFAULT);
        assertTrue(size.x > 0 && size.y > 0, "the view asked for " + size);
    }

    /** How many rows of children the controls are showing: children are laid out left to right, so a new
     * row starts wherever the next child begins again at the left. The y of a child cannot be used, because
     * a row is centred on its tallest control — a picture button beside a combo sits higher than that combo
     * without being on a row of its own. */
    private static int rowsIn(Composite controls) {
        int rows = 0;
        int left = Integer.MIN_VALUE;
        for (Control child : controls.getChildren()) {
            if (!child.getVisible()) {
                continue;
            }
            if (child.getBounds().x <= left) {
                rows++;
            }
            left = child.getBounds().x;
        }
        return rows;
    }

    private static org.eclipse.swt.widgets.Tree treeOf(SceneGraphPanel panel) {
        for (Control child : panel.getChildren()) {
            if (child instanceof org.eclipse.swt.widgets.Tree tree) {
                return tree;
            }
        }
        throw new IllegalStateException("the panel has no tree");
    }
}
