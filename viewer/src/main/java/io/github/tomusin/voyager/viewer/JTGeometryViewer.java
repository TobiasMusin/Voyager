package io.github.tomusin.voyager.viewer;

import io.github.tomusin.voyager.core.Matrix4x4f;
import io.github.tomusin.voyager.core.hub.RenderMesh;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.core.render.FramingMode;
import io.github.tomusin.voyager.viewer.render.Camera;
import io.github.tomusin.voyager.viewer.render.DrawList;
import io.github.tomusin.voyager.viewer.render.DrawOptions;
import io.github.tomusin.voyager.viewer.render.GlfwSurface;
import io.github.tomusin.voyager.core.render.GraphicsSurface;
import io.github.tomusin.voyager.viewer.render.Renderer;
import io.github.tomusin.voyager.viewer.render.Shaders;

import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.system.MemoryStack;

import java.nio.IntBuffer;
import java.util.List;

import static org.lwjgl.glfw.Callbacks.glfwFreeCallbacks;
import static org.lwjgl.glfw.GLFW.GLFW_CONTEXT_VERSION_MAJOR;
import static org.lwjgl.glfw.GLFW.GLFW_CONTEXT_VERSION_MINOR;
import static org.lwjgl.glfw.GLFW.GLFW_FALSE;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_A;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_C;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_DOWN;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_E;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_F;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_R;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_SPACE;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_T;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_U;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_UP;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_V;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_X;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_ALT;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_SHIFT;
import static org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT;
import static org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_MIDDLE;
import static org.lwjgl.glfw.GLFW.GLFW_OPENGL_CORE_PROFILE;
import static org.lwjgl.glfw.GLFW.GLFW_OPENGL_FORWARD_COMPAT;
import static org.lwjgl.glfw.GLFW.GLFW_OPENGL_PROFILE;
import static org.lwjgl.glfw.GLFW.GLFW_PRESS;
import static org.lwjgl.glfw.GLFW.GLFW_RELEASE;
import static org.lwjgl.glfw.GLFW.GLFW_RESIZABLE;
import static org.lwjgl.glfw.GLFW.GLFW_SAMPLES;
import static org.lwjgl.glfw.GLFW.GLFW_TRUE;
import static org.lwjgl.glfw.GLFW.GLFW_VISIBLE;
import static org.lwjgl.glfw.GLFW.glfwCreateWindow;
import static org.lwjgl.glfw.GLFW.glfwDefaultWindowHints;
import static org.lwjgl.glfw.GLFW.glfwGetCursorPos;
import static org.lwjgl.glfw.GLFW.glfwGetWindowSize;
import static org.lwjgl.glfw.GLFW.glfwInit;
import static org.lwjgl.glfw.GLFW.glfwMakeContextCurrent;
import static org.lwjgl.glfw.GLFW.glfwPollEvents;
import static org.lwjgl.glfw.GLFW.glfwSetCursorPosCallback;
import static org.lwjgl.glfw.GLFW.glfwSetErrorCallback;
import static org.lwjgl.glfw.GLFW.glfwSetKeyCallback;
import static org.lwjgl.glfw.GLFW.glfwSetMouseButtonCallback;
import static org.lwjgl.glfw.GLFW.glfwSetScrollCallback;
import static org.lwjgl.glfw.GLFW.glfwSetWindowShouldClose;
import static org.lwjgl.glfw.GLFW.glfwShowWindow;
import static org.lwjgl.glfw.GLFW.glfwSwapInterval;
import static org.lwjgl.glfw.GLFW.glfwTerminate;
import static org.lwjgl.glfw.GLFW.glfwWindowHint;
import static org.lwjgl.glfw.GLFW.glfwWindowShouldClose;
import static org.lwjgl.system.MemoryUtil.NULL;

/**
 * Standalone OpenGL viewer for JT geometry.
 *
 * <p>All of the drawing lives in {@link Renderer}. This class only opens a GLFW window, turns input
 * into camera and option changes, and pumps frames. An application that embeds the renderer builds
 * its own {@link GraphicsSurface} and never touches this class.</p>
 *
 * <p>Usage: {@code java io.github.tomusin.voyager.viewer.JTGeometryViewer <path-to-jt-file>}</p>
 */
public class JTGeometryViewer {

    private static final int WIDTH = 1024, HEIGHT = 768;

    /**
     * How far the cursor may travel between a left press and its release and still count as a click.
     * Anything more is an orbit, and ending one should not change the selection.
     */
    private static final double CLICK_TOLERANCE_PX = 3.0;

