package io.github.tomusin.voyager.swt;

import java.util.ServiceLoader;

import org.eclipse.swt.SWT;
import org.eclipse.swt.events.MouseEvent;
import org.eclipse.swt.events.MouseListener;
import org.eclipse.swt.events.MouseMoveListener;
import org.eclipse.swt.events.MouseWheelListener;
import org.eclipse.swt.events.PaintEvent;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Event;

import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.render.RenderCapture;
import io.github.tomusin.voyager.core.render.RendererFactory;
import io.github.tomusin.voyager.core.render.RendererHandle;

/**
 * The Voyager 3D view as an SWT widget.
 *
 * <p>Drop it into any composite — an RCP view, a dialog, a plain SWT shell — and it draws the scene
 * it was given, orbiting and zooming under the mouse and highlighting what is selected in the scene.
 * It is an ordinary {@link Canvas}, so it participates in layouts, tabs and splitting exactly like
 * every other SWT control.</p>
 *
 * <h2>Who owns what</h2>
 *
 * <p>The scene is never copied. The panel reads it on every frame, so a host that hides a node, moves
 * one or swaps the selection sees it on the next frame without telling the panel anything. Selection
 * works in both directions: clicking geometry selects the node under the cursor, and
 * {@link RenderScene#select(RenderSceneNode)} from anywhere else lights up the same node here.</p>
 *
 * <p>The panel owns its OpenGL context and destroys it when the widget is disposed. It never touches
 * a context that is not its own, and it never opens a window.</p>
 *
 * <h2>Threading</h2>
 *
 * <p>Like every SWT widget, it may only be used from the display's UI thread. Scene changes arriving
 * from another thread are safe: they only queue a repaint, which is marshalled onto the UI thread.</p>
 */
