package io.github.tomusin.voyager.swt;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL30;

import io.github.tomusin.voyager.core.render.GraphicsSurface;
import io.github.tomusin.voyager.viewer.render.Multisampling;

/**
 * The widget's pixels: an offscreen framebuffer at the widget's true device size, blitted onto the
 * widget when the frame is finished.
 *
 * <p>Drawing straight into the window works on Windows, but it ties the viewport to whatever size
 * the window manager happens to give the back buffer, and a resize mid-frame can leave the viewport
 * and the drawing surface disagreeing. Rendering into a framebuffer we size ourselves means
 * {@link #width()} and {@link #height()} are always the truth about the frame that is being drawn,
 * which is also what picking has to agree with.</p>
 *
 * <p>The blit is a copy, not a scale: the framebuffer is created at the widget's device-pixel size,
 * so source and destination match exactly. On a scaled display that is what keeps the picture sharp
 * instead of blurry.</p>
 *
 * <h2>Multisampling</h2>
 *
 * <p>With a sample count above one, the framebuffer the renderer draws into holds multisampled colour
 * and depth renderbuffers, and a second framebuffer holds the single-sample texture that gets blitted
 * to the screen. The two have to be separate objects — a blit whose source and destination are the
 * same framebuffer is undefined — so every frame ends with a resolve blit followed by the present
 * blit. That costs one extra copy of the frame per redraw, which is what buying smooth edges costs
 * anywhere; the alternative, asking the window's own back buffer for samples, is not available,
 * because an HWND can be given a pixel format once and {@code ChoosePixelFormat} rarely honours a
 * sample count at all.</p>
 *
 * <p>The count is decided when the surface is built, not per frame: a driver allocates the sample
 * storage in {@code glRenderbufferStorageMultisample}, so changing it means new renderbuffers. That
 * is why {@link Viewer3DPanel} builds a fresh surface when the scene's count changes rather than
 * telling this one to reconfigure itself.</p>
 */
final class CanvasSurface implements GraphicsSurface {

    private final GlContext context;
    /** Samples per pixel asked for, before the driver's limit was applied. */
    private int requestedSamples;

    private int framebuffer;
    private int resolveFramebuffer;
    private int colorTexture;
    private int depthBuffer;
    private int multisampleColor;
    private int multisampleDepth;
    /** The samples this surface ended up with: 0 when the driver cannot do what was asked. */
    private int samples;
    private int width;
    private int height;

    CanvasSurface(GlContext context) {
        this(context, 0);
    }

    /**
     * @param context        the widget's GL context, current when the surface is built
     * @param requestedSamples samples per pixel: 0 for none, or a count from
     *                         {@link io.github.tomusin.voyager.core.render.AntiAliasing}; the driver's
     *                         {@code GL_MAX_SAMPLES} has the final say
     */
    CanvasSurface(GlContext context, int requestedSamples) {
        this.context = context;
        this.requestedSamples = requestedSamples;
    }

    @Override
    public int width() {
        return width;
    }

    @Override
    public int height() {
        return height;
    }

    /** The samples per pixel this surface draws with, which may be fewer than were asked for. */
    int samples() {
        return samples;
    }

    /**
     * Asks for a different sample count.
     *
     * <p>The count cannot simply be written into the existing buffers — the driver allocates the sample
     * storage in {@code glRenderbufferStorageMultisample} — so this drops the buffers and lets the next
     * {@link #resize(int, int)} build them again. It has to happen on the surface rather than by
     * handing the widget a new one, because the renderer holds this object as its draw target.</p>
     *
     * @return {@code true} if that means the buffers have to be rebuilt
     */
    boolean setRequestedSamples(int count) {
        if (count == requestedSamples) {
            return false;
        }
        requestedSamples = count;
        if (framebuffer != 0) {
            releaseBuffers();
            width = 0;
            height = 0; // forces resize() to build the buffers again
        }
        return true;
    }

    /**
     * Matches the framebuffer to the widget. Called before every frame, because a widget can be
     * resized at any time and the renderer reads the size only once per frame.
     */
    void resize(int newWidth, int newHeight) {
        if (newWidth < 0 || newHeight < 0) {
            newWidth = 0;
            newHeight = 0;
        }
        if (newWidth == width && newHeight == height) {
            return;
        }
        width = newWidth;
        height = newHeight;
        releaseBuffers();
        if (width == 0 || height == 0) {
            return; // nothing to draw into until the widget has a size
        }
        samples = Multisampling.clamp(requestedSamples);

        colorTexture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, colorTexture);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, width, height, 0,
                GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, 0L);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);

        if (samples > 1) {
            framebuffer = createFramebuffer(true);
            resolveFramebuffer = createFramebuffer(false);
        } else {
            framebuffer = createFramebuffer(false);
        }

        try {
            checkComplete(framebuffer, "draw");
            if (resolveFramebuffer != 0) {
                checkComplete(resolveFramebuffer, "resolve");
            }
        } catch (RuntimeException refusal) {
            releaseBuffers();
            width = 0;
            height = 0;
            throw refusal;
        }
        // Leave the draw framebuffer bound: the renderer draws into whatever is current, and a renderer
        // has no idea an offscreen buffer exists. Binding the window's buffer here would have it
        // draw straight into the back buffer, which present() then paints over with this empty one.
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
        Multisampling.enable(samples > 1);
    }

    /**
     * Binds the framebuffer the widget's frames are drawn into.
     *
     * <p>{@link #resize(int, int)} only rebinds when the size changed, so a host that draws a capture
     * into a framebuffer of its own between two frames would otherwise have the next frame land in the
     * capture's buffer and never reach the screen.</p>
     */
    @Override
    public void bind() {
        if (framebuffer != 0) {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
            Multisampling.enable(samples > 1);
        }
    }

    @Override
    public void present() {
        if (framebuffer == 0) {
            return;
        }
        if (samples > 1) {
            // Resolve the samples into the texture first. The blit averages the samples of each pixel,
            // which is the smoothing; without it the texture would hold nothing and the screen would
            // show an empty frame.
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, framebuffer);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, resolveFramebuffer);
            GL30.glBlitFramebuffer(0, 0, width, height, 0, 0, width, height,
                    GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
        }
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, resolveFramebuffer != 0
                ? resolveFramebuffer
                : framebuffer);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, 0);
        GL30.glBlitFramebuffer(0, 0, width, height, 0, 0, width, height,
                GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
        // Back to the draw buffer, so the next frame lands in it too: resize() only rebinds when the
        // size changed, and the renderer draws into whatever is current.
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
        context.present();
    }

    @Override
    public void close() {
        releaseBuffers();
        width = 0;
        height = 0;
    }

    /**
     * Builds one framebuffer object and attaches either the multisampled renderbuffers or the
     * single-sample texture to it.
     *
     * @param multisampled whether to attach the multisampled colour and depth renderbuffers
     * @return the id of the new framebuffer
     */
    private int createFramebuffer(boolean multisampled) {
        int handle = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, handle);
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
        return handle;
    }

    private void checkComplete(int handle, String which) {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, handle);
        int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            throw new IllegalStateException("Incomplete " + which + " framebuffer " + width + "x"
                    + height + " at " + samples + " samples: 0x" + Integer.toHexString(status));
        }
    }

    private void releaseBuffers() {
        if (framebuffer != 0) {
            GL30.glDeleteFramebuffers(framebuffer);
            framebuffer = 0;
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
        samples = 0;
    }
}
