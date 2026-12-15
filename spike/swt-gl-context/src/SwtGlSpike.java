import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.WGL;
import org.lwjgl.opengl.WGLARBCreateContext;
import org.lwjgl.opengl.WGLARBCreateContextProfile;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.windows.GDI32;
import org.lwjgl.system.windows.PIXELFORMATDESCRIPTOR;
import org.lwjgl.system.windows.User32;

/**
 * Spike: create an OpenGL core context on an SWT-owned HWND with LWJGL alone (no GLFW),
 * then present into the canvas on every paint.
 *
 * <p>Not production code. It answers one question: does the route the embedded renderer
 * needs actually work on Windows?
 */
public final class SwtGlSpike {

    private static final float[] TRIANGLE = {
            -0.6f, -0.6f,
            0.6f, -0.6f,
            0f, 0.6f,
    };

    private static final String VERT = "#version 330 core\n"
            + "layout(location=0) in vec2 aPos;\n"
            + "uniform float uAngle;\n"
            + "out vec3 vColor;\n"
            + "void main(){\n"
            + "  float c = cos(uAngle), s = sin(uAngle);\n"
            + "  vec2 p = mat2(c,-s,s,c) * aPos;\n"
            + "  gl_Position = vec4(p, 0.0, 1.0);\n"
            + "  vColor = vec3(0.5 + aPos, 0.5);\n"
            + "}\n";

    private static final String FRAG = "#version 330 core\n"
            + "in vec3 vColor;\n"
            + "out vec4 fragColor;\n"
            + "void main(){ fragColor = vec4(vColor, 1.0); }\n";

    private static final int FRAME_MS = 16;

    private final boolean useFbo;
    private final int autoFrames;

    private Display display;
    private Shell shell;
    private Canvas canvas;
    private long hdc;
    private long context;
    private boolean glReady;
    private boolean contextFailed;
    private int program;
    private int vao;
    private int vbo;
    private int fbo;
    private int colorTexture;
    private int depthRenderbuffer;
    private int frames;
    private boolean closing;
    private float angle;
    private int lastWidth;
    private int lastHeight;

    private SwtGlSpike(boolean useFbo, int autoFrames) {
        this.useFbo = useFbo;
        this.autoFrames = autoFrames;
    }

    public static void main(String[] args) {
        boolean fbo = false;
        int auto = 0;
        for (int i = 0; i < args.length; i++) {
            if ("--fbo".equals(args[i])) fbo = true;
            if ("--auto".equals(args[i]) && i + 1 < args.length) auto = Integer.parseInt(args[++i]);
        }
        new SwtGlSpike(fbo, auto).run();
    }

    private void run() {
        display = new Display();
        shell = new Shell(display);
        shell.setText("SWT + LWJGL core context spike" + (useFbo ? " (FBO blit)" : " (direct)"));
        shell.setSize(640, 480);
        shell.setLayout(new FillLayout());

        // Plain SWT.NONE, not SWT.DOUBLE_BUFFERED and not org.eclipse.swt.opengl.GLCanvas:
        // we choose the pixel format ourselves, and a pixel format can be set on an HWND once.
        canvas = new Canvas(shell, SWT.NONE);
        canvas.addListener(SWT.Paint, this::onPaint);
        canvas.addListener(SWT.Resize, e -> onResize());
        canvas.addListener(SWT.Dispose, e -> disposeGl());

        shell.open();
        shell.layout();

        // The redraw has to be driven by a timer: calling canvas.redraw() after
        // display.sleep() never happens, because sleep() blocks until there is an event.
        if (autoFrames > 0) {
            display.timerExec(FRAME_MS, new Runnable() {
                @Override
                public void run() {
                    if (closing || canvas.isDisposed()) return;
                    canvas.redraw();
                    display.timerExec(FRAME_MS, this);
                }
            });
        }

        while (!shell.isDisposed()) {
            if (!display.readAndDispatch()) display.sleep();
        }
        display.dispose();
        System.out.println("SPIKE: done after " + frames + " frames, contextFailed=" + contextFailed);
    }

