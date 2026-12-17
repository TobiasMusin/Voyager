package io.github.tomusin.voyager.viewer.render;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryUtil;

/**
 * The pixels of one offscreen frame, in a buffer that is reused across frames.
 *
 * <p>A host that renders a frame every 200 ms - a turntable animation, a batch of thumbnails - would
 * otherwise allocate and discard a few megabytes each time, which is the kind of thing that shows up
 * as a stutter rather than as a bug. This holds one direct buffer and one row of scratch, and hands
 * both out again each frame.</p>
 *
 * <p>The pixels are RGBA, one byte per channel, stored <em>top-down</em>: the first four bytes are the
 * top-left pixel. OpenGL stores them bottom-up, so {@link #flipRows()} turns the buffer over after a
 * read-back. It swaps rows in place against one row of scratch rather than building a second image, so
 * the cost is one pass over the pixels and no allocation.</p>
 *
 * <p>The buffer is native memory rather than a Java array, because LWJGL hands its address straight to
 * the driver; a heap buffer would be passed as a bogus pointer. That means it has to be freed, so a
 * frame is {@link AutoCloseable} and should be closed when the host is done with it - not after every
 * frame, since the whole point is to keep it.</p>
 */
public final class RenderFrame implements AutoCloseable {

    private ByteBuffer pixels;
    private ByteBuffer scratchRow;
    private int width;
    private int height;

    /**
     * @param width  frame width in pixels
     * @param height frame height in pixels
     */
    public RenderFrame(int width, int height) {
        requireSize(width, height);
    }

    /** A frame that will be sized on the first {@link #requireSize(int, int)}. */
    public RenderFrame() {
        this(0, 0);
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    /** The pixels, RGBA, top-down, positioned at zero. */
    public ByteBuffer pixels() {
        pixels.rewind();
        return pixels;
    }

    /**
     * Makes sure the buffer can hold {@code newWidth} by {@code newHeight}, growing it only when it
     * has to.
     *
     * <p>A host that renders the same size every frame never reallocates. Shrinking is allowed and
     * free: the buffer keeps its larger capacity, and {@link #width()} and {@link #height()} say what
     * is actually meaningful.</p>
     */
    public void requireSize(int newWidth, int newHeight) {
        if (newWidth < 0 || newHeight < 0) {
            throw new IllegalArgumentException("A frame cannot be negative: " + newWidth + "x" + newHeight);
        }
        if (newWidth == width && newHeight == height) {
            return;
        }
        int needed = newWidth * newHeight * 4;
        if (pixels == null || pixels.capacity() < needed) {
            if (pixels != null) {
                MemoryUtil.memFree(pixels);
            }
            pixels = MemoryUtil.memAlloc(Math.max(needed, 1));
        }
        if (scratchRow == null || scratchRow.capacity() < newWidth * 4) {
            if (scratchRow != null) {
                MemoryUtil.memFree(scratchRow);
            }
            scratchRow = MemoryUtil.memAlloc(Math.max(newWidth * 4, 1));
        }
        width = newWidth;
        height = newHeight;
    }

    /**
     * Turns the buffer upside down, which is what a read-back from OpenGL needs before anything else
     * can use it.
     *
     * <p>Only half the rows move: swapping row {@code i} with row {@code height-1-i} visits each pair
     * once. The swap uses one row of scratch, so the peak cost over a run of frames is the frame
     * itself rather than twice the frame.</p>
     */
    public void flipRows() {
        int rowBytes = width * 4;
        if (rowBytes == 0 || height < 2) {
            return;
        }
        for (int top = 0; top < height / 2; top++) {
            int from = top * rowBytes;
            int to = (height - 1 - top) * rowBytes;
            // Absolute indexing throughout: a flip must not depend on where a previous reader left
            // the buffer's position.
            for (int i = 0; i < rowBytes; i++) {
                scratchRow.put(i, pixels.get(from + i));
            }
            for (int i = 0; i < rowBytes; i++) {
                pixels.put(from + i, pixels.get(to + i));
            }
            for (int i = 0; i < rowBytes; i++) {
                pixels.put(to + i, scratchRow.get(i));
            }
        }
    }

    /**
     * Copies the pixels into a new {@link BufferedImage} of type {@code TYPE_INT_ARGB}.
     *
     * <p>Allocates, so it belongs at the end of a pipeline - write the PNG, show the image - rather
     * than in a per-frame loop. The alpha channel is whatever the renderer cleared and drew, which is
     * how a transparent-background PNG reaches {@link javax.imageio.ImageIO}.</p>
     */
    public BufferedImage toImage() {
        BufferedImage image = new BufferedImage(Math.max(1, width), Math.max(1, height),
                BufferedImage.TYPE_INT_ARGB);
        int[] argb = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        ByteBuffer src = pixels();
        for (int i = 0; i < argb.length; i++) {
            int r = src.get() & 0xFF;
            int g = src.get() & 0xFF;
            int b = src.get() & 0xFF;
            int a = src.get() & 0xFF;
            argb[i] = (a << 24) | (r << 16) | (g << 8) | b;
        }
        return image;
    }

    /**
     * The pixels as a new {@code int} array, one entry per pixel, row-major from the top left and
     * packed {@code 0xAARRGGBB}.
     *
     * <p>The layout a {@code TYPE_INT_ARGB} raster, a SWT {@code ImageData} and most software
     * compositors want, without the image in between: an application that has no AWT on its classpath
     * can still take a frame apart with this. The alpha channel is whatever the renderer cleared and
     * drew.</p>
     */
    public int[] argb() {
        int[] argb = new int[width * height];
        ByteBuffer src = pixels();
        for (int i = 0; i < argb.length; i++) {
            int r = src.get() & 0xFF;
            int g = src.get() & 0xFF;
            int b = src.get() & 0xFF;
            int a = src.get() & 0xFF;
            argb[i] = (a << 24) | (r << 16) | (g << 8) | b;
        }
        return argb;
    }

    /** The pixel at {@code x}, {@code y} counted from the top left, as packed RGBA. */
    public int rgbaAt(int x, int y) {
        if (x < 0 || y < 0 || x >= width || y >= height) {
            throw new IndexOutOfBoundsException("(" + x + "," + y + ") outside " + width + "x" + height);
        }
        int offset = (y * width + x) * 4;
        return ((pixels.get(offset) & 0xFF) << 24) | ((pixels.get(offset + 1) & 0xFF) << 16)
                | ((pixels.get(offset + 2) & 0xFF) << 8) | (pixels.get(offset + 3) & 0xFF);
    }

    @Override
    public void close() {
        if (pixels != null) {
            MemoryUtil.memFree(pixels);
            pixels = null;
        }
        if (scratchRow != null) {
            MemoryUtil.memFree(scratchRow);
            scratchRow = null;
        }
        width = 0;
        height = 0;
    }
}
