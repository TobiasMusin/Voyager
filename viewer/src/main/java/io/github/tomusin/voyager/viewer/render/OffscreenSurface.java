package io.github.tomusin.voyager.viewer.render;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;

import javax.imageio.ImageIO;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL30;

import io.github.tomusin.voyager.core.render.GraphicsSurface;

/**
 * A {@link GraphicsSurface} that draws into a framebuffer of its own, with no window anywhere.
 *
 * <p>This is what an application without a 3D widget uses: it renders a frame, reads the pixels back
 * and hands them to whatever it was going to show them in - a PNG, a thumbnail, a report, a layer in
 * a software-composited image. It is also how a build with no desktop session renders: the caller
 * supplies any OpenGL 3.3 core context, ours or someone else's, and nothing here asks for a
 * display.</p>
 *
 * <h2>Who owns the context</h2>
 *
 * <p>Nobody here. The surface owns only GL objects, which live in a context rather than being one.
 * The caller makes its context current before the first frame and before {@link #close()}, exactly
 * as every other surface requires; destroying the context while this still holds ids would leak them
 * into whatever context is current next.</p>
 *
 * <h2>Reading the frame</h2>
 *
 * <p>{@link #present()} does nothing, because there is nothing to show: the pixels stay in the
 * framebuffer until {@link #readInto(RenderFrame)} takes them. OpenGL stores rows bottom-up, so the
 * read-back flips them; {@link RenderFrame} hands them over top-down, which is what an image, a
 * printer or a compositor expects.</p>
 *
 * <h2>Multisampling</h2>
 *
 * <p>A multisampled image cannot be read directly, so with samples greater than one there are two
 * framebuffers: {@code drawFramebuffer} holds the multisampled colour and depth buffers the renderer
 * draws into, and {@code resolveFramebuffer} holds the single-sample texture the pixels are read
 * from. They have to be separate objects - a blit whose source and destination are the same
 * framebuffer is undefined - and the blit happens at read-back rather than in {@link #present()}, so
 * a host that draws several frames and reads only the last one never pays for a resolve it does not
 * use.</p>
 */
public final class OffscreenSurface implements GraphicsSurface {

    /**
     * The sample counts a surface may be asked for. Anything else is rejected rather than rounded,
     * because a host that asks for 3 wants to be told it cannot have it, not quietly given 4.
     */
    public static final int[] SUPPORTED_SAMPLE_COUNTS = {0, 2, 4, 8};

    private final int requestedSamples;
    private int samples;

    private int drawFramebuffer;
    private int resolveFramebuffer;
    private int colorTexture;
    private int depthBuffer;
    private int multisampleColor;
    private int multisampleDepth;
    private int width;
    private int height;

    /**
     * @param requestedSamples samples per pixel: 0 for none, or 2, 4 or 8; the driver's
     *                         {@code GL_MAX_SAMPLES} has the final say, and a request above it is
     *                         lowered to the largest supported count
     */
    public OffscreenSurface(int requestedSamples) {
        if (!isSupportedSampleCount(requestedSamples)) {
            throw new IllegalArgumentException("Sample count must be one of "
                    + Arrays.toString(SUPPORTED_SAMPLE_COUNTS) + ", not " + requestedSamples);
        }
        this.requestedSamples = requestedSamples;
    }

    /** Creates a surface with no multisampling, which is all a PNG of a small part needs. */
    public OffscreenSurface() {
        this(0);
    }

    /** Whether a count is one this surface can be built with. */
    public static boolean isSupportedSampleCount(int count) {
        for (int supported : SUPPORTED_SAMPLE_COUNTS) {
            if (supported == count) {
                return true;
            }
        }
        return false;
    }

    /**
     * Lowers a requested count to what the driver in the current context can actually do.
     *
     * <p>{@code GL_MAX_SAMPLES} is the hardware's limit and is not always a power of two: a driver
     * reporting 6 still has to be given 4. Asking OpenGL for more than the limit is not an error -
     * the driver silently picks something - so the choice is made here, where the caller can read it
     * back from {@link #samples()}.</p>
     *
     * @return 0 when the request is 0, when there is no current context to ask, or when the driver
     *         reports no multisampling at all
     */
    public static int clampSamples(int requested) {
        if (requested <= 0) {
            return 0;
        }
        int max;
        try {
            max = GL30.glGetInteger(GL30.GL_MAX_SAMPLES);
        } catch (RuntimeException | LinkageError noContext) {
            return 0; // no context to ask, so no multisampling to promise
        }
        int chosen = 0;
        for (int candidate : SUPPORTED_SAMPLE_COUNTS) {
            if (candidate <= requested && candidate <= max) {
                chosen = candidate;
            }
        }
        return chosen;
    }