    private void onPaint(Event event) {
        if (contextFailed || closing) return;
        if (context == 0 && !ensureContext()) return;
        if (!makeCurrent()) return;
        onResize();
        if (useFbo) GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbo);
        draw();
        if (useFbo) blitFboToWindow();
        // glReadPixels has to happen before the swap: once SwapBuffers has run, the buffer
        // glReadPixels reads from is the one that was just presented, whose contents Windows
        // leaves undefined.
        if (frames == 0) verifyPixelsDrawn();
        if (autoFrames > 0 && frames + 1 >= autoFrames) {
            verifyPixelsDrawn();
            System.out.println("SPIKE: reached " + (frames + 1) + " frames, closing");
            closing = true;
            // Closing the shell from inside the paint listener disposes the canvas underneath
            // the WM_PAINT that is still unwinding, which surfaces later as
            // "SWTException: Widget is disposed" out of readAndDispatch().
            display.timerExec(0, () -> {
                if (!shell.isDisposed()) shell.close();
            });
        }
        GDI32.SwapBuffers(null, hdc);
        frames++;
    }

    /** GetDC, choose a pixel format, then build a core context with WGL_ARB_create_context. */
    private boolean ensureContext() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            hdc = User32.GetDC(canvas.handle);
            if (hdc == 0) {
                System.err.println("SPIKE: GetDC returned 0");
                contextFailed = true;
                return false;
            }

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
            if (format == 0) {
                System.err.println("SPIKE: ChoosePixelFormat failed");
                contextFailed = true;
                return false;
            }
            if (!GDI32.SetPixelFormat(null, hdc, format, pfd)) {
                System.err.println("SPIKE: SetPixelFormat failed");
                contextFailed = true;
                return false;
            }

            // A plain context is only needed to reach wglCreateContextAttribsARB, and is
            // discarded as soon as the core context exists.
            long bootstrap = WGL.wglCreateContext(null, hdc);
            if (bootstrap == 0) {
                System.err.println("SPIKE: wglCreateContext failed");
                contextFailed = true;
                return false;
            }
            if (!WGL.wglMakeCurrent(null, hdc, bootstrap)) {
                System.err.println("SPIKE: wglMakeCurrent(bootstrap) failed");
                contextFailed = true;
                return false;
            }
            GL.createCapabilities();
            boolean hasCreateContext = GL.getCapabilitiesWGL().WGL_ARB_create_context;
            boolean hasProfile = GL.getCapabilitiesWGL().WGL_ARB_create_context_profile;
            System.out.println("SPIKE: WGL_ARB_create_context=" + hasCreateContext
                    + " WGL_ARB_create_context_profile=" + hasProfile);
            if (!hasCreateContext) {
                System.err.println("SPIKE: WGL_ARB_create_context unavailable");
                contextFailed = true;
                return false;
            }

            int[] attribs = {
                    WGLARBCreateContext.WGL_CONTEXT_MAJOR_VERSION_ARB, 3,
                    WGLARBCreateContext.WGL_CONTEXT_MINOR_VERSION_ARB, 3,
                    WGLARBCreateContextProfile.WGL_CONTEXT_PROFILE_MASK_ARB,
                    WGLARBCreateContextProfile.WGL_CONTEXT_CORE_PROFILE_BIT_ARB,
                    0,
            };
            context = WGLARBCreateContext.wglCreateContextAttribsARB(hdc, 0, attribs);
            WGL.wglMakeCurrent(null, 0, 0);
            WGL.wglDeleteContext(null, bootstrap);
            GL.setCapabilities(null);

            if (context == 0) {
                System.err.println("SPIKE: wglCreateContextAttribsARB failed");
                contextFailed = true;
                return false;
            }
            System.out.println("SPIKE: core context created 0x" + Long.toHexString(context));
            return true;
        }
    }

    /**
     * Makes the context current and installs capabilities exactly once. LWJGL stores them in
     * a ThreadLocal, and GL.getCapabilities() throws rather than returning null once the
     * context is current, so a flag is the only reliable guard.
     */
    private boolean makeCurrent() {
        if (!WGL.wglMakeCurrent(null, hdc, context)) {
            System.err.println("SPIKE: wglMakeCurrent(context) failed");
            contextFailed = true;
            return false;
        }
        if (!glReady) {
            GL.createCapabilities();
            System.out.println("SPIKE: context profile mask="
                    + GL11.glGetInteger(GL32.GL_CONTEXT_PROFILE_MASK)
                    + " (core bit=" + GL32.GL_CONTEXT_CORE_PROFILE_BIT + ")"
                    + " version=" + GL11.glGetInteger(GL30.GL_MAJOR_VERSION) + "."
                    + GL11.glGetInteger(GL30.GL_MINOR_VERSION)
                    + " renderer=" + GL11.glGetString(GL11.GL_RENDERER));
            buildPipeline();
            glReady = true;
        }
        return true;
    }

    private void buildPipeline() {
        program = link(VERT, FRAG);
        vao = GL30.glGenVertexArrays();
        GL30.glBindVertexArray(vao);
        vbo = GL15.glGenBuffers();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
        var buffer = MemoryUtil.memCallocFloat(TRIANGLE.length);
        for (float v : TRIANGLE) buffer.put(v);
        buffer.flip();
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, buffer, GL15.GL_STATIC_DRAW);
        GL20.glVertexAttribPointer(0, 2, GL11.GL_FLOAT, false, 0, 0);
        GL20.glEnableVertexAttribArray(0);
        GL30.glBindVertexArray(0);
        MemoryUtil.memFree(buffer);

        if (useFbo) createFbo(640, 480);
        GL11.glClearColor(0.12f, 0.12f, 0.15f, 1f);
    }

    private void onResize() {
        if (!glReady) return;
        int width = Math.max(canvas.getClientArea().width, 1);
        int height = Math.max(canvas.getClientArea().height, 1);
        if (width == lastWidth && height == lastHeight) return;
        lastWidth = width;
        lastHeight = height;
        GL11.glViewport(0, 0, width, height);
        if (useFbo) createFbo(width, height);
        System.out.println("SPIKE: resized to " + width + "x" + height);
    }

    private void createFbo(int width, int height) {
        if (fbo != 0) {
            GL30.glDeleteFramebuffers(fbo);
            GL11.glDeleteTextures(colorTexture);
            GL30.glDeleteRenderbuffers(depthRenderbuffer);
        }
        fbo = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbo);
        colorTexture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, colorTexture);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, width, height, 0,
                GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, 0L);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                GL11.GL_TEXTURE_2D, colorTexture, 0);
        depthRenderbuffer = GL30.glGenRenderbuffers();
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, depthRenderbuffer);
        GL30.glRenderbufferStorage(GL30.GL_RENDERBUFFER, GL14.GL_DEPTH_COMPONENT24, width, height);
        GL30.glFramebufferRenderbuffer(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT,
                GL30.GL_RENDERBUFFER, depthRenderbuffer);
        int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        System.out.println("SPIKE: FBO " + width + "x" + height + " status="
                + (status == GL30.GL_FRAMEBUFFER_COMPLETE ? "complete" : "0x" + Integer.toHexString(status)));
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
    }

    private void draw() {
        angle += 0.03f;
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        GL20.glUseProgram(program);
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uAngle"), angle);
        GL30.glBindVertexArray(vao);
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
        GL30.glBindVertexArray(0);
        GL20.glUseProgram(0);
    }

    /** The fallback route: copy the offscreen colour buffer into the window's back buffer. */
    private void blitFboToWindow() {
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, fbo);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, 0);
        GL30.glBlitFramebuffer(0, 0, lastWidth, lastHeight, 0, 0, lastWidth, lastHeight,
                GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
    }

    private void disposeGl() {
        if (!glReady) return;
        if (vbo != 0) GL15.glDeleteBuffers(vbo);
        if (vao != 0) GL30.glDeleteVertexArrays(vao);
        if (program != 0) GL20.glDeleteProgram(program);
        if (fbo != 0) {
            GL30.glDeleteFramebuffers(fbo);
            GL11.glDeleteTextures(colorTexture);
            GL30.glDeleteRenderbuffers(depthRenderbuffer);
        }
        GL.setCapabilities(null);
        WGL.wglMakeCurrent(null, 0, 0);
        if (context != 0) WGL.wglDeleteContext(null, context);
        if (hdc != 0) User32.ReleaseDC(canvas.handle, hdc);
        glReady = false;
        System.out.println("SPIKE: GL resources released");
    }

    /**
     * Counts pixels that differ from the clear colour so "it painted" is a fact, not an
     * assumption. A single centre sample is not enough: the quad rotates, so the centre can
     * legitimately be background.
     */
    private void verifyPixelsDrawn() {
        if (!glReady) return;
        int side = Math.min(64, Math.min(lastWidth, lastHeight));
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var pixels = stack.malloc(side * side * 4);
            GL11.glReadPixels(lastWidth / 2 - side / 2, lastHeight / 2 - side / 2, side, side,
                    GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
            int drawn = 0;
            for (int i = 0; i < side * side; i++) {
                int r = pixels.get(i * 4) & 0xFF, g = pixels.get(i * 4 + 1) & 0xFF, b = pixels.get(i * 4 + 2) & 0xFF;
                if (!(r == 31 && g == 31 && b == 38)) drawn++;
            }
            System.out.println("SPIKE: " + drawn + "/" + (side * side) + " pixels off clear colour -> "
                    + (drawn > 0 ? "geometry drawn" : "NOTHING DRAWN"));
        }
    }

    private static int link(String vert, String frag) {
        int vs = compile(GL20.GL_VERTEX_SHADER, vert);
        int fs = compile(GL20.GL_FRAGMENT_SHADER, frag);
        int prog = GL20.glCreateProgram();
        GL20.glAttachShader(prog, vs);
        GL20.glAttachShader(prog, fs);
        GL20.glLinkProgram(prog);
        if (GL20.glGetProgrami(prog, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            throw new IllegalStateException("Link failed: " + GL20.glGetProgramInfoLog(prog));
        }
        GL20.glDeleteShader(vs);
        GL20.glDeleteShader(fs);
        return prog;
    }

    private static int compile(int type, String src) {
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, src);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            throw new IllegalStateException("Compile failed: " + GL20.glGetShaderInfoLog(shader));
        }
        return shader;
    }
}
