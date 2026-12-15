package io.github.tomusin.voyager.swt;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.WGL;
import org.lwjgl.opengl.WGLARBCreateContext;
import org.lwjgl.opengl.WGLARBCreateContextProfile;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.windows.GDI32;
import org.lwjgl.system.windows.PIXELFORMATDESCRIPTOR;
import org.lwjgl.system.windows.RECT;
import org.lwjgl.system.windows.User32;

/**
 * The Windows route: a pixel format chosen on the widget's own HWND, then a core context through
 * {@code WGL_ARB_create_context}.
 *
 * <p>Deliberately <em>not</em> {@code org.eclipse.swt.opengl.GLCanvas} and not {@code SWT.DOUBLE_BUFFERED}.
 * Both pick a pixel format for the HWND, and an HWND accepts a pixel format once; once they have had
 * their say there is no way to ask for the double-buffered, depth-carrying format the renderer needs.
 * SWT's {@code Canvas} leaves the HWND alone, which is exactly what an embedded GL client wants.</p>
 *
 * <p>The plain context created along the way exists only to reach {@code wglCreateContextAttribsARB}
 * and is thrown away as soon as the core context is alive.</p>
 */
final class Win32GlContext extends GlContext {

    private final long hwnd;
    private final long hdc;
    private final long context;

    private boolean capabilitiesInstalled;
    private boolean closed;

    private Win32GlContext(long hwnd, long hdc, long context) {
        this.hwnd = hwnd;
        this.hdc = hdc;
        this.context = context;
    }

    static Win32GlContext create(long hwnd) {
        long hdc = User32.GetDC(hwnd);
        if (hdc == 0) {
            return null;
        }
        long context = 0;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PIXELFORMATDESCRIPTOR pfd = PIXELFORMATDESCRIPTOR.callocStack(stack);
            pfd.nSize((short) PIXELFORMATDESCRIPTOR.SIZEOF);
            pfd.nVersion((short) 1);
            pfd.dwFlags(GDI32.PFD_DRAW_TO_WINDOW | GDI32.PFD_SUPPORT_OPENGL | GDI32.PFD_DOUBLEBUFFER);
            pfd.iPixelType((byte) GDI32.PFD_TYPE_RGBA);
            pfd.cColorBits((byte) 32);
            pfd.cAlphaBits((byte) 8);
            pfd.cDepthBits((byte) 24);
            pfd.iLayerType((byte) GDI32.PFD_MAIN_PLANE);

            int format = GDI32.ChoosePixelFormat(null, hdc, pfd);
            if (format == 0 || !GDI32.SetPixelFormat(null, hdc, format, pfd)) {
                User32.ReleaseDC(hwnd, hdc);
                return null;
            }

            long bootstrap = WGL.wglCreateContext(null, hdc);
            if (bootstrap == 0 || !WGL.wglMakeCurrent(null, hdc, bootstrap)) {
                if (bootstrap != 0) {
                    WGL.wglDeleteContext(null, bootstrap);
                }
                User32.ReleaseDC(hwnd, hdc);
                return null;
            }
            try {
                GL.createCapabilities();
                if (GL.getCapabilitiesWGL().WGL_ARB_create_context) {
                    int[] attributes = {
                            WGLARBCreateContext.WGL_CONTEXT_MAJOR_VERSION_ARB, REQUIRED_MAJOR,
                            WGLARBCreateContext.WGL_CONTEXT_MINOR_VERSION_ARB, REQUIRED_MINOR,
                            WGLARBCreateContextProfile.WGL_CONTEXT_PROFILE_MASK_ARB,
                            WGLARBCreateContextProfile.WGL_CONTEXT_CORE_PROFILE_BIT_ARB,
                            0,
                    };
                    context = WGLARBCreateContext.wglCreateContextAttribsARB(hdc, 0, attributes);
                }
            } finally {
                WGL.wglMakeCurrent(null, 0, 0);
                WGL.wglDeleteContext(null, bootstrap);
                GL.setCapabilities(null);
            }
            if (context == 0) {
                User32.ReleaseDC(hwnd, hdc);
                return null;
            }
            return new Win32GlContext(hwnd, hdc, context);
        }
    }

    @Override
    void makeCurrent() {
        if (closed || !WGL.wglMakeCurrent(null, hdc, context)) {
            throw new IllegalStateException("wglMakeCurrent failed for the Voyager canvas");
        }
    }

    @Override
    void installCapabilities() {
        if (!capabilitiesInstalled) {
            GL.createCapabilities();
            capabilitiesInstalled = true;
        }
    }

    @Override
    void present() {
        GDI32.SwapBuffers(null, hdc);
    }

    /**
     * The client area in device pixels, read from the window itself.
     *
     * <p>SWT reports a client area in logical points, while {@code glViewport} and picking are
     * measured in the pixels the window actually has; on a 150% display those differ by half again.
     * An SWT {@code Canvas} is a borderless child window, so its window rect <em>is</em> its client
     * rect, which saves needing {@code GetClientRect} - a function LWJGL does not expose.</p>
     */
    @Override
    int[] clientSizeInPixels() {
        if (closed) {
            return null;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            RECT rect = RECT.calloc(stack);
            if (!User32.GetWindowRect(null, hwnd, rect)) {
                return null;
            }
            return new int[] {rect.right() - rect.left(), rect.bottom() - rect.top()};
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (capabilitiesInstalled) {
            // LWJGL resolves GL calls through the thread-local capabilities; clearing them first
            // keeps a later accidental GL call from writing through a dead context.
            GL.setCapabilities(null);
            capabilitiesInstalled = false;
        }
        WGL.wglMakeCurrent(null, 0, 0);
        WGL.wglDeleteContext(null, context);
        User32.ReleaseDC(hwnd, hdc);
    }
}
