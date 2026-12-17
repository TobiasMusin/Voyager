package io.github.tomusin.voyager.core.render;

/**
 * The widget an OpenGL frame is drawn into.
 *
 * <p>This is the only thing a renderer needs to know about the toolkit. A GLFW window, an SWT canvas
 * or an offscreen framebuffer each implement it by making their context current before any call and
 * presenting the finished frame on {@link #present()}.</p>
 *
 * <p>It is an interface in Core, with no rendering dependency behind it, so that an application can
 * supply its own window without compiling against a renderer, and a renderer can draw into a window
 * it has never heard of.</p>
 *
 * <h2>Contract</h2>
 *
 * <ul>
 *   <li>Every method runs on the surface's UI thread, with that surface's OpenGL context current.
 *       A renderer never calls {@code wglMakeCurrent}, {@code glfwMakeContextCurrent} or anything
 *       else that moves a context.</li>
 *   <li>{@link #present()} performs whatever swap, blit or damage the toolkit requires. GLFW swaps
 *       its own buffers; an embedded surface blits an offscreen framebuffer onto the widget.</li>
 *   <li>The surface decides what the renderer draws into. A renderer never binds a framebuffer, so
 *       the surface has to leave its own draw target current - the window's back buffer, or the
 *       offscreen framebuffer it intends to blit. Unbinding it sends the frames somewhere else and
 *       the widget stays empty without an error.</li>
 *   <li>A surface may be resized between frames. {@link #width()} and {@link #height()} are read
 *       once per frame, so a resize is always applied to a whole frame.</li>
 *   <li>{@link #bind()} makes that draw target current again. Whoever owns a surface calls it before
 *       a frame whenever something else may have drawn in between - most often a capture into a
 *       framebuffer of its own.</li>
 * </ul>
 */
public interface GraphicsSurface extends AutoCloseable {

    /** Viewport width in pixels. Never negative; may be zero while a widget is still unrealized. */
    int width();

    /** Viewport height in pixels. Never negative; may be zero while a widget is still unrealized. */
    int height();

    /** Show the frame that has just been drawn. */
    void present();

    /**
     * Makes this surface's draw target current, as {@link #present()} and a frame of its own expect
     * it.
     *
     * <p>A renderer never binds a framebuffer, so the target a frame goes into is simply whatever was
     * current when it started drawing. That is cheap while one surface owns the thread, and wrong the
     * moment a second one borrows it: a host that captures the scene into an offscreen framebuffer
     * between two widget frames leaves that framebuffer current, and the next widget frame would be
     * drawn into it and never reach the screen. Calling this before each frame costs one driver call
     * and makes the order of events irrelevant.</p>
     *
     * <p>Defaulted to nothing so that a surface drawing straight into a window - which has no target
     * to choose - need not implement it.</p>
     */
    default void bind() {
    }

    @Override
    void close();
}
