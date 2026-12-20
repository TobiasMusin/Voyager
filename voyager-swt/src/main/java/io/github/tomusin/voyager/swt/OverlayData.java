package io.github.tomusin.voyager.swt;

import org.eclipse.swt.SWT;

/**
 * Where a floating child sits inside an {@link OverlayLayout}.
 *
 * @param align  {@code SWT.LEFT}, {@code SWT.CENTER} or {@code SWT.RIGHT}
 * @param valign {@code SWT.TOP}, {@code SWT.CENTER} or {@code SWT.BOTTOM}
 */
public record OverlayData(int align, int valign) {

    /** Pins the child to the top left, which is where reading order starts. */
    public static OverlayData topLeft() {
        return new OverlayData(SWT.LEFT, SWT.TOP);
    }

    /**
     * Checks the alignment constants, which are plain ints and would otherwise accept anything.
     */
    public OverlayData {
        if (align != SWT.LEFT && align != SWT.CENTER && align != SWT.RIGHT) {
            throw new IllegalArgumentException("align must be SWT.LEFT, SWT.CENTER or SWT.RIGHT");
        }
        if (valign != SWT.TOP && valign != SWT.CENTER && valign != SWT.BOTTOM) {
            throw new IllegalArgumentException("valign must be SWT.TOP, SWT.CENTER or SWT.BOTTOM");
        }
    }
}