    /** The buttons that move the camera: left orbits, middle slides the picture sideways. */
    private static final int BUTTON_ORBIT = GLFW_MOUSE_BUTTON_LEFT;
    private static final int BUTTON_PAN = GLFW_MOUSE_BUTTON_MIDDLE;

    private long window;
    private GraphicsSurface surface;
    private Renderer renderer;
    private final Camera camera = new Camera();

    /** The scene to draw, or null when the caller handed over bare coordinate arrays. */
    private RenderScene renderScene;
    /** The pre-built list for the bare-coordinates case, which has no {@link RenderScene}. */
    private DrawList standaloneDrawList;

    private SceneGraphWindow sceneGraphWindow;
    private DrawOptions options = DrawOptions.DEFAULT;

    private double lastMouseX, lastMouseY;
    /** Which button is held down: 0 none, {@link #BUTTON_ORBIT} orbits, {@link #BUTTON_PAN} slides. */
    private int dragButton;
    /**
     * The modifiers held when the current drag began. The gesture is chosen at press, so reaching for
     * Alt halfway through an orbit does not hand the camera over to the parts mid-drag.
     */
    private int dragMods;
    /** Reused by {@link #moveSelected(float, float)} so a drag allocates nothing. */
    private final org.joml.Vector3f moveOffset = new org.joml.Vector3f();
    /** Where the left button went down, so a click can be told from a drag. */
    private double pressX, pressY;
    /** The frame on screen, which is what a click is measured against. */
    private DrawList currentDraw;

    // ───────── entry points ─────────

    public static void main(String[] args) {
        // A 100×80×60 box, so the viewer can be run with no file at all.
        float[][] coords = {
            {100, 100, 100,   0,   0,   0,   0, 100},  // X
            {  0,   0,  80,   0,  80,  80,   0,   0},  // Y
            { 60,   0,   0,   0,   0,  60,  60,  60}   // Z
        };
        new JTGeometryViewer().launchWithCoords(coords);
    }

    /** Open a window showing the hierarchy of every session, and block until it closes. */
    public static void showScene(List<SceneSession> sessions) {
        new JTGeometryViewer().launchWithScene(sessions);
    }

    // ───────── public API ─────────

    public void launchWithCoords(float[][] coords) {
        launchWithCoords(coords, new int[0]);
    }

    /** Show bare vertex arrays, with topology when the caller has it. */
    public void launchWithCoords(float[][] coords, int[] triangleIndices) {
        standaloneDrawList = drawListOf(coords, triangleIndices);
        launch();
    }

    private void launchWithScene(List<SceneSession> sessions) {
        renderScene = RenderScene.fromSessions(sessions);
        if (renderScene.visibleGeometryNodes().isEmpty()) {
            System.out.println("No decodable triangle geometry found to render.");
            return;
        }
        launch();
    }

    /**
     * Wraps coordinate arrays in a draw list.
     *
     * <p>The demo arrays can hold non-finite values from a bad dequantization; they become zero so
     * the mesh stays drawable, and the bounding box in {@link DrawList} skips them when framing.</p>
     */
    private static DrawList drawListOf(float[][] coords, int[] triangleIndices) {
        int vertexCount = coords[0].length;
        float[] positions = new float[vertexCount * 3];
        for (int i = 0; i < vertexCount; i++) {
            positions[i * 3] = finite(coords[0][i]);
            positions[i * 3 + 1] = finite(coords[1][i]);
            positions[i * 3 + 2] = finite(coords[2][i]);
        }
        RenderMesh mesh = new RenderMesh(positions, triangleIndices);
        DrawList.BoundingBox bounds = new DrawList.BoundingBox();
        bounds.addAll(positions, Matrix4x4f.IDENTITY.storage());
        return DrawList.of(List.of(new DrawList.Entry(null, mesh, false, Matrix4x4f.IDENTITY.storage())),
                bounds);
    }

    private static String upAxisName(RenderScene scene) {
        RenderScene.UpAxis axis = scene.upAxis();
        return axis == null ? "custom" : axis.label();
    }

    private static float finite(float value) {
        return Float.isFinite(value) ? value : 0.0f;
    }

    // ───────── window, input, loop ─────────

    private void launch() {
        init();
        if (renderScene != null && System.getProperty("org.graalvm.nativeimage.imagecode") == null) {
            sceneGraphWindow = SceneGraphWindow.show(renderScene, camera::reset, () -> renderer.fitAll(camera),
                    () -> renderer.fitSelection(camera, renderScene.selectedNode()),
                    enabled -> options = options.withCoordinateColor(enabled),
                    enabled -> options = options.withFaces(enabled),
                    enabled -> options = options.withEdges(enabled),
                    enabled -> options = options.withVertices(enabled));
        }
        loop();
        cleanup();
    }

