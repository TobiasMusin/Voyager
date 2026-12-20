package io.github.tomusin.voyager.core.render;

/**
 * The rectangle a frame was actually drawn into, in device pixels.
 *
 * <p>Every camera decision is a shape decision: fitting a part has to know whether the window is
 * taller than it is wide, and a fit measured against the wrong rectangle leaves the part filling a
 * fraction of the canvas with nothing to explain it. The renderer therefore keeps the rectangle of
 * the frame it last drew and hands it back, so a host can compare what the camera was fitted to with
 * the widget it is looking at and see a disagreement instead of guessing at one.</p>
 *
 * <p>Both sides are zero until something has really been drawn: a widget that has never been laid
 * out, or one that was hidden before it was painted, has no rectangle to report, and inventing one
 * would let a fit quietly measure a shape that does not exist.</p>
 *
 * @param width  the frame's width in device pixels, or 0 when nothing has been drawn
 * @param height the frame's height in device pixels, or 0 when nothing has been drawn
 */
public record Viewport(int width, int height) {

    /** True when there is a real rectangle to measure against. */
    public boolean isMeasured() {
        return width > 0 && height > 0;
    }

    /** The ratio the projection was built with, or 0 when nothing has been drawn. */
    public float aspect() {
        return height > 0 ? (float) width / height : 0.0f;
    }
}
