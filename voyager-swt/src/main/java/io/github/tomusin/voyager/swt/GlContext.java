package io.github.tomusin.voyager.swt;

/**
 * An OpenGL 3.3 core context that belongs to a widget the host owns, rather than to a window we
 * created.
 *
 * <p>A GLFW window hands out a context and a swap for free. A widget inside someone else's UI does
 * not: the pixel format has to be chosen on the widget's own window handle, a core profile has to be
 * requested explicitly, and the frame has to be presented with the toolkit's own swap. Those three
 * steps are what this type owns, so that {@link Viewer3DPanel} can stay about widgets.</p>
 *
 * <p>Every method must be called on the UI thread of the widget. LWJGL keeps the current context's
 * function pointers in a thread local, so {@link #makeCurrent()} has to be followed by
 * {@link #installCapabilities()} exactly once per context, and {@link #close()} has to clear them
 * again before the context is destroyed.</p>
 */
abstract class GlContext implements AutoCloseable {

    /** The OpenGL version the viewer's GLSL 330 shaders need. */
    static final int REQUIRED_MAJOR = 3;
    static final int REQUIRED_MINOR = 3;

    /**
     * Creates a context for {@code handle}, the native handle of the widget to draw into.
     *
     * <p>Only Windows is implemented so far. The Linux route (GLX through {@code GLX11}) is a known
     * gap rather than an accident: it needs the same bootstrap dance over an X11 display, and it has
     * never been run here.</p>
     *
     * @return the context, or null when the platform refused to make one
     */
    static GlContext create(long handle) {
        String platform = platform();
        if ("win32".equals(platform)) {
            return Win32GlContext.create(handle);
        }
        throw new UnsupportedOperationException(
                "Embedding the Voyager renderer is implemented for win32 only, not for " + platform
                        + ". The Linux surface would need a GLX context on the widget's window id.");
    }

    /** SWT's name for the running platform: {@code win32} or {@code gtk}. */
    private static String platform() {
        try {
            return org.eclipse.swt.SWT.getPlatform();
        } catch (RuntimeException | LinkageError unavailable) {
            return "unknown";
        }
    }

    /** Makes this context current on the calling thread. */
    abstract void makeCurrent();

    /**
     * Records the context's function pointers for the calling thread. Called once after the first
     * {@link #makeCurrent()}, because {@code GL.getCapabilities()} throws instead of returning null
     * when nothing is installed.
     */
    abstract void installCapabilities();

    /** Shows the frame that was just drawn into the widget's back buffer. */
    abstract void present();

    /** The device-pixel size of the widget's client area, or null when it cannot be determined. */
    abstract int[] clientSizeInPixels();

    @Override
    public abstract void close();
}
