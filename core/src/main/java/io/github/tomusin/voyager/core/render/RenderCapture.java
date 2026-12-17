package io.github.tomusin.voyager.core.render;

/**
 * The pixels of one frame, handed to the application that asked for them.
 *
 * <p>This is what {@link RendererHandle#capture(int, int)} answers with. It carries plain Java types
 * on purpose: core holds no image class and stays free of any windowing or imaging library, so the
 * pixels travel as an array that an image, a printer, a report or a file writer can be built from
 * without a translation step.</p>
 *
 * <p>The array is {@code width * height} long, in row-major order from the top-left pixel, and each
 * entry is the pixel packed as {@code 0xAARRGGBB} — the same layout a {@code TYPE_INT_ARGB} raster
 * uses, so copying it into one is a straight {@code System.arraycopy}. The alpha channel is whatever
 * the renderer cleared and drew, which is how a cut-out of the part is produced: set the background
 * to alpha 0 with {@link RendererHandle#setBackgroundColor(float, float, float, float)} and capture.</p>
 *
 * @param width  the frame's width in pixels
 * @param height the frame's height in pixels
 * @param argb   one entry per pixel, row-major from the top left, packed {@code 0xAARRGGBB}
 */
public record RenderCapture(int width, int height, int[] argb) {

    /** The pixel at {@code x}, {@code y} counted from the top left, packed {@code 0xAARRGGBB}. */
    public int pixelAt(int x, int y) {
        if (x < 0 || y < 0 || x >= width || y >= height) {
            throw new IndexOutOfBoundsException("(" + x + "," + y + ") outside " + width + "x" + height);
        }
        return argb[y * width + x];
    }
}
