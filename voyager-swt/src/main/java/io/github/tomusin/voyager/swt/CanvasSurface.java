package io.github.tomusin.voyager.swt;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL30;

import io.github.tomusin.voyager.core.render.GraphicsSurface;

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
 */
final class CanvasSurface implements GraphicsSurface {

    private final GlContext context;

    private int framebuffer;
    private int colorTexture;
    private int depthBuffer;
    private int width;
    private int height;

    CanvasSurface(GlContext context) {
        this.context = context;
    }

    @Override
    public int width() {
        return width;
    }

    @Override
    public int height() {
        return height;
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
        if (framebuffer != 0) {
            GL30.glDeleteFramebuffers(framebuffer);
            GL11.glDeleteTextures(colorTexture);
            GL30.glDeleteRenderbuffers(depthBuffer);
            framebuffer = 0;
        }
        if (width == 0 || height == 0) {
            return; // nothing to draw into until the widget has a size
        }

        framebuffer = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);

        colorTexture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, colorTexture);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, width, height, 0,
                GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, 0L);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                GL11.GL_TEXTURE_2D, colorTexture, 0);

        depthBuffer = GL30.glGenRenderbuffers();
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, depthBuffer);
        GL30.glRenderbufferStorage(GL30.GL_RENDERBUFFER, GL14.GL_DEPTH_COMPONENT24, width, height);
        GL30.glFramebufferRenderbuffer(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT,
                GL30.GL_RENDERBUFFER, depthBuffer);

        int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
            throw new IllegalStateException("Incomplete framebuffer " + width + "x" + height
                    + ": 0x" + Integer.toHexString(status));
        }
        // Leave the framebuffer bound: the renderer draws into whatever is current, and a renderer
        // has no idea an offscreen buffer exists. Binding the window's buffer here would have it
        // draw straight into the back buffer, which present() then paints over with this empty one.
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
        }
    }

    @Override
    public void present() {
        if (framebuffer == 0) {
            return;
        }
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, framebuffer);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, 0);
        GL30.glBlitFramebuffer(0, 0, width, height, 0, 0, width, height,
                GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
        // Back to the offscreen buffer, so the next frame lands in it too: resize() only rebinds
        // when the size changed, and the renderer draws into whatever is current.
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
        context.present();
    }

    @Override
    public void close() {
        if (framebuffer == 0) {
            return;
        }
        GL30.glDeleteFramebuffers(framebuffer);
        GL11.glDeleteTextures(colorTexture);
        GL30.glDeleteRenderbuffers(depthBuffer);
        framebuffer = 0;
        colorTexture = 0;
        depthBuffer = 0;
    }
}
