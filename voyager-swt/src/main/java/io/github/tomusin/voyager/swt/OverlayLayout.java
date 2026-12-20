package io.github.tomusin.voyager.swt;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Layout;

/**
 * Lays one child over the whole composite and floats the rest on top of it.
 *
 * <p>The arrangement a 3D view wants: the render canvas fills the space and the controls sit on top of
 * it, where they are next to the thing they change instead of costing the canvas height. SWT has no
 * such layout in the version Voyager compiles against, so this is a small one of our own — a filler
 * that takes the client area, and floating children that keep their own size and are pinned to a
 * corner.</p>
 *
 * <h2>Which child fills</h2>
 *
 * <p>The child without {@link OverlayData} is the filler; every child carrying it floats. A composite
 * with no filler simply floats everything.</p>
 *
 * <h2>Wrapping</h2>
 *
 * <p>A floating child is never wider or taller than the composite it floats in. It is asked for its
 * size with the composite's width as the hint, which is what makes a row of controls fold into several
 * rows instead of running off the canvas.</p>
 */
public final class OverlayLayout extends Layout {

    @Override
    protected Point computeSize(Composite composite, int wHint, int hHint, boolean flushCache) {
        Control filler = fillerOf(composite);
        if (filler != null) {
            return filler.computeSize(wHint, hHint, flushCache);
        }
        // Nothing fills, so the floating children decide the size: they overlap, so the widest and
        // tallest of them together is what is needed.
        int width = 0;
        int height = 0;
        for (Control child : composite.getChildren()) {
            Point wanted = child.computeSize(wHint, hHint, flushCache);
            width = Math.max(width, wanted.x);
            height = Math.max(height, wanted.y);
        }
        if (wHint != SWT.DEFAULT && wHint < width) {
            width = wHint;
        }
        if (hHint != SWT.DEFAULT && hHint < height) {
            height = hHint;
        }
        return new Point(width, height);
    }

    @Override
    protected void layout(Composite composite, boolean flushCache) {
        Rectangle area = composite.getClientArea();
        Control filler = fillerOf(composite);
        if (filler != null) {
            filler.setBounds(area.x, area.y, area.width, area.height);
        }
        for (Control child : composite.getChildren()) {
            if (child == filler || !(child.getLayoutData() instanceof OverlayData data)) {
                continue;
            }
            // The width hint is what folds a long row of controls into rows that fit the canvas.
            Point wanted = child.computeSize(area.width, SWT.DEFAULT, flushCache);
            int width = Math.min(wanted.x, area.width);
            int height = Math.min(wanted.y, area.height);
            child.setBounds(area.x + indentInto(area.width, width, data.align()),
                    area.y + indentInto(area.height, height, data.valign()), width, height);
        }
    }

    /** How far in from the edge a child of {@code size} sits inside a span of {@code span}. */
    private static int indentInto(int span, int size, int alignment) {
        if (alignment == SWT.CENTER) {
            return Math.max(0, (span - size) / 2);
        }
        if (alignment == SWT.RIGHT || alignment == SWT.BOTTOM) {
            return Math.max(0, span - size);
        }
        return 0;
    }

    /** The child that takes the whole client area: the one that is not floating. */
    private static Control fillerOf(Composite composite) {
        for (Control child : composite.getChildren()) {
            if (!(child.getLayoutData() instanceof OverlayData)) {
                return child;
            }
        }
        return null;
    }
}