    @Override
    public int width() {
        return width;
    }

    @Override
    public int height() {
        return height;
    }

    /** The samples per pixel this surface ended up with, which may be fewer than were asked for. */
    public int samples() {
        return samples;
    }

    /** The samples per pixel the caller asked for, before the driver's limit was applied. */
    public int requestedSamples() {
        return requestedSamples;
    }

    /**
     * Sizes the framebuffers.
     *
     * <p>Called before every frame, because a host may render at a different size each time - a
     * thumbnail run, say - and the renderer reads {@link #width()} and {@link #height()} only once
     * per frame. A size that has not changed keeps what is already built, and with it any frame
     * already drawn, so reading back the frame that was rendered before this call still works.</p>
     *
     * @throws IllegalStateException when the driver refuses the framebuffer
     */
    public void resize(int newWidth, int newHeight) {
        if (newWidth < 0) {
            newWidth = 0;
        }
        if (newHeight < 0) {
            newHeight = 0;
        }
        if (newWidth == width && newHeight == height) {
            return;
        }
        releaseBuffers();
        width = newWidth;
        height = newHeight;
        if (width == 0 || height == 0) {
            return; // nothing to draw into until the caller names a size
        }
        samples = clampSamples(requestedSamples);

        colorTexture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, colorTexture);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL14.GL_RGBA8, width, height, 0,
                GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, 0L);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);

        if (samples > 1) {
            drawFramebuffer = createFramebuffer(true);
            resolveFramebuffer = createFramebuffer(false);
        } else {
            drawFramebuffer = createFramebuffer(false);
        }

        try {
            checkComplete(drawFramebuffer, "draw");
            if (resolveFramebuffer != 0) {
                checkComplete(resolveFramebuffer, "resolve");
            }
        } catch (RuntimeException refusal) {
            releaseBuffers();
            width = 0;
            height = 0;
            throw refusal;
        }
        // The draw framebuffer is left bound: a renderer draws into whatever is current and never
        // binds a framebuffer of its own. Checking the resolve framebuffer bound it, so bind the
        // one that gets drawn into afterwards - otherwise the frames and the resolve swap places.
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, drawFramebuffer);
    }

    /** Sizes the framebuffers to {@code pixels} square, for a host that renders icons or thumbnails. */
    public void resize(int pixels) {
        resize(pixels, pixels);
    }

    /**
     * Does nothing: there is no window to show the frame in.
     *
     * <p>Kept as a no-op rather than left out so that a renderer can present unconditionally. With
     * multisampling on, the resolve happens at read-back instead.</p>
     */
    @Override
    public void present() {
    }

    /**
     * Binds the framebuffer that gets drawn into.
     *
     * <p>Needed because {@link #resize(int, int)} keeps an existing framebuffer when the size has not
     * changed, and a frame drawn since then - or a read-back - may have left a different framebuffer
     * current. A host that draws into several surfaces on one thread has to claim each one before
     * using it.</p>
     */
    @Override
    public void bind() {
        if (drawFramebuffer != 0) {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, drawFramebuffer);
        }
    }

    /**
     * Copies the frame currently in the framebuffer into {@code frame}.
     *
     * <p>The pixels come back RGBA, one byte per channel, stored top-down, which is the layout a
     * {@link BufferedImage} of type {@code TYPE_INT_ARGB} wants and the layout most software
     * compositors want. With multisampling on, the multisampled image is resolved into the
     * single-sample texture first, so what is read is the image the caller would have seen.</p>
     *
     * <p>The draw framebuffer is bound again afterwards, so a host can render straight back into the
     * same surface without calling {@link #resize(int, int)} first.</p>
     *
     * @throws IllegalStateException when this surface has no framebuffer to read
     */
    public void readInto(RenderFrame frame) {
        if (drawFramebuffer == 0) {
            throw new IllegalStateException("This surface has no framebuffer to read");
        }
        frame.requireSize(width, height);
        resolve();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, colorTexture);
        GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE,
                frame.pixels());
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        frame.flipRows();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, drawFramebuffer);
    }

    /**
     * The frame currently in the framebuffer, as a new image.
     *
     * <p>Allocates, so it belongs at the end of a pipeline. A host rendering a run of frames should
     * keep one {@link RenderFrame} and call {@link #readInto(RenderFrame)} instead.</p>
     */
    public BufferedImage readImage() {
        try (RenderFrame frame = new RenderFrame()) {
            readInto(frame);
            return frame.toImage();
        }
    }

    /** Writes the frame currently in the framebuffer as a PNG. */
    public void writePng(File target) throws IOException {
        ImageIO.write(readImage(), "png", target);
    }

    @Override
    public void close() {
        releaseBuffers();
        width = 0;
        height = 0;
    }

    /**
     * Builds one framebuffer object and attaches either the multisampled buffers or the
     * single-sample texture to it.
     *
     * @param multisampled whether to attach the multisampled colour and depth renderbuffers
     * @return the id of the new framebuffer, left bound
     */
    private int createFramebuffer(boolean multisampled) {
        int framebuffer = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
        if (multisampled) {
            multisampleColor = GL30.glGenRenderbuffers();
            GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, multisampleColor);
            GL30.glRenderbufferStorageMultisample(GL30.GL_RENDERBUFFER, samples, GL14.GL_RGBA8,
                    width, height);
            GL30.glFramebufferRenderbuffer(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                    GL30.GL_RENDERBUFFER, multisampleColor);

            multisampleDepth = GL30.glGenRenderbuffers();
            GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, multisampleDepth);
            GL30.glRenderbufferStorageMultisample(GL30.GL_RENDERBUFFER, samples,
                    GL14.GL_DEPTH_COMPONENT24, width, height);
            GL30.glFramebufferRenderbuffer(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT,
                    GL30.GL_RENDERBUFFER, multisampleDepth);
        } else {
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                    GL11.GL_TEXTURE_2D, colorTexture, 0);
            depthBuffer = GL30.glGenRenderbuffers();
            GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, depthBuffer);
            GL30.glRenderbufferStorage(GL30.GL_RENDERBUFFER, GL14.GL_DEPTH_COMPONENT24,
                    width, height);
            GL30.glFramebufferRenderbuffer(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT,
                    GL30.GL_RENDERBUFFER, depthBuffer);
        }
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, 0);
        return framebuffer;
    }

    /**
     * Resolves the multisampled buffer into the texture that gets read.
     *
     * <p>Without multisampling there is nothing to do: the renderer already drew into the texture.</p>
     */
    private void resolve() {
        if (samples <= 1 || resolveFramebuffer == 0) {
            return;
        }
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, drawFramebuffer);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, resolveFramebuffer);
        GL30.glBlitFramebuffer(0, 0, width, height, 0, 0, width, height,
                GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
    }

    private int checkComplete(int framebuffer, String which) {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
        int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            throw new IllegalStateException("Incomplete " + which + " framebuffer " + width + "x"
                    + height + " at " + samples + " samples: 0x" + Integer.toHexString(status));
        }
        return status;
    }

    private void releaseBuffers() {
        if (drawFramebuffer != 0) {
            GL30.glDeleteFramebuffers(drawFramebuffer);
            drawFramebuffer = 0;
        }
        if (resolveFramebuffer != 0) {
            GL30.glDeleteFramebuffers(resolveFramebuffer);
            resolveFramebuffer = 0;
        }
        if (colorTexture != 0) {
            GL11.glDeleteTextures(colorTexture);
            colorTexture = 0;
        }
        if (depthBuffer != 0) {
            GL30.glDeleteRenderbuffers(depthBuffer);
            depthBuffer = 0;
        }
        if (multisampleColor != 0) {
            GL30.glDeleteRenderbuffers(multisampleColor);
            multisampleColor = 0;
        }
        if (multisampleDepth != 0) {
            GL30.glDeleteRenderbuffers(multisampleDepth);
            multisampleDepth = 0;
        }
    }
}
