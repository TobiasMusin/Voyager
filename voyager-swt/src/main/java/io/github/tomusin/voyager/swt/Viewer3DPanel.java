package io.github.tomusin.voyager.swt;

import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import org.eclipse.swt.SWT;
import org.eclipse.swt.events.MouseEvent;
import org.eclipse.swt.events.MouseListener;
import org.eclipse.swt.events.MouseMoveListener;
import org.eclipse.swt.events.MouseWheelListener;
import org.eclipse.swt.events.PaintEvent;
import org.eclipse.swt.graphics.Cursor;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;

import io.github.tomusin.voyager.core.BoundingBox;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.render.CameraPose;
import io.github.tomusin.voyager.core.render.FramingMode;
import io.github.tomusin.voyager.core.render.MarqueeScope;
import io.github.tomusin.voyager.core.render.OrbitPose;
import io.github.tomusin.voyager.core.render.Projection;
import io.github.tomusin.voyager.core.render.RenderCapture;
import io.github.tomusin.voyager.core.render.RendererFactory;
import io.github.tomusin.voyager.core.render.RendererHandle;
import io.github.tomusin.voyager.core.render.ShadingMode;
import io.github.tomusin.voyager.core.render.Viewport;
import io.github.tomusin.voyager.core.render.gizmo.GizmoHandle;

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

    /**
     * The button that opens the {@linkplain #contextMenu() context menu}. SWT numbers it three, which
     * is the button no gesture here uses: the left one orbits and picks, the middle one pans.
     */
    private static final int BUTTON_MENU = 3;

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

    /**
     * The distance a camera keeps before it has measured anything, which is the distance a renderer
     * reports for a scene with no geometry. A view whose scene is empty answers with it so that the
     * answer never depends on whether a renderer happens to exist yet.
     */
    private static final float UNMEASURED_DISTANCE = 1.0f;

    private RenderScene scene;
    private final RendererFactory factory;

    private GlContext context;
    private CanvasSurface surface;
    private RendererHandle renderer;
    /**
     * The sample count {@link #surface} was built with.
     *
     * <p>A surface fixes its sample count when it is created, because that is when the driver allocates
     * the multisampled storage. So a scene whose {@link RenderScene#sampleCount()} changed cannot be
     * reconfigured in place: the next frame notices the difference here and builds a new surface, which
     * is also why the count is remembered rather than read back from the surface — the surface has
     * already lowered it to what the driver offers.</p>
     */
    private int surfaceSamples;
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
    /**
     * The gizmo handle grabbed by the most recent press, or {@code null} when that press was meant
     * for the camera or for picking. While this is set, the mouse drags the selection instead of
     * orbiting and the release is never treated as a click. Only the grip it describes matters: the
     * renderer re-finds the handle in the gizmo it is drawing now, so the coordinates kept here are
     * never read back.
     */
    private GizmoHandle dragHandle;

    /**
     * The handle the cursor was last resting on, or {@code null} when it rested on nothing.
     *
     * <p>Only the grip it describes matters, and it is compared by type and axes rather than by value:
     * the gizmo is rebuilt around the selection for every frame, so a handle that has not moved is still
     * a different record after a redraw. Keeping the last answer here lets a still cursor cost nothing —
     * the renderer is only told, and the canvas only redrawn, when the cursor really moved from one grip
     * to another.</p>
     */
    private GizmoHandle hoverHandle;

    // The panel mirrors the draw options so a key press can flip them; the handle keeps no readable
    // copy of them.
    private boolean faces = true;
    private boolean edges;
    private boolean vertices;
    private boolean coordinateColors;
    /**
     * How the faces are shaded, mirrored here for the same reason the draw options are: the widget can
     * be configured before it has a GL context, and a scene swap builds a new handle that knows nothing
     * about the view.
     */
    private ShadingMode shading = ShadingMode.defaultMode();
    /**
     * Whether the measuring grid on the ground is showing.
     *
     * <p>Mirrored here for the same reason the draw options are: the widget may be configured before
     * it has a GL context, and a scene swap builds a new handle that knows nothing about the view.</p>
     */
    private boolean groundGrid;
    /**
     * Whether a left drag over empty picture draws a rubber band that selects what is inside it.
     *
     * <p>Mirrored here for the same reason the grid is: the wish can arrive before the widget has a GL
     * context, and it belongs to the view rather than to a scene. Off by default because a left drag is
     * the orbit gesture, and a user who has not asked for box select would have their camera taken away
     * from them.</p>
     */
    private boolean marqueeSelecting;
    /**
     * True while a band is being dragged, so the same drag is not also read as an orbit.
     *
     * <p>The start of the drag is {@link #pressX} and {@link #pressY}, which every press already
     * records.</p>
     */
    private boolean marqueeDrag;
    /**
     * How far up the structure a band reaches, leaves only until the host says otherwise.
     *
     * <p>Mirrored here for the same reason box select itself is: the wish can arrive before the widget
     * has a GL context. Rings the difference between "the parts I drew the band around" and "the
     * assembly one of those parts happens to head" — see {@link MarqueeScope}.</p>
     */
    private MarqueeScope marqueeScope = MarqueeScope.LEAVES;
    /**
     * The cross drawn over the canvas while box select is armed, or {@code null} while it is not.
     *
     * <p>A left drag means something different while box select is on, and a cursor that still looks
     * like the orbit cursor promises a rotate the drag will not deliver. SWT's stock cross is the same
     * shape Blender uses, so it needs no artwork of its own; it is created on demand because a cursor
     * belongs to a display and the panel may never be shown.</p>
     */
    private Cursor marqueeCursor;
    /**
     * Whether manipulating a part keeps the view exactly as it is, true until the host says otherwise.
     *
     * <p>Mirrored here for the same reason the grid is: the wish can arrive before the widget has a GL
     * context, and a scene swap builds a handle that knows nothing about the view. It starts true
     * because a part being placed has to stay under the cursor - see
     * {@link RendererHandle#cameraHoldsWhileManipulating()}.</p>
     */
    private boolean cameraHolds = true;
    /**
     * The clear colour the host asked for, or {@code null} for the renderer's own default. Held here
     * rather than only on the handle so a request made before the first frame, or before a scene
     * swap, is not lost.
     */
    private float[] background;
    /**
     * The gradient the host asked for, bottom edge first and top edge last with the alpha at the end,
     * or {@code null} when the backdrop is a flat colour.
     *
     * <p>Mutually exclusive with {@link #background}: whichever of the two setters ran last is what the
     * widget replays, because a host asking for a plain colour after a gradient means the plain colour.
     * Remembered here for the same reason the colour is - a request can arrive before the first frame.</p>
     */
    private float[] backgroundGradient;
    /**
     * The framing the host asked for, or {@code null} to leave the renderer's choice alone. A handle
     * is built with automatic framing, so a host that says "I own the camera" before the widget has
     * been shown would otherwise have that said to it twice: once now, once again when the first
     * frame arrives.
     */
    private FramingMode framing;
    /**
     * A camera the host chose, kept until a renderer exists to be driven by it.
     *
     * <p>A handle cannot place a camera on its own: the distance a host asks for is in scene units,
     * and the renderer only learns how big the scene is from the first frame it draws. The camera
     * module holds the requested distance until then (see
     * {@link RendererHandle#setCamera(CameraPose, Projection)}), so the pose is handed over as soon
     * as there is a handle to hand it to and takes effect the moment the scene has a size.</p>
     */
    private CameraPose camera;
    /** How the scene is flattened, or {@code null} for the renderer's default. */
    private Projection projection;
    /**
     * Asks for a frame whenever the scene says it draws differently.
     *
     * <p>The panel reads the scene on every frame, so it never needs to be told what changed — but it
     * does need to be told that something did. Without this, a selection made outside the widget (a
     * click in a model tree, a host restoring a saved selection, a part hidden by a handler) stays
     * invisible until the mouse happens to move the camera.</p>
     */
    private final Consumer<RenderScene.Change> sceneChangeListener = change -> requestRedraw();
    /**
     * Whom to tell when the {@code g} key changed the ground grid, or {@code null} while no host cares.
     *
     * <p>The draw options travel the other way: the scene holds them and a control panel listens to the
     * scene. The grid belongs to the view rather than to a scene, so nothing announces it when a key
     * press flips it, and a checkbox left showing the value from before the key is worse than no key.
     * Only the key path reports: a host that just called {@link #setGroundGrid(boolean)} knows what it
     * asked for, and echoing it back invites a wiring that calls itself.</p>
     */
    private Consumer<Boolean> groundGridWatcher;
    /**
     * Whom to tell when the {@code b} key changed box select, or {@code null} while no host cares.
     *
     * <p>Same reason as {@link #groundGridWatcher}: box select belongs to the view rather than to a
     * scene, so nothing announces it when a key flips it, and a toolbar button left showing the value
     * from before the key is worse than no key. Only the key path reports.</p>
     */
    private Consumer<Boolean> marqueeWatcher;
    /**
     * Whom to tell when the context menu changed the camera hold, or {@code null} while no host cares.
     *
     * <p>Same reason as {@link #groundGridWatcher}: the hold belongs to the view rather than to a scene,
     * so nothing announces it when the menu flips it, and a tick left showing the value from before the
     * click is worse than no menu item. Only the menu path reports.</p>
     */
    private Consumer<Boolean> cameraHoldWatcher;
    /**
     * Whether a frame is already queued, so a burst of scene changes costs one frame rather than one
     * per change. A file load announces a visibility change per node, and each of those would
     * otherwise queue its own paint.
     */
    private final AtomicBoolean redrawQueued = new AtomicBoolean();

    /**
     * The menu the right button opens, built the first time it is needed.
     *
     * <p>Lazily created because a menu is a window-system resource: a widget that is constructed and
     * thrown away by a layout, or one in a dialog nobody right-clicks in, should not have paid for one.
     * The items are created once and their enabled state is settled on every {@code Show}, so the menu
     * always describes the selection as it is now without being rebuilt.</p>
     */
    private Menu contextMenu;
    private MenuItem flyToItem;
    private MenuItem hideOthersItem;
    private MenuItem explodeItem;
    private MenuItem explodeWithChildrenItem;
    private record SpreadGesture(int startX, List<RenderSceneNode> targets, float initial,
            List<RenderScene.Spread> previous, boolean continuing) {}
    private SpreadGesture spread;
    private RenderScene.Axis spreadAxis;
    private float spreadAmount;
    private boolean consumeSpreadRelease;
    private MenuItem groundGridItem;
    private MenuItem cameraHoldItem;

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
        addListener(SWT.Traverse, event -> {
            if (spread != null && (event.detail == SWT.TRAVERSE_ESCAPE || event.detail == SWT.TRAVERSE_RETURN)) {
                event.doit = false;
                finishSpread(event.detail == SWT.TRAVERSE_ESCAPE);
            }
        });
        addListener(SWT.FocusOut, event -> finishSpread(true));
        addListener(SWT.MouseExit, this::onMouseExit);
        addListener(SWT.Dispose, this::onDispose);
        scene.addListener(sceneChangeListener);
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
     * The camera the view is showing, or will show once it can.
     *
     * <p>With no renderer yet and no camera the host chose, the answer is the camera the first frame
     * would build: the middle of what is on screen, at the starting angles, far enough back to hold it
     * at the default zoom. A host that asks about its camera before the widget has been shown therefore
     * gets the picture it is about to get rather than a failure, which matters because a camera is
     * usually asked for in order to be nudged and set back.</p>
     *
     * @return the camera, which is never null: a scene with no geometry is looked at from the default
     *         distance, and the frame that brings geometry replaces it
     */
    public CameraPose cameraPose() {
        if (renderer != null && (camera != null || renderer.hasMeasuredScene())) {
            return renderer.cameraPose();
        }
        return camera != null ? camera : startingPose();
    }

    /**
     * The rectangle the last frame was really drawn into, in device pixels; zero on both sides until
     * something has been drawn.
     *
     * <p>Set this beside {@link #measuredSize()} to see whether the camera was fitted to the window the
     * user is looking at. A fit is only ever measured against the frame last drawn, so a part that
     * fills a fraction of the canvas usually means the two disagree rather than that the fit is wrong.</p>
     */
    public Viewport viewport() {
        return renderer != null ? renderer.viewport() : new Viewport(0, 0);
    }

    /**
     * What the widget believes its own size is right now, in device pixels — the rectangle the next
     * frame would be drawn into.
     */
    public Viewport measuredSize() {
        if (context == null || isDisposed()) {
            return new Viewport(0, 0);
        }
        int[] pixels = deviceSize();
        return new Viewport(pixels[0], pixels[1]);
    }

    /**
     * The camera a renderer would be holding on its first draw.
     *
     * <p>The framing a renderer applies on frame one is the centre of the geometry it measured, at the
     * starting angles, at {@link OrbitPose#DEFAULT_ZOOM} times the longest side of that geometry.
     * Reproducing that here keeps "where is the camera" answerable before the first frame without
     * asking a renderer to measure something it has never seen.</p>
     *
     * <p>A scene with no geometry is answered the way a renderer answers it: looked at from the origin
     * at a unit distance, because there is no size to be framed at. The frame that brings geometry
     * replaces both the pivot and the distance.</p>
     */
    private CameraPose startingPose() {
        BoundingBox bounds = scene.visibleGeometryBounds();
        if (!bounds.isValid()) {
            return new CameraPose(0.0f, 0.0f, 0.0f, UNMEASURED_DISTANCE,
                    CameraPose.DEFAULT_ROTATION_X, CameraPose.DEFAULT_ROTATION_Y);
        }
        float extent = bounds.extent();
        return new CameraPose(bounds.centerX(), bounds.centerY(), bounds.centerZ(),
                extent > 0.0f ? OrbitPose.DEFAULT_ZOOM * extent : UNMEASURED_DISTANCE,
                CameraPose.DEFAULT_ROTATION_X, CameraPose.DEFAULT_ROTATION_Y);
    }

    /**
     * How the scene is being flattened, or {@code null} when nobody has said yet and no renderer exists
     * to answer.
     */
    public Projection projection() {
        return renderer != null ? renderer.projection() : projection;
    }

    /**
     * Who owns the camera, or {@code null} when nobody has said yet and no renderer exists to answer.
     * Handing over a camera counts as saying so.
     */
    public FramingMode framingMode() {
        if (renderer != null) {
            return renderer.framingMode();
        }
        return framing != null ? framing : (camera != null ? FramingMode.MANUAL : null);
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
     * upload rather than a new context. Everything the host configured on the view — the draw options,
     * the background, the framing mode and a camera it chose itself — is replayed onto the new
     * renderer, because none of it says anything about which part is being drawn. A camera the host
     * never chose is not replayed: the next frame frames the new scene on its own.</p>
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
        finishSpread(true);
        this.scene.removeListener(sceneChangeListener);
        this.scene = next;
        this.scene.addListener(sceneChangeListener);
        hoverHandle = null; // the new renderer draws its own gizmo, with nothing lit
        if (renderer != null) {
            context.makeCurrent();
            renderer.close();
            surface.close();
            surfaceSamples = next.sampleCount();
            surface = new CanvasSurface(context, surfaceSamples);
            renderer = factory.create(next, surface);
            applyViewState();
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

    /**
     * Draws a frame straight away instead of queueing one, so a host can find out on the spot whether
     * this widget is able to draw at all.
     *
     * @return {@code true} if a frame was drawn
     */
    public boolean drawNow() {
        drawFrame();
        return renderer != null;
    }

    /**
     * Asks for another frame. Safe from any thread.
     *
     * <p>Repeated requests before the next paint collapse into one frame: the scene announces a
     * change per node while a file loads, and drawing a frame for each of those would only show the
     * viewer the last state anyway.</p>
     */
    public void requestRedraw() {
        if (isDisposed()) {
            return;
        }
        if (!redrawQueued.compareAndSet(false, true)) {
            return; // a frame is already on its way
        }
        getDisplay().asyncExec(() -> {
            redrawQueued.set(false);
            if (!isDisposed()) {
                redraw();
            }
        });
    }

    /** Show or hide the shaded triangles. */
    public void setFaces(boolean enabled) {
        this.faces = enabled;
        if (renderer != null) {
            renderer.setFaces(enabled);
            requestRedraw();
        }
    }

    /** Show or hide the triangle edges. */
    public void setEdges(boolean enabled) {
        this.edges = enabled;
        if (renderer != null) {
            renderer.setEdges(enabled);
            requestRedraw();
        }
    }

    /** Show or hide the vertices. */
    public void setVertices(boolean enabled) {
        this.vertices = enabled;
        if (renderer != null) {
            renderer.setVertices(enabled);
            requestRedraw();
        }
    }

    /** Colours geometry by its coordinates instead of shading it. */
    public void setCoordinateColors(boolean enabled) {
        this.coordinateColors = enabled;
        if (renderer != null) {
            renderer.setCoordinateColors(enabled);
            requestRedraw();
        }
    }

    /**
     * Choose between smooth and flat shading of the faces.
     *
     * <p>See {@link RendererHandle#setShadingMode(ShadingMode)} for what the two modes mean; the panel
     * only remembers the wish so a renderer created later — the first one, or one after a context loss
     * — starts out drawing the way the user asked.</p>
     */
    public void setShadingMode(ShadingMode mode) {
        this.shading = mode == null ? ShadingMode.defaultMode() : mode;
        if (renderer != null) {
            renderer.setShadingMode(this.shading);
            requestRedraw();
        }
    }

    /** How the faces are being shaded. */
    public ShadingMode shadingMode() {
        return shading;
    }

    /**
     * Show or hide the measuring grid on the ground under the part.
     *
     * <p>See {@link RendererHandle#setGroundGrid(boolean)} for what the grid is. Like the draw options
     * and the backdrop, the wish is remembered by the widget, so asking before the widget has been
     * shown, or before a scene swap, still takes effect.</p>
     */
    public void setGroundGrid(boolean enabled) {
        this.groundGrid = enabled;
        if (renderer != null) {
            renderer.setGroundGrid(enabled);
            requestRedraw();
        }
    }

    /** Whether the measuring grid on the ground is showing. */
    public boolean groundGrid() {
        return groundGrid;
    }

    /**
     * Whom to call when a key press changes the ground grid.
     *
     * <p>The {@code g} key flips the grid without going through a host, and a checkbox or menu item that
     * keeps showing the value from before the key lies about what is on screen. A host that only ever
     * calls {@link #setGroundGrid(boolean)} needs nothing here: it already knows what it asked for, and
     * echoing that call back would set up a wiring that re-enters itself.</p>
     *
     * @param listener receives the new state on the UI thread, {@code null} to stop listening
     */
    public void setGroundGridListener(Consumer<Boolean> listener) {
        groundGridWatcher = listener;
    }

    /**
     * Turn box select on or off.
     *
     * <p>While it is on, a left drag draws a rubber band and selects every visible part whose picture
     * falls inside it; the drag is no longer an orbit. A press that is not moved is still a click, so
     * switching box select on does not take clicking away. Holding Ctrl while releasing adds the parts
     * found to the group instead of replacing it.</p>
     *
     * <p>Off by default. The wish is remembered by the widget, so asking before the widget has been
     * shown, or before a scene swap, still takes effect. While it is on, the canvas shows a cross
     * instead of the arrow, so the mode is visible before the drag gives it away.</p>
     */
    public void setMarqueeSelecting(boolean enabled) {
        marqueeSelecting = enabled;
        if (!enabled && marqueeDrag) {
            marqueeDrag = false;
            if (renderer != null) {
                renderer.clearMarquee();
                requestRedraw();
            }
        }
        showMarqueeCursor(enabled);
    }

    /** Whether a left drag over empty picture draws a selection band. */
    public boolean marqueeSelecting() {
        return marqueeSelecting;
    }

    /**
     * Say how far up the structure a band reaches.
     *
     * <p>{@link MarqueeScope#LEAVES} (the default) reports only the parts that have no part carrying
     * geometry below them, which is what a band pointed at one part of an assembly means.
     * {@link MarqueeScope#GROUPS} also reports a group that has geometry of its own, and selecting such
     * a group highlights its whole subtree. {@link MarqueeScope#GROUPS_ONLY} reports neither the parts
     * nor the group entries: every part the band covers is answered with the group it sits in.</p>
     */
    public void setMarqueeScope(MarqueeScope scope) {
        marqueeScope = scope == null ? MarqueeScope.LEAVES : scope;
    }

    /** How far up the structure a band reaches. */
    public MarqueeScope marqueeScope() {
        return marqueeScope;
    }

    /**
     * Put the cross on the canvas while box select is armed, and take it off again.
     *
     * <p>The cursor is the only thing that tells a user a left drag will no longer rotate the camera,
     * so it has to follow the mode rather than the mouse. The stock cross is used because it is the
     * shape every tool of this kind uses and needs no artwork to maintain.</p>
     */
    private void showMarqueeCursor(boolean enabled) {
        if (isDisposed()) {
            return;
        }
        if (enabled) {
            if (marqueeCursor == null) {
                marqueeCursor = new Cursor(getDisplay(), SWT.CURSOR_CROSS);
            }
            setCursor(marqueeCursor);
        } else {
            setCursor(null);
            if (marqueeCursor != null) {
                marqueeCursor.dispose();
                marqueeCursor = null;
            }
        }
    }

    /**
     * Whom to call when a key press changes box select.
     *
     * <p>The {@code b} key flips it without going through a host, and a toolbar button that keeps
     * showing the value from before the key lies about what the mouse would do. A host that only ever
     * calls {@link #setMarqueeSelecting(boolean)} needs nothing here.</p>
     *
     * @param listener receives the new state on the UI thread, {@code null} to stop listening
     */
    public void setMarqueeListener(Consumer<Boolean> listener) {
        marqueeWatcher = listener;
    }

    /**
     * Say what each frame is cleared to, alpha included.
     *
     * <p>Components are in [0,1]; see
     * {@link RendererHandle#setBackgroundColor(float, float, float, float)} for what the alpha does.
     * The colour is remembered by the widget, so asking for it before the widget has been shown, or
     * before a scene swap, still takes effect.</p>
     */
    public void setBackgroundColor(float red, float green, float blue, float alpha) {
        this.background = new float[] {red, green, blue, alpha};
        this.backgroundGradient = null;
        if (renderer != null) {
            renderer.setBackgroundColor(red, green, blue, alpha);
            requestRedraw();
        }
    }

    /**
     * Say what the backdrop fades from at the bottom edge of the picture to at the top one.
     *
     * <p>Components are in [0,1]; see
     * {@link RendererHandle#setBackgroundGradient(float, float, float, float, float, float, float)}.
     * Like the flat colour, the request is remembered by the widget, so asking before the widget has
     * been shown, or before a scene swap, still takes effect - and asking for a flat colour afterwards
     * replaces it.</p>
     */
    public void setBackgroundGradient(float bottomRed, float bottomGreen, float bottomBlue,
            float topRed, float topGreen, float topBlue, float alpha) {
        this.backgroundGradient = new float[] {bottomRed, bottomGreen, bottomBlue,
                topRed, topGreen, topBlue, alpha};
        this.background = null;
        if (renderer != null) {
            renderer.setBackgroundGradient(bottomRed, bottomGreen, bottomBlue, topRed, topGreen,
                    topBlue, alpha);
            requestRedraw();
        }
    }

    /**
     * Says who owns the camera. {@link FramingMode#AUTO} reframes on every draw.
     *
     * <p>Remembered for the same reason the draw options are: a handle starts out framing itself, and
     * a host that takes the camera over before the first frame means to keep it.</p>
     */
    public void setFramingMode(FramingMode mode) {
        this.framing = java.util.Objects.requireNonNull(mode, "mode");
        if (renderer != null) {
            renderer.setFramingMode(mode);
            requestRedraw();
        }
    }

    /**
     * Say whether moving or resizing a part keeps the view exactly as it is.
     *
     * <p>The two ways to answer a placement gesture. Held, the part moves under a stationary view, which
     * is what placing a part against its neighbours needs; not held, the view follows the middle of the
     * scene, which keeps everything in frame while parts fly around it. See
     * {@link RendererHandle#cameraHoldsWhileManipulating()} for what happens to the camera either way.
     * Remembered by the widget, so asking before the widget has been shown, or before a scene swap,
     * still takes effect.</p>
     */
    public void setCameraHoldsWhileManipulating(boolean hold) {
        this.cameraHolds = hold;
        if (renderer != null) {
            renderer.setCameraHoldsWhileManipulating(hold);
        }
    }

    /**
     * Whether moving or resizing a part keeps the view exactly as it is, true unless a host said
     * otherwise.
     *
     * <p>Answered from the widget's own wish rather than from the handle, because a control that shows
     * the state has to read it before the first frame exists.</p>
     */
    public boolean cameraHoldsWhileManipulating() {
        return cameraHolds;
    }

    /**
     * Whom to call when the context menu changes the camera hold.
     *
     * <p>The menu flips the hold without going through a host, and a tick that keeps showing the value
     * from before the click lies about how the next drag will behave. A host that only ever calls
     * {@link #setCameraHoldsWhileManipulating(boolean)} needs nothing here: it already knows what it
     * asked for, and echoing that call back would set up a wiring that re-enters itself.</p>
     *
     * @param listener receives the new state on the UI thread, {@code null} to stop listening
     */
    public void setCameraHoldListener(Consumer<Boolean> listener) {
        cameraHoldWatcher = listener;
    }

    /**
     * Puts the camera where the host asked, and stops reframing it.
     *
     * <p>The pose is held until a renderer exists, and the renderer holds the distance until the first
     * frame has told it how big the scene is, so a camera chosen at startup lands where the host meant
     * it rather than being framed away.</p>
     *
     * @param pose       the camera
     * @param projection the projection, or {@code null} to leave it alone
     */
    public void setCamera(CameraPose pose, Projection projection) {
        this.camera = java.util.Objects.requireNonNull(pose, "pose");
        if (projection != null) {
            this.projection = projection;
        }
        if (renderer != null) {
            renderer.setCamera(pose, projection);
            requestRedraw();
        }
    }

    /**
     * Switches between perspective and orthographic without taking over the camera.
     *
     * <p>A host that flips projections wants the part to stay where it is, so this only says how the
     * scene is flattened. Pinning a pose here would be a trap: the pose the panel would have to invent
     * is read from a camera that may never have measured the scene, and a distance guessed that way
     * parks the eye inside the model with everything behind the far plane. A pose the host handed over
     * itself is different - it is a real pose, and it stays in force.</p>
     *
     * @param projection the projection to use
     */
    public void setProjection(Projection projection) {
        this.projection = java.util.Objects.requireNonNull(projection, "projection");
        if (renderer != null) {
            if (camera != null) {
                renderer.setCamera(camera, projection);
            } else {
                renderer.setProjection(projection);
            }
            requestRedraw();
        }
    }

    /**
     * The vertical field of view in degrees, whichever projection is in use, or the default when no
     * renderer exists yet to answer.
     *
     * <p>A parallel projection has no angle, so what comes back is the angle the current picture would
     * need from the current eye distance. That is what lets one angle field stay meaningful in both
     * projections.</p>
     */
    public float fieldOfViewDegrees() {
        return renderer != null ? renderer.fieldOfViewDegrees()
                : Projection.DEFAULT_FIELD_OF_VIEW_DEGREES;
    }

    /**
     * Flips between a perspective and a parallel view of the scene, keeping the part the same size on
     * screen.
     *
     * <p>Like {@link #setProjection(Projection)} this is not an act of ownership: the camera keeps its
     * framing. Unlike it, the new projection is sized from the old one rather than handed over, which is
     * what stops the part jumping in size at the moment of the switch.</p>
     */
    public void toggleProjection() {
        if (renderer != null) {
            renderer.toggleProjectionKeepingScale();
            projection = renderer.projection();
            requestRedraw();
            return;
        }
        projection = projection instanceof Projection.Orthographic
                ? new Projection.Perspective(Projection.DEFAULT_FIELD_OF_VIEW_DEGREES)
                : new Projection.Orthographic(Projection.DEFAULT_FIELD_OF_VIEW_DEGREES);
    }

    /**
     * Sets the vertical field of view, keeping the framed part the same size on screen.
     *
     * <p>Under a parallel projection the angle is translated into the visible height it implies, so the
     * same number means the same picture in either projection.</p>
     *
     * @throws IllegalArgumentException if outside {@link Projection#MINIMUM_FIELD_OF_VIEW_DEGREES} ..
     *     {@link Projection#MAXIMUM_FIELD_OF_VIEW_DEGREES}
     */
    public void setFieldOfViewDegrees(float degrees) {
        if (renderer != null) {
            renderer.setFieldOfViewDegrees(degrees);
            projection = renderer.projection();
            requestRedraw();
            return;
        }
        projection = projection instanceof Projection.Orthographic
                ? projection
                : new Projection.Perspective(degrees);
    }

    /** Frames the whole scene again, undoing every orbit and zoom. */
    public void resetView() {
        this.camera = null;
        this.framing = null;
        if (renderer != null) {
            renderer.resetView();
            requestRedraw();
        }
    }

    /**
     * Moves in until the geometry that is switched on fills the viewport, keeping the current
     * orientation.
     *
     * <p>Useful on its own, and doubly so as a diagnostic: a part that draws as a dot in the middle
     * of the widget is invisible at the default zoom and unmistakable after a fit.</p>
     *
     * <p>Despite the name, hidden parts are left out of the measurement. A user pressing "Fit all"
     * wants the part they are looking at made big, and an assembly normally carries hardware that was
     * switched off in the tree; framing that too leaves the visible part a thumbnail. {@link
     * io.github.tomusin.voyager.core.render.RendererHandle#fitAll()} still measures the whole loaded
     * scene for a host that wants that, and {@link #fitVisible()} is the same fit as this one.</p>
     *
     * <p>A frame is drawn first, because a fit is measured against the viewport of the frame last
     * drawn and that frame can be years old: a widget that has been laid out, split or resized since
     * its last paint would otherwise be fitted to a window that no longer exists, leaving the part
     * too small in a tall canvas or spilling out of a wide one. Drawing first costs one frame and
     * makes the answer true of the canvas as it is now.</p>
     */
    public void fitAll() {
        if (drawNow()) {
            // "Fit all" is what a user presses when the part is too small, and the part is whatever is
            // switched on. An assembly usually carries far more than is shown, so measuring the whole
            // loaded scene leaves a thumbnail in the middle of the canvas; the renderer's whole-scene
            // fit stays available for hosts that want that, but here it frames the visible geometry.
            renderer.fitVisible();
            requestRedraw();
        }
    }

    /**
     * Moves in until the selected node fills the viewport, keeping the current orientation.
     *
     * <p>With nothing selected this behaves like {@link #fitAll()}. The orbit stays where it was, so
     * the part grows in place rather than jumping to the middle of the widget.</p>
     *
     * <p>Like {@link #fitAll()}, this draws a frame first so the fit measures the canvas that is
     * actually on screen.</p>
     */
    public void fitSelection() {
        if (drawNow()) {
            renderer.fitSelection();
            requestRedraw();
        }
    }

    /**
     * Moves in until the selected node fills the viewport and points the camera at it.
     *
     * <p>{@link #fitSelection()} grows the part around the point the camera already orbits, which is
     * what a zoom gesture wants and what leaves a part off to one side of the widget. This carries the
     * orbit centre onto the part, so it is framed by its own size and lands in the middle. The
     * orientation is untouched. With nothing selected it behaves like {@link #fitAll()}.</p>
     *
     * <p>Like the other fits, this draws a frame first so the fit measures the canvas that is actually
     * on screen.</p>
     */
    public void flyTo() {
        if (drawNow()) {
            renderer.flyTo();
            requestRedraw();
        }
    }

    /**
     * Moves in until the geometry that is switched on fills the viewport, keeping the current
     * orientation.
     *
     * <p>An assembly usually carries more than is shown: hidden hardware, alternative hierarchies,
     * parts switched off in the tree. Framing all of that leaves the part the user is looking at as a
     * thumbnail in the middle of the widget, so this is the fit for a part that has been switched on by
     * itself, and it is what a host wants when it asks to see the part it just loaded. With nothing
     * switched on it behaves like {@link #fitAll()}.</p>
     *
     * <p>{@link #fitAll()} asks for this same fit, so the two only differ in name: one reads as a
     * toolbar button, the other as a host's "show me what I loaded".</p>
     *
     * <p>Like the other fits, this draws a frame first so the fit measures the canvas that is actually
     * on screen.</p>
     */
    public void fitVisible() {
        if (drawNow()) {
            renderer.fitVisible();
            requestRedraw();
        }
    }

    /**
     * Switches off every part that is not selected, keeping the assemblies the selection hangs from.
     *
     * <p>The scene does the work; this exists so a host and the widget's own context menu ask for the
     * same thing. With nothing selected it hides everything, which is the honest answer to "isolate the
     * selection" when there is no selection.</p>
     */
    public void hideAllOthers() {
        scene.hideAllExcept(scene.selection());
        requestRedraw();
    }

    /**
     * Spreads the selected parts apart, at full {@linkplain RenderScene#explosionFactor() explosion}.
     */
    public void explodeSelected() {
        scene.explodeSelected();
        requestRedraw();
    }

    /**
     * Spreads the selected parts apart <em>along with everything beneath them</em>.
     *
     * <p>A selection of one has no pair to measure a gap between, so the plain spread would move it
     * nowhere; naming the descendants gives the spread something to separate. This is "explode this
     * subassembly".</p>
     */
    public void explodeSelectedWithChildren() {
        scene.explodeSelectedWithChildren();
        requestRedraw();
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
        // A canvas that changes shape changes the picture it can hold, and while the widget owns the
        // camera the part is meant to keep filling it: a tall canvas needs a wider view than the wide
        // one the fit was measured against. So the camera follows the new shape instead of leaving the
        // part at the size the old canvas asked for. Once somebody else owns the camera — a pan, a
        // wheel zoom, a camera the host set — the picture is theirs and a resize only repaints it.
        if (renderer != null && renderer.framingMode() == FramingMode.AUTO) {
            fitVisible();
        }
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
        if (surfaceSamples != scene.sampleCount()) {
            // The scene asked for different edges than the surface was built with. The count is baked
            // into the driver's renderbuffers, so the buffers are rebuilt; the renderer keeps its
            // camera, draw options and measured scene because it still owns the same surface.
            surface.setRequestedSamples(scene.sampleCount());
            surfaceSamples = scene.sampleCount();
        }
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
        surfaceSamples = scene.sampleCount();
        surface = new CanvasSurface(context, surfaceSamples);
        renderer = factory.create(scene, surface);
        applyViewState();
        return true;
    }

    /**
     * The samples per pixel this widget is drawing with.
     *
     * <p>What the driver agreed to, not what the scene asked for: a machine without multisampling
     * answers 0 to a request for 8. A host that wants to promise smooth edges in its own UI reads this
     * rather than {@link RenderScene#sampleCount()}.</p>
     *
     * @return 0 when the widget has no context yet
     */
    public int sampleCount() {
        return surface != null ? surface.samples() : 0;
    }

    /**
     * Pushes everything the host configured on the view onto the renderer.
     *
     * <p>Called wherever a renderer appears: when the context is created, and when a scene swap
     * replaces the handle. Draw options, background, camera and framing are view state — they say how
     * the part is shown, not which part is shown — so they outlive both a late context and a file
     * change, and a host that configured its viewer before showing it gets what it asked for.</p>
     *
     * <p>The camera goes before the framing mode on purpose. Handing over a camera implies that the
     * host owns it, while {@link #setFramingMode(FramingMode)} is an explicit statement about who
     * owns it, so an explicit statement has to be the last word.</p>
     */
    private void applyViewState() {
        if (renderer == null) {
            return;
        }
        renderer.setFaces(faces);
        renderer.setEdges(edges);
        renderer.setVertices(vertices);
        renderer.setCoordinateColors(coordinateColors);
        renderer.setShadingMode(shading);
        renderer.setGroundGrid(groundGrid);
        renderer.setCameraHoldsWhileManipulating(cameraHolds);
        if (background != null) {
            renderer.setBackgroundColor(background[0], background[1], background[2], background[3]);
        } else if (backgroundGradient != null) {
            renderer.setBackgroundGradient(backgroundGradient[0], backgroundGradient[1],
                    backgroundGradient[2], backgroundGradient[3], backgroundGradient[4],
                    backgroundGradient[5], backgroundGradient[6]);
        }
        if (camera != null) {
            renderer.setCamera(camera, projection);
        } else if (projection != null) {
            renderer.setProjection(projection);
        }
        if (framing != null) {
            renderer.setFramingMode(framing);
        }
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
        consumeSpreadRelease = false;
        if (spread != null) {
            consumeSpreadRelease = true;
            finishSpread(event.button != BUTTON_ORBIT);
            return;
        }
        pressX = event.x;
        pressY = event.y;
        lastX = event.x;
        lastY = event.y;
        dragButton = event.button;
        dragModifiers = event.stateMask;
        dragHandle = grabHandle(event);
        if (event.button == BUTTON_MENU) {            // The menu opens on the press, as every native menu does, so it is already up while the
            // button is still down. Nothing else is armed: the right button pans on a drag, and a pan
            // that also opened a menu would be unreadable, so the menu takes the press only when the
            // cursor was not already over a gizmo handle.
            dragButton = 0;
            dragModifiers = 0;
            if (dragHandle == null) {
                contextMenu().setVisible(true);
            }
        } else if (event.button == BUTTON_ORBIT && marqueeSelecting && dragHandle == null
                && (event.stateMask & MOVE_MODIFIER) == 0) {
            // Box select is armed on the press rather than on the first move, so the band starts exactly
            // where the cursor landed. Whether the drag ends up being a band or a click is settled on
            // release by the same distance the orbit path uses, which keeps the two gestures honest
            // about the same movement.
            marqueeDrag = true;
        }
    }

    @Override
    public void mouseUp(MouseEvent event) {
        if (consumeSpreadRelease) {
            consumeSpreadRelease = false;
            return;
        }
        if (dragHandle != null) {
            renderer.endGizmoDrag();
            dragHandle = null;
            dragButton = 0;
            dragModifiers = 0;
            requestRedraw();
            return; // a handle drag is never also a click
        }
        dragButton = 0;
        dragModifiers = 0;
        if (renderer == null || event.button != BUTTON_ORBIT) {
            return; // only a left release can pick
        }
        if (marqueeDrag) {
            marqueeDrag = false;
            renderer.clearMarquee();
            if (Math.hypot(event.x - pressX, event.y - pressY) > CLICK_TOLERANCE_PX) {
                applyMarquee(event);
                requestRedraw();
                return; // a band is never also a click
            }
            // Barely any movement, so the press was a click after all and box select stays honest about
            // it: the part under the cursor is picked exactly as it would be with the mode off.
            requestRedraw();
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
        if (spread != null) {
            float pixels = event.x - spread.startX();
            float change = pixels / 50.0f * (1 + Math.abs(pixels) / 300.0f);
            spreadAmount = Math.max(0, spread.initial() + change);
            previewSpread();
            return;
        }
        if (dragButton == 0) {
            // No button held: the cursor is either over a handle or it is not, and the only thing worth
            // doing is lighting the handle up. Asking the renderer costs a hit test, so it is asked only
            // while the canvas can answer one, and the redraw only when the answer actually changed.
            updateGizmoHover(event);
            return;
        }
        if (renderer == null) {
            return;
        }
        float dx = (float) (event.x - lastX) * surfaceScaleX();
        float dy = (float) (event.y - lastY) * surfaceScaleY();
        if (marqueeDrag && dragHandle == null) {
            // The band is decoration, so it is handed to the renderer in device pixels and the camera is
            // left exactly where it was. Nothing is selected yet: the parts are only asked for once the
            // button is released, which is what lets a user drag the rectangle out and look at it.
            int[] from = toDevicePixels(pressX, pressY);
            int[] to = toDevicePixels(event.x, event.y);
            renderer.showMarquee(from[0], from[1], to[0], to[1], (event.stateMask & SWT.CONTROL) != 0);
            lastX = event.x;
            lastY = event.y;
            requestRedraw();
            return;
        }
        if (dragHandle != null) {
            renderer.dragGizmoBy(dragHandle, dx, dy);
        } else if (dragButton == BUTTON_PAN) {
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

    /**
     * Selects what the rubber band that was just released covers.
     *
     * <p>The renderer answers the question, because it is the one that knows where every part ended up
     * on the screen, and at the depth the host asked for — see {@link #setMarqueeScope(MarqueeScope)}.
     * Ctrl keeps what was already selected and adds the new parts to it, which is how a
     * user builds a group out of several bands; without it the band replaces the group, as a click does.</p>
     */
    private void applyMarquee(MouseEvent event) {
        int[] from = toDevicePixels(pressX, pressY);
        int[] to = toDevicePixels(event.x, event.y);
        List<RenderSceneNode> found = new ArrayList<>();
        for (RenderSceneNode node : renderer.nodesWithin(from[0], from[1], to[0], to[1], marqueeScope)) {
            if (node != null && !found.contains(node)) {
                found.add(node);
            }
        }
        if ((event.stateMask & SWT.CONTROL) != 0) {
            for (RenderSceneNode node : found) {
                scene.addToSelection(node);
            }
        } else {
            scene.setSelection(found);
        }
    }

    /**
     * Opens a drag of the gizmo handle under an SWT mouse position, or answers {@code null}.
     *
     * <p>A handle is only grabbable with the left button and only while no Alt is held: Alt is the
     * documented "move the part freely" modifier, and a handle that swallowed it would take away a
     * gesture that works in every mode. In select mode the scene draws no handles at all, so this
     * answers {@code null} and the view behaves exactly as it always did.</p>
     */
    private GizmoHandle grabHandle(MouseEvent event) {
        if (renderer == null || event.button != BUTTON_ORBIT
                || (event.stateMask & MOVE_MODIFIER) != 0) {
            return null;
        }
        int[] pixel = toDevicePixels(event.x, event.y);
        if (pixel[0] < 0) {
            return null;
        }
        return renderer.beginGizmoDragAt(pixel[0], pixel[1]);
    }

    /**
     * Lights up the gizmo handle under the cursor, or puts it back to rest.
     *
     * <p>The question is only worth asking once the widget has a renderer that has drawn a frame, and
     * the answer is only worth acting on when it differs from the last one: a cursor that travels along
     * an arrow crosses the same grip over and over, and a redraw per move would rebuild the gizmo for
     * nothing. A handle that is being dragged is deliberately left alone — the drag already owns it.</p>
     */
    private void updateGizmoHover(MouseEvent event) {
        if (renderer == null || dragHandle != null) {
            return;
        }
        int[] pixel = toDevicePixels(event.x, event.y);
        if (pixel[0] < 0) {
            return;
        }
        GizmoHandle over = renderer.gizmoHandleAt(pixel[0], pixel[1]);
        if (gleicherGriff(hoverHandle, over)) {
            return;
        }
        hoverHandle = over;
        renderer.setHoveredGizmoHandle(over);
        requestRedraw();
    }

    /**
     * Whether two answers name the same grip — the same handle of the same gizmo, wherever each is
     * sitting right now. {@code null} means no grip, so two nulls match and a null never matches a handle.
     */
    private static boolean gleicherGriff(GizmoHandle handle, GizmoHandle other) {
        if (handle == null || other == null) {
            return handle == other;
        }
        return handle.type() == other.type() && handle.axis() == other.axis()
                && handle.secondAxis() == other.secondAxis();
    }

    /**
     * Puts a lit handle back to rest when the cursor leaves the canvas.
     *
     * <p>SWT sends no further move events once the cursor is outside, so without this the last handle the
     * cursor touched would stay highlighted for as long as the view was looking at it. A drag that leaves
     * the canvas keeps its handle: the button is still down and the gesture is not over.</p>
     */
    private void onMouseExit(Event event) {
        if (renderer == null || dragButton != 0 || hoverHandle == null) {
            return;
        }
        hoverHandle = null;
        renderer.setHoveredGizmoHandle(null);
        requestRedraw();
    }

    @Override
    public void mouseScrolled(MouseEvent event) {
        if (renderer == null) {
            return;
        }
        float factor = 1.0f - event.count * ZOOM_PER_NOTCH;
        int[] at = toDevicePixels(event.x, event.y);
        if (at[0] < 0) {
            renderer.zoomBy(factor);
        } else {
            renderer.zoomAt(factor, at[0], at[1]);
        }
        requestRedraw();
    }

    // ------------------------------------------------------------- the context menu

    /**
     * The menu the right button opens over the canvas.
     *
     * <p>Five commands, in the order a person reaches for them: look at the whole thing, look at this
     * part, get everything else out of the way, and take the part apart two ways. They are the same
     * commands the controls strip and the keyboard offer, so the menu adds a way in rather than a new
     * behaviour — which is also why every item calls a public method on this panel instead of
     * duplicating the maths.</p>
     *
     * <p>The items are built once and their enabled state is settled each time the menu is about to
     * show. Rebuilding on every right click would be simpler to read and worse to use: the state of a
     * menu that was built at click time is a snapshot of a selection the user may have changed since,
     * and SWT would animate a menu whose items had already gone stale.</p>
     */
    Menu contextMenu() {
        if (contextMenu != null) {
            return contextMenu;
        }
        Menu menu = new Menu(this);
        MenuItem fitAllItem = new MenuItem(menu, SWT.NONE);
        fitAllItem.setText("Fit all");
        fitAllItem.addListener(SWT.Selection, event -> fitAll());

        flyToItem = new MenuItem(menu, SWT.NONE);
        flyToItem.setText("Fly to");
        flyToItem.addListener(SWT.Selection, event -> flyTo());

        hideOthersItem = new MenuItem(menu, SWT.NONE);
        hideOthersItem.setText("Hide all others");
        hideOthersItem.addListener(SWT.Selection, event -> hideAllOthers());

        new MenuItem(menu, SWT.SEPARATOR);

        explodeItem = new MenuItem(menu, SWT.NONE);
        explodeItem.setText("Explode selected");
        explodeItem.addListener(SWT.Selection, event -> explodeSelected());

        explodeWithChildrenItem = new MenuItem(menu, SWT.NONE);
        explodeWithChildrenItem.setText("Explode selected and children");
        explodeWithChildrenItem.addListener(SWT.Selection, event -> explodeSelectedWithChildren());

        new MenuItem(menu, SWT.SEPARATOR);

        // The grid is a property of the view, not of the selection, so it sits at the end of the menu
        // where nothing about the selection is being decided. It is a check item rather than a pair of
        // items because the state is visible on screen and a menu that shows it is self-explaining.
        groundGridItem = new MenuItem(menu, SWT.CHECK);
        groundGridItem.setText("Ground grid");
        groundGridItem.addListener(SWT.Selection, event -> {
            setGroundGrid(groundGridItem.getSelection());
            if (groundGridWatcher != null) {
                groundGridWatcher.accept(groundGrid);
            }
        });

        // The camera hold sits next to the grid because both say how the view behaves rather than what
        // is selected. It has no key: a single letter is worth spending on the grid, which users reach
        // for while placing parts, whereas the hold is a mode a user settles on once.
        cameraHoldItem = new MenuItem(menu, SWT.CHECK);
        cameraHoldItem.setText("Hold camera while manipulating");
        cameraHoldItem.addListener(SWT.Selection, event -> {
            setCameraHoldsWhileManipulating(cameraHoldItem.getSelection());
            if (cameraHoldWatcher != null) {
                cameraHoldWatcher.accept(cameraHolds);
            }
        });

        // Settled at Show rather than at build: the selection moves between right clicks, and an item
        // that is greyed out for a reason the user cannot see is worse than one that does nothing.
        menu.addListener(SWT.Show, event -> {
            boolean hasSelection = scene.selectionSize() > 0;
            flyToItem.setEnabled(hasSelection);
            hideOthersItem.setEnabled(hasSelection);
            explodeItem.setEnabled(scene.spreadSelection().size() >= 2);
            explodeWithChildrenItem.setEnabled(hasSelection);
            groundGridItem.setSelection(groundGrid);
            cameraHoldItem.setSelection(cameraHolds);
        });
        contextMenu = menu;
        return menu;
    }

    /**
     * The menu that has been built, or {@code null} while there is none.
     *
     * <p>{@link #contextMenu()} builds on demand, so without this there is no way to tell a menu that
     * appeared because the user pressed the right button from one that was created up front. Nothing
     * outside this package should want it.</p>
     */
    Menu createdContextMenu() {
        return contextMenu;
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

    void beginSpread() {
        List<RenderSceneNode> targets = scene.spreadSelection();
        if (targets.size() < 2 || dragButton != 0 || spread != null) {
            return;
        }
        setFocus();
        setCapture(true);
        int x = toControl(getDisplay().getCursorLocation()).x;
        boolean continuing = scene.explosionTargets().equals(targets);
        spreadAmount = continuing ? scene.explosionFactor() : 0;
        spreadAxis = continuing ? scene.explosionAxis() : null;
        spread = new SpreadGesture(x, targets, spreadAmount, scene.spreads(), continuing);
    }

    private void previewSpread() {
        var next = new ArrayList<>(spread.previous());
        var mode = spread.continuing() ? next.removeLast().mode() : RenderScene.SpreadMode.EQUAL_SPACING;
        if (spreadAmount > 0) {
            next.add(new RenderScene.Spread(spread.targets(), spreadAmount, spreadAxis, mode));
        }
        scene.setSpreads(next);
    }

    private void finishSpread(boolean cancel) {
        SpreadGesture gesture = spread;
        if (gesture == null) {
            return;
        }
        spread = null;
        setCapture(false);
        if (cancel) {
            scene.setSpreads(gesture.previous());
        }
    }

    private void onKeyDown(Event event) {
        if (spread != null) {
            event.doit = false;
            switch (Character.toLowerCase(event.character)) {
                case 'x', 'y', 'z' -> {
                    var axis = RenderScene.Axis.valueOf(String.valueOf(Character.toUpperCase(event.character)));
                    spreadAxis = spreadAxis == axis ? null : axis;
                    previewSpread();
                }
                case SWT.ESC -> finishSpread(true);
                case SWT.CR -> finishSpread(false);
                default -> { }
            }
            return;
        }
        if (event.character == 'e' && event.stateMask == 0) {
            beginSpread();
            return;
        }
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
            case 'E' -> {
                edges = !edges;
                renderer.setEdges(edges);
                requestRedraw();
            }
            case 'v' -> {
                vertices = !vertices;
                renderer.setVertices(vertices);
                requestRedraw();
            }
            case 'g' -> {
                // The grid is the widget's own state, so the key goes through the setter that keeps the
                // mirrored copy, and the one path that changes it behind a host's back reports it.
                setGroundGrid(!groundGrid);
                if (groundGridWatcher != null) {
                    groundGridWatcher.accept(groundGrid);
                }
            }
            case 'b' -> {
                // Box select is the widget's own state like the grid is, so the key goes through the
                // setter that keeps the mirrored copy and the one path that changes it behind a host's
                // back reports it to the toolbar.
                setMarqueeSelecting(!marqueeSelecting);
                if (marqueeWatcher != null) {
                    marqueeWatcher.accept(marqueeSelecting);
                }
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
        finishSpread(true);
        scene.removeListener(sceneChangeListener);
        if (marqueeCursor != null) {
            marqueeCursor.dispose();
            marqueeCursor = null;
        }
        if (contextMenu != null) {
            // SWT disposes only the menu installed with setMenu(). This one was built with
            // new Menu(this), which is how a popup over a canvas is made, so it is ours to free.
            contextMenu.dispose();
            contextMenu = null;
        }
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
