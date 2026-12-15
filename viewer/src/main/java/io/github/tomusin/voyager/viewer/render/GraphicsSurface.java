package io.github.tomusin.voyager.viewer.render;

/**
 * The window an OpenGL frame is drawn into.
 *
 * <p>This is the only thing the renderer needs to know about the toolkit. A GLFW window, an SWT
 * canvas or an offscreen framebuffer each implement it by making their context current before any
 * call and presenting the finished frame on {@link #present()}.</p>
 *
 * <h2>Contract</h2>
 *
 * <ul>
 *   <li>Every method runs on the surface's UI thread, with that surface's OpenGL context current.
 *       The renderer never calls {@code wglMakeCurrent}, {@code glfwMakeContextCurrent} or anything
 *       else that moves a context.</li>
 *   <li>{@link #present()} performs whatever swap, blit or damage the toolkit requires. GLFW swaps
 *       its own buffers; an embedded surface blits an offscreen framebuffer onto the widget.</li>
 *   <li>A surface may be resized between frames. {@link #width()} and {@link #height()} are read
 *       once per frame, so a resize is always applied to a whole frame.</li>
 * </ul>
 */
public interface GraphicsSurface extends AutoCloseable {

    /** Viewport width in pixels. Never negative; may be zero while a widget is still unrealized. */
    int width();

    /** Viewport height in pixels. Never negative; may be zero while a widget is still unrealized. */
    int height();

    /** Show the frame that has just been drawn. */
    void present();

    @Override
    void close();
}