    private void init() {
        GLFWErrorCallback.createPrint(System.err).set();
        if (!glfwInit()) {
            throw new IllegalStateException("Unable to initialise GLFW");
        }

        glfwDefaultWindowHints();
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        glfwWindowHint(GLFW_OPENGL_FORWARD_COMPAT, GLFW_TRUE);
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_RESIZABLE, GLFW_TRUE);
        // The standalone window asks its own context for multisampled samples, which is the only way a
        // GLFW window gets them: unlike an offscreen surface, there is no framebuffer of ours to build
        // the samples into. GLFW picks the nearest it has when a count is unavailable, so a driver
        // without multisampling still opens a window.
        glfwWindowHint(GLFW_SAMPLES, RenderScene.DEFAULT_SAMPLE_COUNT);

        window = glfwCreateWindow(WIDTH, HEIGHT, "JT Geometry Viewer", NULL, NULL);
        if (window == NULL) {
            throw new IllegalStateException("Failed to create GLFW window");
        }

        glfwSetMouseButtonCallback(window, (w, button, action, mods) -> {
            double[] x = new double[1];
            double[] y = new double[1];
            glfwGetCursorPos(w, x, y);
            if (button != BUTTON_ORBIT && button != BUTTON_PAN) {
                return;
            }
            if (action == GLFW_PRESS) {
                dragButton = button;
                dragMods = mods;
                lastMouseX = pressX = x[0];
                lastMouseY = pressY = y[0];
                return;
            }
            dragButton = 0;
            // A release near where the press happened is a click, not the end of a camera move.
            if (button != BUTTON_ORBIT || renderScene == null || Math.abs(x[0] - pressX) > CLICK_TOLERANCE_PX
                    || Math.abs(y[0] - pressY) > CLICK_TOLERANCE_PX) {
                return;
            }
            int[] pixel = toFramebuffer(x[0], y[0]);
            RenderSceneNode picked = renderer.pickAt(currentDraw, camera, pixel[0], pixel[1]);
            if ((mods & GLFW_MOD_CONTROL) != 0) {
                // Ctrl is the "and" key: a part that is already in the group drops out of it again.
                renderScene.toggleSelection(picked);
            } else {
                renderScene.select(picked);
            }
            System.out.println(renderScene.selectionSize() > 1
                    ? "Selected " + renderScene.selectionSize() + " elements"
                    : picked == null ? "Nothing selected" : "Selected " + picked.label());
        });
        glfwSetCursorPosCallback(window, (w, x, y) -> {
            float dx = (float) (x - lastMouseX);
            float dy = (float) (y - lastMouseY);
            if (dragButton == BUTTON_PAN) {
                // A pan owns the pivot, so framing stops being automatic: otherwise the next frame
                // would re-centre on the scene and the drag would vanish.
                camera.setFramingMode(FramingMode.MANUAL);
                pan(dx, dy);
            } else if (dragButton == BUTTON_ORBIT && (dragMods & GLFW_MOD_ALT) != 0) {
                // Alt turns the drag into "move the part" instead of "turn the view". Shift during the
                // same drag pushes along the line of sight, the one direction the screen cannot show.
                moveSelected(dx, dy);
            } else if (dragButton == BUTTON_ORBIT) {
                camera.rotateBy(dy * 0.4f, dx * 0.4f);
            } else {
                return;
            }
            lastMouseX = x;
            lastMouseY = y;
        });
        glfwSetScrollCallback(window, (w, xoff, yoff) -> camera.zoomBy(1.0f - (float) yoff * 0.1f));

