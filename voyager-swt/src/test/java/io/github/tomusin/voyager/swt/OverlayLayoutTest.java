package io.github.tomusin.voyager.swt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * What the hand-written {@link OverlayLayout} owes its users: one child keeps the whole area and the
 * rest float on top without taking anything from it.
 *
 * <p>SWT has no such layout in the version Voyager compiles against, so the promises that a standard
 * layout would have carried are pinned here instead — the filler is never shrunk by a floater, a floater
 * is never larger than the area it floats in, and a floater that would overflow wraps instead of running
 * off the edge.</p>
 */
class OverlayLayoutTest {

    private Display display;
    private Shell shell;

    @BeforeEach
    void openShell() {
        display = new Display();
        shell = new Shell(display);
        shell.setLayout(new FillLayout());
        shell.setSize(800, 600);
    }

    @AfterEach
    void closeShell() {
        shell.dispose();
        display.dispose();
    }

    /**
     * The whole reason the layout exists: a floating child must cost the filler nothing, or the controls
     * would still be stealing height from the canvas, only from a different widget.
     */
    @Test
    void theFillerKeepsEveryPixelWithAChildFloatingOnIt() {
        Composite area = new Composite(shell, SWT.NONE);
        area.setLayout(new OverlayLayout());
        Canvas canvas = new Canvas(area, SWT.NONE);
        Label floater = new Label(area, SWT.NONE);
        floater.setText("floating");
        floater.setLayoutData(OverlayData.topLeft());
        shell.open();
        area.layout(true);

        Rectangle client = area.getClientArea();
        assertEquals(client, canvas.getBounds(), "the floating label took area away from the filler");
        assertEquals(client.x, floater.getBounds().x);
        assertEquals(client.y, floater.getBounds().y);
    }

    /**
     * A floater is asked for its size with the area's width as the hint, which is what lets a long row of
     * controls fold into several rows rather than run off the canvas.
     */
    @Test
    void aFloaterNarrowerThanTheAreaIsClampedToIt() {
        Composite area = new Composite(shell, SWT.NONE);
        area.setLayout(new OverlayLayout());
        Canvas canvas = new Canvas(area, SWT.NONE);
        Composite floater = new Composite(area, SWT.NONE);
        floater.setLayout(new FillLayout());
        for (int i = 0; i < 40; i++) {
            Label label = new Label(floater, SWT.NONE);
            label.setText("control " + i);
        }
        floater.setLayoutData(OverlayData.topLeft());
        shell.open();
        shell.setSize(240, 200);
        area.layout(true);

        Rectangle client = area.getClientArea();
        Rectangle floated = floater.getBounds();
        assertTrue(floated.width <= client.width,
                "the floater is " + floated.width + " px wide in an area " + client.width + " px wide");
        assertTrue(floated.height <= client.height,
                "the floater is " + floated.height + " px tall in an area " + client.height + " px tall");
        assertTrue(floater.getChildren()[0].getSize().y > 0, "clamping left the floater with nothing in it");
    }

    /** The anchors are what let a host put the controls in a corner other than the top left. */
    @Test
    void theAnchorsPinTheFloaterWhereTheySay() {
        Composite area = new Composite(shell, SWT.NONE);
        area.setLayout(new OverlayLayout());
        Canvas canvas = new Canvas(area, SWT.NONE);
        Label bottomRight = new Label(area, SWT.NONE);
        bottomRight.setText("x");
        bottomRight.setLayoutData(new OverlayData(SWT.RIGHT, SWT.BOTTOM));
        shell.open();
        shell.setSize(400, 300);
        area.layout(true);

        Rectangle client = area.getClientArea();
        Point wanted = bottomRight.computeSize(SWT.DEFAULT, SWT.DEFAULT);
        Rectangle bounds = bottomRight.getBounds();
        assertEquals(client.x + client.width - bounds.width, bounds.x, "not pinned to the right");
        assertEquals(client.y + client.height - bounds.height, bounds.y, "not pinned to the bottom");
        assertTrue(wanted.x > 0);
    }

    /**
     * A composite with no filler floats everything, which is how the layout behaves before the canvas has
     * been created — it must not answer with a zero size and collapse the part around it.
     */
    @Test
    void withNoFillerTheFloatersThemselvesDecideTheSize() {
        Composite area = new Composite(shell, SWT.NONE);
        area.setLayout(new OverlayLayout());
        Label only = new Label(area, SWT.NONE);
        only.setText("only");
        only.setLayoutData(OverlayData.topLeft());
        shell.open();

        Point size = area.computeSize(SWT.DEFAULT, SWT.DEFAULT);
        Point wanted = only.computeSize(SWT.DEFAULT, SWT.DEFAULT);
        assertTrue(size.x >= wanted.x && size.y >= wanted.y,
                "the area asked for " + size + ", less than its only child's " + wanted);
    }

    /**
     * {@code SWT.LEFT} and {@code SWT.BEGINNING} are the same value, but {@code SWT.RIGHT} is not a
     * legal vertical alignment. The record is where that mistake gets caught.
     */
    @Test
    void theOverlayDataRejectsAlignmentConstantsThatDoNotBelongTogether() {
        assertEquals(SWT.LEFT, new OverlayData(SWT.LEFT, SWT.TOP).align());

        boolean alignRejected = false;
        try {
            new OverlayData(SWT.FILL, SWT.TOP);
        } catch (IllegalArgumentException expected) {
            alignRejected = true;
        }
        assertTrue(alignRejected, "an align of SWT.FILL was accepted");

        boolean valignRejected = false;
        try {
            new OverlayData(SWT.LEFT, SWT.RIGHT);
        } catch (IllegalArgumentException expected) {
            valignRejected = true;
        }
        assertTrue(valignRejected, "a valign of SWT.RIGHT was accepted");
    }

    /** A floater with no layout data is left alone, which is what keeps a filler a filler. */
    @Test
    void aChildWithoutOverlayDataIsTheOneThatFills() {
        Composite area = new Composite(shell, SWT.NONE);
        area.setLayout(new OverlayLayout());
        Control first = new Canvas(area, SWT.NONE);
        Control second = new Canvas(area, SWT.NONE);
        shell.open();
        area.layout(true);

        assertEquals(area.getClientArea(), first.getBounds(), "the first child without data should fill");
        Rectangle secondBounds = second.getBounds();
        assertTrue(secondBounds.width == 0 && secondBounds.height == 0,
                "the second child without data was given " + secondBounds);
    }
}