public final class Viewer3DPanel extends Canvas
        implements MouseListener, MouseMoveListener, MouseWheelListener {

    /**
     * How far the mouse may travel between press and release and still count as a click. The same
     * tolerance the standalone viewer uses: below it, a press was meant to pick something; above it,
     * the drag was meant to orbit.
     */
    private static final double CLICK_TOLERANCE_PX = 3.0;

    /** Orbit radians per device pixel of drag, matching the standalone viewer. */
    private static final float ROTATE_PER_PIXEL = 0.4f;

    /** Zoom factor per wheel notch. */
    private static final float ZOOM_PER_NOTCH = 0.1f;

    /** The button that orbits, the one that slides the picture sideways. SWT numbers them from one. */
    private static final int BUTTON_ORBIT = 1;
    private static final int BUTTON_PAN = 2;

    /**
     * Holding Alt while dragging the orbit button carries the selected parts with the cursor instead of
     * turning the camera. Alt is the natural choice because it is the modifier the other gestures leave
     * free: Ctrl and Shift belong to picking.
     */
    private static final int MOVE_MODIFIER = SWT.ALT;

    /**
     * Holding Shift during a move drag pushes the parts along the line of sight instead of across the
     * screen. Depth is the one direction a drag in the view plane cannot reach, so it needs its own
     * modifier rather than its own gesture.
     */
    private static final int DEPTH_MODIFIER = SWT.SHIFT;

    private RenderScene scene;
    private final RendererFactory factory;

    private GlContext context;
    private CanvasSurface surface;
    private RendererHandle renderer;
    private boolean contextFailed;
    private String failureReason;

    private double pressX;
    private double pressY;
    private double lastX;
    private double lastY;
    /** Which button started the current drag, or 0 when nothing is held down. */
    private int dragButton;
    /**
     * The modifier mask held when the current drag began. The gesture is decided at press rather than
     * at each move: a user who starts orbiting and then reaches for Alt mid-drag should not have the
     * camera handed over to the parts halfway through.
     */
    private int dragModifiers;

    // The panel mirrors the draw options so a key press can flip them; the handle keeps no readable
    // copy of them.
    private boolean faces = true;
    private boolean edges;
    private boolean vertices;
    private boolean coordinateColors;

    /**
     * Creates the view over {@code scene}, taking the renderer from the first
     * {@link RendererFactory} on the classpath.
     *
     * @param parent the composite to build the widget in
     * @param style  SWT style bits; {@code SWT.NONE} is what the renderer wants
     * @param scene  the scene to draw, which must outlive the widget
     */
    public Viewer3DPanel(Composite parent, int style, RenderScene scene) {
        this(parent, style, scene, defaultFactory());
    }

    /**
     * Creates the view over {@code scene} with a renderer the caller chose.
     *
     * <p>Handing the factory over instead of looking it up is what an OSGi host wants: the
     * {@link ServiceLoader} lookup only sees providers in the bundle that carries this class, so a
     * host whose renderer lives in another bundle passes it in — for the modules shipped here,
     * {@code new ViewerRendererFactory()} from
     * {@code io.github.tomusin.voyager.viewer.render}.</p>
     *
     * @param parent  the composite to build the widget in
     * @param style   SWT style bits; {@code SWT.NONE} is what the renderer wants
     * @param scene   the scene to draw, which must outlive the widget
     * @param factory the renderer to draw it with
     */
    public Viewer3DPanel(Composite parent, int style, RenderScene scene, RendererFactory factory) {
        // SWT.NO_BACKGROUND: SWT would erase the widget to the control colour before painting it, and
        // that white rectangle is visible for the moment between the erase and the frame the OpenGL
        // context swaps in. The renderer clears the whole surface itself, so there is nothing for SWT
        // to fill in.
        super(parent, style | SWT.NO_BACKGROUND);
        this.scene = java.util.Objects.requireNonNull(scene, "scene");
        this.factory = java.util.Objects.requireNonNull(factory, "factory");
        addMouseListener(this);
        addMouseMoveListener(this);
        addMouseWheelListener(this);
        addPaintListener(this::onPaint);
        addListener(SWT.Resize, this::onResize);
        addListener(SWT.KeyDown, this::onKeyDown);
        addListener(SWT.Dispose, this::onDispose);
    }

    /** Creates the view over {@code scene} with the default style. */
    public Viewer3DPanel(Composite parent, RenderScene scene) {
        this(parent, SWT.NONE, scene);
    }

    /** Creates the view over {@code scene} with the default style and a chosen renderer. */
    public Viewer3DPanel(Composite parent, RenderScene scene, RendererFactory factory) {
        this(parent, SWT.NONE, scene, factory);
    }

    /**
     * The renderer found on the classpath. Only the no-factory constructors go through this: a
     * modular or bundle-split host cannot rely on the lookup and names its renderer instead.
     */
    private static RendererFactory defaultFactory() {
        return ServiceLoader.load(RendererFactory.class).findFirst().orElseThrow(() ->
                new IllegalStateException("No Voyager renderer on the classpath: add voyager-viewer "
                        + "so a " + RendererFactory.class.getName() + " can be found"));
    }

    /** The scene being drawn. */
    public RenderScene scene() {
        return scene;
    }

    /**
     * The renderer behind this widget, or null until the widget has been shown and has a context.
     * A host rarely needs it; the convenience methods below cover the common cases.
     */
    public RendererHandle renderer() {
        return renderer;
    }

    /**
     * Draws {@code scene} instead of the scene the widget was built with.
     *
     * <p>This is what a host that opens one file after another wants: the widget, its OpenGL context
     * and everything wired to it — the mouse gestures, the layout, any tree showing the same scene —
     * stay in place while the part being drawn changes underneath. The old scene is not closed or
     * cleared; a host that built it keeps it. Nothing is asked of the new scene beyond what a
     * constructor would ask.</p>
     *
     * <p>The renderer goes with the old scene, because it holds GPU objects for that scene's meshes
     * and a draw list built from it. It is replaced here, on the same context, so the switch costs an
     * upload rather than a new context. The camera starts fresh: a pose chosen to frame the previous
     * part says nothing about this one, so the next frame frames the new scene on its own.</p>
     *
     * @param scene the scene to draw from now on
     * @throws IllegalStateException when the widget has been disposed
     */
    public void setScene(RenderScene scene) {
        if (isDisposed()) {
            throw new IllegalStateException("This viewer has been disposed");
        }
        RenderScene next = java.util.Objects.requireNonNull(scene, "scene");
        if (next == this.scene) {
            return;
        }
        this.scene = next;
        if (renderer != null) {
            context.makeCurrent();
            renderer.close();
            surface.close();
            surface = new CanvasSurface(context);
            renderer = factory.create(next, surface);
            // The draw options live on the handle, which was just replaced, while the panel keeps the
            // mirror the key shortcuts flip. Carrying the mirror over is what keeps a part that was
            // showing edges still showing edges after the swap.
            renderer.setFaces(faces);
            renderer.setEdges(edges);
            renderer.setVertices(vertices);
            renderer.setCoordinateColors(coordinateColors);
        }
        requestRedraw();
    }

    /** Whether the widget has an OpenGL context and can draw. */
    public boolean isRealized() {
        return renderer != null;
    }

    /** Why the widget could not start rendering, or null when it has no problem to report. */
    public String failureReason() {
        return failureReason;
    }

    /** Asks for another frame. Safe from any thread. */
    public void requestRedraw() {
        if (isDisposed()) {
            return;
        }
        getDisplay().asyncExec(() -> {
            if (!isDisposed()) {
                redraw();
            }
        });
    }

    public void setFaces(boolean enabled) {
        if (renderer != null) {
            renderer.setFaces(enabled);
            requestRedraw();
        }
    }

    public void setEdges(boolean enabled) {
        if (renderer != null) {
            renderer.setEdges(enabled);
            requestRedraw();
        }
    }

    public void setVertices(boolean enabled) {
        if (renderer != null) {
            renderer.setVertices(enabled);
            requestRedraw();
        }
    }

    /** Colours geometry by its coordinates instead of shading it. */
    public void setCoordinateColors(boolean enabled) {
        if (renderer != null) {
            renderer.setCoordinateColors(enabled);
            requestRedraw();
        }
    }

    /** Frames the whole scene again, undoing every orbit and zoom. */
    public void resetView() {
        if (renderer != null) {
            renderer.resetView();
            requestRedraw();
        }
    }

    /**
     * Moves in until the scene fills the viewport, keeping the current orientation.
     *
     * <p>Useful on its own, and doubly so as a diagnostic: a part that draws as a dot in the middle
     * of the widget is invisible at the default zoom and unmistakable after a fit.</p>
     */
    public void fitAll() {
        if (renderer != null) {
            renderer.fitAll();
            requestRedraw();
        }
    }

    /**
     * Moves in until the selected node fills the viewport, keeping the current orientation.
     *
     * <p>With nothing selected this behaves like {@link #fitAll()}. The orbit stays where it was, so
     * the part grows in place rather than jumping to the middle of the widget.</p>
     */
    public void fitSelection() {
        if (renderer != null) {
            renderer.fitSelection();
            requestRedraw();
        }
    }

    /**
     * Draws the scene into a frame of {@code width} by {@code height} pixels and returns the pixels.
     *
     * <p>This is the widget's answer to "give me a picture of the part" without anyone
     * screenshotting a window: the image comes from the same camera, the same draw options and the
     * same background as the widget, at whatever size the host asks for. The widget is left showing its
     * own frame, so a capture in the middle of an interaction is invisible to whoever is using it.</p>
     *
     * <p>Runs on the UI thread, like every other method here. The pixels are packed
     * {@code 0xAARRGGBB}; see {@link RenderCapture} for the layout, and
     * {@link RendererHandle#setBackgroundColor(float, float, float, float)} for the transparent
     * background that turns the result into a cut-out.</p>
     *
     * @param width  image width in pixels
     * @param height image height in pixels
     * @return the pixels, row-major from the top left
     * @throws IllegalArgumentException  when either size is not positive
     * @throws IllegalStateException     when the widget could not start rendering
     */
    public RenderCapture captureImage(int width, int height) {
        if (contextFailed || isDisposed()) {
            throw new IllegalStateException("This viewer cannot draw"
                    + (failureReason == null ? "" : ": " + failureReason));
        }
        if (context == null && !createContext()) {
            throw new IllegalStateException(failureReason);
        }
        // The same preamble as a paint, so a capture works before the widget has ever been shown, and
        // leaves the widget's framebuffer sized and redrawn afterwards.
        context.makeCurrent();
        context.installCapabilities();
        int[] pixels = deviceSize();
        surface.resize(pixels[0], pixels[1]);
        return renderer.capture(width, height);
    }

    // ---------------------------------------------------------------- painting

    private void onPaint(PaintEvent event) {
        drawFrame();
    }

    private void onResize(Event event) {
        requestRedraw();
    }

    /**
     * Draws one frame if the widget can. Called from the paint listener and from the frame pump, so
     * it has to survive being called before any context exists and after a failed attempt to make
     * one.
     */
    private void drawFrame() {
        if (contextFailed || isDisposed()) {
            return;
        }
        if (context == null && !createContext()) {
            return;
        }
        context.makeCurrent();
        context.installCapabilities();
        int[] pixels = deviceSize();
        surface.resize(pixels[0], pixels[1]);
        renderer.draw();
    }

    private boolean createContext() {
        GlContext created = GlContext.create(handle);
        if (created == null) {
            contextFailed = true;
            failureReason = "The platform refused to create an OpenGL "
                    + GlContext.REQUIRED_MAJOR + "." + GlContext.REQUIRED_MINOR
                    + " core context for this canvas";
            return false;
        }
        context = created;
        surface = new CanvasSurface(context);
        renderer = factory.create(scene, surface);
        return true;
    }

    /**
     * The widget's size in device pixels, which is what a viewport and a pick are measured in.
     *
     * <p>SWT's client area is in logical points; on a scaled display the two disagree, and a viewport
     * built from the logical size renders a blurry, mis-picking picture. When the platform cannot
     * report the true size, the logical size is scaled by the display zoom instead.</p>
     */
    private int[] deviceSize() {
        int[] pixels = context.clientSizeInPixels();
        if (pixels != null && pixels[0] > 0 && pixels[1] > 0) {
            return pixels;
        }
        Rectangle area = getClientArea();
        return new int[] {Math.max(0, area.width), Math.max(0, area.height)};
    }

    // ---------------------------------------------------------------- the mouse

    @Override
    public void mouseDown(MouseEvent event) {
        pressX = event.x;
        pressY = event.y;
        lastX = event.x;
        lastY = event.y;
        dragButton = event.button;
        dragModifiers = event.stateMask;
    }

    @Override
    public void mouseUp(MouseEvent event) {
        dragButton = 0;
        dragModifiers = 0;
        if (renderer == null || event.button != BUTTON_ORBIT) {
            return; // only a left release can pick
        }
        if (Math.hypot(event.x - pressX, event.y - pressY) > CLICK_TOLERANCE_PX) {
            return; // the drag was a camera move or a part move, not a click
        }
        int[] pixel = toDevicePixels(event.x, event.y);
        RenderSceneNode picked = renderer.pickAt(pixel[0], pixel[1]);
        if ((event.stateMask & SWT.CONTROL) != 0) {
            // Ctrl is the "and" key: clicking a part that is already in the group takes it out again,
            // which is how a user corrects one mistake in a selection of twenty.
            scene.toggleSelection(picked);
        } else {
            scene.select(picked);
        }
    }

    @Override
    public void mouseDoubleClick(MouseEvent event) {
        // Nothing to do: a double click is two clicks, and each one already selected.
    }

    @Override
    public void mouseMove(MouseEvent event) {
        if (dragButton == 0 || renderer == null) {
            return;
        }
        float dx = (float) (event.x - lastX) * surfaceScaleX();
        float dy = (float) (event.y - lastY) * surfaceScaleY();
        if (dragButton == BUTTON_PAN) {
            renderer.panBy(dx, dy);
        } else if ((dragModifiers & MOVE_MODIFIER) != 0) {
            // Alt turns the drag into "move the part" rather than "turn the view". Depth is the one
            // direction the screen cannot express, so Shift during the same drag switches the gesture
            // to pushing along the line of sight; dragging up brings the parts towards the viewer.
            if ((event.stateMask & DEPTH_MODIFIER) != 0) {
                renderer.moveSelectedTowardsViewer(-dy);
            } else {
                renderer.moveSelectedBy(dx, dy);
            }
        } else {
            renderer.rotateBy(dy * ROTATE_PER_PIXEL, dx * ROTATE_PER_PIXEL);
        }
        lastX = event.x;
        lastY = event.y;
        requestRedraw();
    }

    @Override
    public void mouseScrolled(MouseEvent event) {
        if (renderer == null) {
            return;
        }
        renderer.zoomBy(1.0f - event.count * ZOOM_PER_NOTCH);
        requestRedraw();
    }

    /**
     * A mouse position in the pixels of the frame that was drawn.
     *
     * <p>SWT reports the cursor in logical points while the viewport is in device pixels, so the
     * position is scaled by the ratio between the client area and the viewport. This is the same
     * conversion the standalone viewer applies to a GLFW cursor.</p>
     */
    private int[] toDevicePixels(double pointX, double pointY) {
        Rectangle area = getClientArea();
        if (area.width <= 0 || area.height <= 0) {
            return new int[] {-1, -1};
        }
        return new int[] {(int) Math.round(pointX * surface.width() / area.width),
                (int) Math.round(pointY * surface.height() / area.height)};
    }

    /** How many device pixels one SWT point is worth across the frame that was drawn. */
    private float surfaceScaleX() {
        Rectangle area = getClientArea();
        return area.width > 0 ? (float) surface.width() / area.width : 1.0f;
    }

    /** How many device pixels one SWT point is worth down the frame that was drawn. */
    private float surfaceScaleY() {
        Rectangle area = getClientArea();
        return area.height > 0 ? (float) surface.height() / area.height : 1.0f;
    }

    // ---------------------------------------------------------------- the keys

    private void onKeyDown(Event event) {
        if (renderer == null) {
            return;
        }
        switch (event.character) {
            case 'c' -> {
                renderer.setCoordinateColors(!coordinateColors);
                coordinateColors = !coordinateColors;
                requestRedraw();
            }
            case 'f' -> {
                faces = !faces;
                renderer.setFaces(faces);
                requestRedraw();
            }
            case 'e' -> {
                edges = !edges;
                renderer.setEdges(edges);
                requestRedraw();
            }
            case 'v' -> {
                vertices = !vertices;
                renderer.setVertices(vertices);
                requestRedraw();
            }
            case 'r' -> resetView();
            case 'a' -> fitAll();
            case 't' -> fitSelection();
            case 'x' -> {
                // One key opens the assembly out and closes it again, which is what makes the gesture
                // usable at all: whoever is looking at a stack of plates wants it open, then shut.
                scene.setExplosionFactor(scene.explosionFactor() > 0.0f ? 0.0f : 1.0f);
                requestRedraw();
            }
            case 'u' -> {
                scene.flipUpsideDown();
                fitAll();
            }
            case ' ' -> scene.toggleSelectedVisibility();
            default -> {
                switch (event.keyCode) {
                    case SWT.ARROW_UP -> scene.selectNext(-1);
                    case SWT.ARROW_DOWN -> scene.selectNext(1);
                    default -> { }
                }
            }
        }
    }

    // ---------------------------------------------------------------- disposal

    private void onDispose(Event event) {
        if (renderer == null) {
            return;
        }
        // The renderer frees GPU objects, so it has to run while its context is still current.
        // Closing the surface and the renderer after the context is gone leaks VRAM.
        try {
            context.makeCurrent();
            renderer.close();
            surface.close();
        } catch (RuntimeException ignored) {
            // A dead context cannot be reasoned with; the OS reclaims it with the window.
        } finally {
            context.close();
            renderer = null;
            surface = null;
            context = null;
        }
    }
}