        glfwSetKeyCallback(window, (w, key, scancode, action, mods) -> {
            if (action != GLFW_RELEASE) {
                return;
            }
            switch (key) {
                case GLFW_KEY_ESCAPE -> glfwSetWindowShouldClose(w, true);
                case GLFW_KEY_C -> {
                    options = options.withCoordinateColor(!options.coordinateColor());
                    System.out.println(options.coordinateColor()
                            ? "Coordinate color mode" : "Blinn-Phong lighting mode");
                }
                case GLFW_KEY_F -> options = options.withFaces(!options.faces());
                case GLFW_KEY_E -> options = options.withEdges(!options.edges());
                case GLFW_KEY_V -> options = options.withVertices(!options.vertices());
                case GLFW_KEY_R -> camera.reset();
                case GLFW_KEY_A -> renderer.fitAll(camera);
                case GLFW_KEY_T -> renderer.fitSelection(camera, renderScene == null ? null : renderScene.selectedNode());
                case GLFW_KEY_X -> {
                    if (renderScene != null) {
                        // One key opens the assembly out and shuts it again.
                        float factor = renderScene.explosionFactor() > 0.0f ? 0.0f : 1.0f;
                        renderScene.setExplosionFactor(factor);
                        System.out.println(factor > 0.0f
                                ? "Exploded " + renderScene.explosionTargets().size() + " elements"
                                : "Explosion closed");
                    }
                }
                case GLFW_KEY_U -> {
                    if (renderScene != null) {
                        renderScene.flipUpsideDown();
                        System.out.println("Flipped: " + upAxisName(renderScene));
                    }
                }
                case GLFW_KEY_UP -> {
                    if (renderScene != null) {
                        renderScene.selectNext(-1);
                    }
                }
                case GLFW_KEY_DOWN -> {
                    if (renderScene != null) {
                        renderScene.selectNext(1);
                    }
                }
                case GLFW_KEY_SPACE -> {
                    if (renderScene != null) {
                        renderScene.toggleSelectedVisibility();
                    }
                }
                default -> { }
            }
        });

        glfwMakeContextCurrent(window);
        glfwSwapInterval(1);
        glfwShowWindow(window);

        surface = new GlfwSurface(window);
        renderer = new Renderer(Shaders.DEFAULT);
    }

    /**
     * Cursor position in the framebuffer's pixels. GLFW reports the cursor in window coordinates,
     * which differ from the framebuffer's on a scaled display, and the viewport the renderer set is
     * measured in framebuffer pixels.
     */
    private int[] toFramebuffer(double windowX, double windowY) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer width = stack.mallocInt(1);
            IntBuffer height = stack.mallocInt(1);
            glfwGetWindowSize(window, width, height);
            int windowW = width.get(0);
            int windowH = height.get(0);
            if (windowW <= 0 || windowH <= 0) {
                return new int[] {-1, -1};
            }
            return new int[] {(int) Math.round(windowX * surface.width() / windowW),
                    (int) Math.round(windowY * surface.height() / windowH)};
        }
    }

    /**
     * Slides the picture by a cursor movement in window coordinates.
     *
     * <p>The pan is measured in framebuffer pixels, because that is what the viewport is measured in;
     * on a scaled display the two differ, so the same conversion a click uses is applied here.</p>
     */
    private void pan(float dxWindow, float dyWindow) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer width = stack.mallocInt(1);
            IntBuffer height = stack.mallocInt(1);
            glfwGetWindowSize(window, width, height);
            int windowW = width.get(0);
            int windowH = height.get(0);
            if (windowW <= 0 || windowH <= 0) {
                return;
            }
            camera.panBy(dxWindow * surface.width() / windowW, dyWindow * surface.height() / windowH,
                    surface.height());
        }
    }

    /**
     * Carries the selected elements with a cursor movement in window coordinates.
     *
     * <p>Shift during the drag moves them along the line of sight instead of across the screen, which
     * is the only way to reach depth with a mouse. Like a pan, the movement is measured in framebuffer
     * pixels because that is what the viewport is measured in.</p>
     */
    private void moveSelected(float dxWindow, float dyWindow) {
        if (renderScene == null || renderScene.selectionSize() == 0) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer width = stack.mallocInt(1);
            IntBuffer height = stack.mallocInt(1);
            glfwGetWindowSize(window, width, height);
            int windowW = width.get(0);
            int windowH = height.get(0);
            if (windowW <= 0 || windowH <= 0) {
                return;
            }
            float dx = dxWindow * surface.width() / windowW;
            float dy = dyWindow * surface.height() / windowH;
            if ((dragMods & GLFW_MOD_SHIFT) != 0) {
                renderer.moveTowardsViewer(camera, -dy, moveOffset);
            } else {
                renderer.moveInPlane(camera, dx, dy, moveOffset);
            }
            renderScene.moveSelected(moveOffset.x, moveOffset.y, moveOffset.z);
        }
    }

    private void loop() {
        while (!glfwWindowShouldClose(window)) {
            currentDraw = renderScene != null ? DrawList.from(renderScene) : standaloneDrawList;
            renderer.render(currentDraw, camera, options, surface);
            glfwPollEvents();
        }
    }

    private void cleanup() {
        if (sceneGraphWindow != null) {
            sceneGraphWindow.close();
        }
        renderer.close();
        surface.close();

        glfwFreeCallbacks(window);
        glfwTerminate();
        GLFWErrorCallback callback = glfwSetErrorCallback(null);
        if (callback != null) {
            callback.free();
        }
    }
}
