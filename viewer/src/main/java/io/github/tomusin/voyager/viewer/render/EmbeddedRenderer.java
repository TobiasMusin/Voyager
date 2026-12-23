package io.github.tomusin.voyager.viewer.render;

import java.util.List;

import io.github.tomusin.voyager.core.BoundingBox;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.render.CameraPose;
import io.github.tomusin.voyager.core.render.CaptureView;
import io.github.tomusin.voyager.core.render.FramingMode;
import io.github.tomusin.voyager.core.render.GraphicsSurface;
import io.github.tomusin.voyager.core.render.MarqueeScope;
import io.github.tomusin.voyager.core.render.OrbitPose;
import io.github.tomusin.voyager.core.render.Projection;
import io.github.tomusin.voyager.core.render.RenderCapture;
import io.github.tomusin.voyager.core.render.RendererHandle;
import io.github.tomusin.voyager.core.render.ShadingMode;
import io.github.tomusin.voyager.core.render.Viewport;
import io.github.tomusin.voyager.core.render.gizmo.GizmoHandle;
import io.github.tomusin.voyager.core.render.gizmo.GizmoLayout;

/**
 * The {@link RendererHandle} the viewer offers to an embedding application.
 *
 * <p>It holds the three pieces the standalone window holds - a {@link Renderer}, a {@link Camera} and
 * the {@link DrawOptions} - and rebuilds the {@link DrawList} from the scene on every frame, so a
 * host that toggles visibility or moves a node sees it on the next draw without telling the renderer
 * anything.</p>
 */
final class EmbeddedRenderer implements RendererHandle {

    private final RenderScene scene;
    private final Renderer renderer;
    private final GraphicsSurface surface;
    private final Camera camera = new Camera();

    private DrawOptions options = DrawOptions.DEFAULT;
    /** The list the last frame was drawn from, which is what a click has to be measured against. */
    private DrawList lastDraw;
    /** Reused by the move gestures so a drag allocates nothing. */
    private final org.joml.Vector3f moveScratch = new org.joml.Vector3f();
    /**
     * The scene axis the centre cube of a scale gizmo is stretching along, settled by the first move
     * of its drag and kept until that drag closes. Null while no such drag is being measured.
     */
    private RenderScene.Axis uniformAxis;
    /** How far the cursor has travelled since the cube was grabbed, in device pixels. */
    private float uniformPixelsX;
    private float uniformPixelsY;
    private float uniformPixelsZ;
    /**
     * The grip the open drag was grabbed by, or null while no gizmo drag is being measured.
     *
     * <p>A drag outlives the frame it started in: a widget redraws between mouse moves, and every frame
     * rebuilds the gizmo around the middle the selection has now, so the coordinates a handle was
     * grabbed at describe handles that are no longer on screen. What survives such a rebuild is which
     * grip was grabbed - its form and the axes it moves along - and that is what a drag is matched on.
     * See {@link #griffImAktuellenGizmo(GizmoHandle)}.</p>
     */
    private GizmoHandle grabbedHandle;
    /**
     * Whether a manipulation holds the view still, true until a host says otherwise.
     *
     * <p>Automatic framing looks at the middle of the scene, so the moment a part moves the eye is
     * dragged after it and the part slides out from under the cursor. A placement editor needs the
     * opposite: the part moves, the view does not. Holding is implemented by taking the pivot over -
     * {@link FramingMode#MANUAL} - which is what a pan and a set camera already do, so the hold outlives
     * the manipulation instead of lasting a single frame.</p>
     */
    private boolean cameraHolds = true;
    /**
     * The smallest factor a drag may ask for. A scale gesture that is pulled through the middle of the
     * selection would otherwise ask for zero or less, which the scene refuses outright.
     */
    private static final float MIN_FAKTOR = 0.01f;
    /**
     * The framebuffer a capture is drawn into, built the first time one is asked for and kept
     * afterwards: a host that captures a thumbnail every time the selection changes would otherwise
     * rebuild a few megabytes of driver objects per capture.
     */
    private OffscreenSurface captureSurface;
    /**
     * The fewest samples per pixel a capture is drawn with.
     *
     * <p>A capture is a picture that goes on paper, so it is anti-aliased whatever the window is set
     * to. Turning multisampling off in the window is a frame-rate decision, and a host that exports a
     * picture while the user has done that would otherwise get jagged edges in the export and
     * wonder why the PNG does not match the picture they were looking at.</p>
     *
     * <p>Eight rather than four: an offscreen framebuffer is paid for once per picture instead of once
     * per frame, so the count a window would have to ration is cheap here, and four is the count whose
     * error on a nearly horizontal edge is still visible after the picture has been scaled down onto
     * the page.</p>
     */
    private static final int MINDESTENS_CAPTURE_SAMPLES = 8;
    /**
     * The sample count {@link #captureSurface} was built with.
     *
     * <p>A surface decides its sample count when it is created, so a host that changes
     * {@link RenderScene#setSampleCount(int)} mid-session has to be given a new capture surface —
     * otherwise a thumbnail would keep the edges the scene had when the first one was taken.</p>
     */
    private int captureSamples = -1;
    /** The read-back buffer behind {@link #captureSurface}, likewise reused. */
    private RenderFrame captureFrame;
    /**
     * The camera a capture with a view of its own is drawn from.
     *
     * <p>A scratch camera rather than a save-and-restore of {@link #camera}: a host exporting the four
     * or eight views a drawing is built from would otherwise be rewriting the camera the user is
     * orbiting for the length of the export, and putting back values that a drag has since moved.
     * Nothing outside {@link #capture(int, int, CaptureView)} reads this camera, so the window's view
     * cannot be disturbed by a capture at all.</p>
     */
    private Camera captureCamera;
    private boolean closed;

    EmbeddedRenderer(RenderScene scene, GraphicsSurface surface) {
        this.scene = scene;
        this.surface = surface;
        this.renderer = new Renderer(Shaders.DEFAULT);
    }

    @Override
    public RenderScene scene() {
        return scene;
    }

    @Override
    public void draw() {
        if (closed) {
            throw new IllegalStateException("This renderer has been closed");
        }
        // A renderer draws into whatever the surface left current, and a capture between frames
        // leaves a framebuffer of its own current instead. Claiming the widget's target back here
        // means the order of the two never matters.
        surface.bind();
        lastDraw = DrawList.from(scene);
        updateGizmo();
        renderer.render(lastDraw, camera, options, surface);
    }

    /**
     * Asks the renderer for the handles the current selection and mode imply.
     *
     * <p>Derived here rather than handed in by the widget, so a host that only knows about
     * {@link RendererHandle} gets a gizmo it can drag without implementing any of it, and a host that
     * switches {@link RenderScene.InteractionMode} from its own toolbar sees the handles change on the
     * next frame without telling the renderer anything.</p>
     *
     * <p>The length comes from the surface's own size rather than from the frame just drawn: a widget
     * asks for its first frame before anything has been measured, and handles that only appear from the
     * second frame onwards would read as a gizmo that sometimes forgets to show up. {@link
     * Renderer#setGizmo} ignores an unchanged layout, so a frame with nothing selected and a frame with
     * the same selection rebuild nothing.</p>
     */
    private void updateGizmo() {
        int height = renderer.viewport().height() > 0 ? renderer.viewport().height() : surface.height();
        BoundingBox selection = scene.selectionBounds();
        float laenge = GizmoLayout.laengeFuer(camera.worldUnitsPerPixel(height), height);
        renderer.setGizmo(GizmoLayout.forSelection(selection, scene.interactionMode(), laenge));
    }

    @Override
    public void rotateBy(float dX, float dY) {
        camera.rotateBy(dX, dY);
    }

    @Override
    public void zoomBy(float factor) {
        camera.zoomBy(factor);
    }

    @Override
    public void zoomAt(float factor, float xPx, float yPx) {
        // Anchoring the zoom moves the point the camera looks at, so the caller now owns the pivot
        // exactly as a pan does. Left automatic, the next draw would pull the view back to the centre
        // of the scene and the anchor would be lost.
        camera.setFramingMode(FramingMode.MANUAL);
        renderer.zoomAt(camera, factor, xPx, yPx);
    }

    @Override
    public boolean hasMeasuredScene() {
        return camera.extent() > 0.0f;
    }

    @Override
    public Viewport viewport() {
        return renderer.viewport();
    }

    /**
     * How wide one pixel of the window was in scene units, in the frame last drawn to the window.
     *
     * <p>A drag is measured in pixels and applied in scene units, so a host comparing what it saw with
     * what a capture of a different size would see needs this number; it is also what a capture has to
     * put back afterwards, or the next click is measured against the thumbnail.</p>
     */
    public float worldUnitsPerPixel() {
        return renderer.worldUnitsPerPixel();
    }

    @Override
    public void panBy(float dxPixels, float dyPixels) {
        // A pan is an act of ownership of the pivot, exactly as setting a camera is: in automatic
        // framing the next draw would re-centre on the scene and the drag would vanish.
        camera.setFramingMode(FramingMode.MANUAL);
        renderer.pan(camera, dxPixels, dyPixels);
    }

    @Override
    public void moveSelectedBy(float dxPixels, float dyPixels) {
        if (scene.selectionSize() == 0) {
            return;
        }
        holdCamera();
        renderer.moveInPlane(camera, dxPixels, dyPixels, moveScratch);
        scene.moveSelected(moveScratch.x, moveScratch.y, moveScratch.z);
    }

    @Override
    public void moveSelectedTowardsViewer(float pixels) {
        if (scene.selectionSize() == 0) {
            return;
        }
        holdCamera();
        renderer.moveTowardsViewer(camera, pixels, moveScratch);
        scene.moveSelected(moveScratch.x, moveScratch.y, moveScratch.z);
    }

    /**
     * Takes the pivot over for the length of a manipulation, when the view is meant to hold still.
     *
     * <p>Automatic framing answers "look at the middle of the scene", and moving a part moves that
     * middle, so the next draw slides the eye after the part. Handing the pivot over stops that, and it
     * is the same handover a pan or a set camera makes - which is why a resize afterwards only repaints
     * the picture rather than refitting it.</p>
     */
    private void holdCamera() {
        if (cameraHolds) {
            camera.setFramingMode(FramingMode.MANUAL);
        }
    }

    @Override
    public boolean cameraHoldsWhileManipulating() {
        return cameraHolds;
    }

    @Override
    public void setCameraHoldsWhileManipulating(boolean hold) {
        this.cameraHolds = hold;
    }

    @Override
    public void resetView() {
        camera.reset();
    }

    @Override
    public void fitAll() {
        // The renderer knows the viewport the last frame went into, which is what decides the fit.
        frameScene();
        renderer.fitAll(camera);
    }

    @Override
    public void fitSelection() {
        frameScene();
        renderer.fitSelection(camera, scene.selectedNode());
    }

    /**
     * {@inheritDoc}
     *
     * <p>The pivot is carried to the selection here, which is what makes this differ from
     * {@link #fitSelection()}: the part is framed by its own size and lands in the middle of the
     * window. As with the other fits, the camera is told the scene's box first, so a scene that was
     * rescaled or turned since the last frame is fitted at its new size.</p>
     */
    @Override
    public void flyTo() {
        frameScene();
        renderer.flyTo(camera, scene.selectedNode());
    }

    @Override
    public void fitVisible() {
        // The camera is told the whole scene's size, because the depth range and the conversion between
        // a zoom and a distance are both measured in those units. What gets framed is only what is on
        // screen: a host that opens one part of an assembly and hides the rest asked to see that part,
        // and a fit that measured the hidden remainder too would keep the part it wanted a thumbnail.
        DrawList frame = DrawList.from(scene);
        camera.frame(frame.centerX(), frame.centerY(), frame.centerZ(), frame.extent(),
                frame.sizeX(), frame.sizeY(), frame.sizeZ());
        BoundingBox visible = scene.visibleGeometryBounds();
        if (!visible.isValid()) {
            renderer.fitAll(camera);
            return;
        }
        // Framing happens around the pivot, so the pivot has to be where the visible geometry is.
        // movePivotBy slides the eye with it, which keeps the user's zoom gesture intact.
        camera.movePivotBy(visible.centerX() - camera.pivotX(),
                visible.centerY() - camera.pivotY(),
                visible.centerZ() - camera.pivotZ());
        camera.fitBox(visible.centerX(), visible.centerY(), visible.centerZ(),
                visible.sizeX(), visible.sizeY(), visible.sizeZ(), renderer.viewportAspect());
    }

    /**
     * Lets the camera learn the scene's box before a fit measures against it.
     *
     * <p>A draw refreshes that box, but a host that rescales or turns the scene and fits straight away
     * has not drawn since. Fitting the box from the last frame then answers a question about a scene
     * that no longer exists: a millimetre file switched to metres grows a thousandfold around its
     * pivot, and the unchanged zoom leaves the eye inside the part with nothing but inner faces in
     * front of it.</p>
     *
     * <p>Only worth doing once there is a viewport, because a fit without one does nothing at all and
     * a host that wires its buttons before the first paint expects them to leave the camera alone.</p>
     */
    private void frameScene() {
        if (renderer.viewportAspect() <= 0.0f) {
            return;
        }
        DrawList frame = DrawList.from(scene);
        camera.frame(frame.centerX(), frame.centerY(), frame.centerZ(), frame.extent(),
                frame.sizeX(), frame.sizeY(), frame.sizeZ());
    }

    @Override
    public void setCamera(CameraPose pose, Projection projection) {
        // Setting a camera is an act of ownership: without this the next draw would reframe and the
        // pose would be gone before it ever reached the screen.
        camera.setFramingMode(FramingMode.MANUAL);
        camera.setProjection(projection);
        camera.setPose(pose);
    }

    @Override
    public OrbitPose orbitPose() {
        return camera.orbitPose();
    }

    @Override
    public CameraPose cameraPose() {
        return camera.pose();
    }

    @Override
    public Projection projection() {
        return camera.projection();
    }

    /** The angle the current picture implies, in degrees, under either projection. */
    @Override
    public float fieldOfViewDegrees() {
        return camera.fieldOfViewDegrees();
    }

    @Override
    public void setProjection(Projection projection) {
        // Deliberately not setCamera: switching how the scene is flattened is not an act of ownership,
        // and there is no distance here to pin. The camera keeps whatever framing it had.
        camera.setProjection(java.util.Objects.requireNonNull(projection, "projection"));
    }

    @Override
    public void toggleProjectionKeepingScale() {
        if (camera.projection() instanceof Projection.Orthographic) {
            camera.usePerspectiveKeepingScale();
        } else {
            camera.useOrthographicKeepingScale();
        }
    }

    /** Sets the angle, moving the eye so that the framed part keeps the size it had. */
    @Override
    public void setFieldOfViewDegrees(float degrees) {
        camera.setFieldOfViewDegrees(degrees);
    }

    @Override
    public FramingMode framingMode() {
        return camera.framingMode();
    }

    @Override
    public void setFramingMode(FramingMode mode) {
        camera.setFramingMode(mode);
    }

    @Override
    public void setFaces(boolean enabled) {
        options = options.withFaces(enabled);
    }

    @Override
    public void setEdges(boolean enabled) {
        options = options.withEdges(enabled);
    }

    @Override
    public void setVertices(boolean enabled) {
        options = options.withVertices(enabled);
    }

    @Override
    public void setCoordinateColors(boolean enabled) {
        options = options.withCoordinateColor(enabled);
    }

    @Override
    public ShadingMode shadingMode() {
        return options.shading();
    }

    @Override
    public void setShadingMode(ShadingMode mode) {
        options = options.withShading(mode);
    }

    /**
     * Show or hide the measuring grid on the ground under the part.
     *
     * <p>The grid lives in {@link Renderer}, which builds it from the bounds of the {@link DrawList} it
     * is about to draw; this only has to pass the wish along. It is not part of {@link #options}: the
     * grid is a property of the view, and a host switching it on must not change what the same
     * {@code DrawOptions} mean anywhere else.</p>
     */
    @Override
    public void setGroundGrid(boolean enabled) {
        renderer.setGroundGrid(enabled);
    }

    @Override
    public boolean groundGrid() {
        return renderer.groundGrid();
    }

    @Override
    public void setBackgroundColor(float red, float green, float blue, float alpha) {
        renderer.setBackgroundColor(red, green, blue, alpha);
    }

    @Override
    public void setBackgroundGradient(float bottomRed, float bottomGreen, float bottomBlue,
            float topRed, float topGreen, float topBlue, float alpha) {
        renderer.setBackgroundGradient(bottomRed, bottomGreen, bottomBlue, topRed, topGreen, topBlue, alpha);
    }

    @Override
    public RenderSceneNode pickAt(int x, int y) {
        // The camera the renderer framed during the last draw, which is the pose those pixels came from.
        return lastDraw == null ? null : renderer.pickAt(lastDraw, camera, x, y);
    }

    /**
     * The nodes a rubber band covers, measured against the frame last drawn.
     *
     * <p>Drawn nodes only: {@link DrawList#from} leaves hidden geometry out of the entries, so a band
     * never selects what the user cannot see, which is the whole point of drawing the band. The scope
     * decides whether a group that carries geometry of its own counts as an answer.</p>
     */
    @Override
    public List<RenderSceneNode> nodesWithin(int x0, int y0, int x1, int y1, MarqueeScope scope) {
        Viewport viewport = renderer.viewport();
        return MarqueeSelection.nodesWithin(lastDraw, camera, viewport.width(), viewport.height(),
                x0, y0, x1, y1, scope);
    }

    @Override
    public void showMarquee(int x0, int y0, int x1, int y1, boolean additive) {
        renderer.setMarquee(x0, y0, x1, y1, additive);
    }

    @Override
    public void clearMarquee() {
        renderer.clearMarquee();
    }

    /**
     * The handle under a pixel, with a fresh uniform-scale grab prepared if that pixel holds one.
     *
     * <p>The extra bookkeeping is only for the centre cube of a scale gizmo, which has no axis of its
     * own: the direction it stretches in is decided by the way the cursor is pulled away from it, and
     * that direction has to stay put for the whole drag. Deciding it here, at the moment the cursor
     * lands on the handle, is what makes the handle draggable out and back without the part ending up
     * at a size it never had.</p>
     */
    @Override
    public GizmoHandle gizmoHandleAt(int x, int y) {
        return renderer.gizmoHandleAt(x, y);
    }

    /**
     * Lights up the handle the cursor is over.
     *
     * <p>Nothing is drawn here: the next {@link #draw()} paints the gizmo with the hovered grip brighter
     * than the others. A capture is unaffected either way, because a capture draws no handles at all.</p>
     */
    @Override
    public void setHoveredGizmoHandle(GizmoHandle handle) {
        renderer.setGizmoHover(handle);
    }

    /**
     * Opens a drag of whatever handle sits under a pixel.
     *
     * <p>The scene's drag session and this renderer's memory of the grip have to open together: the
     * amounts a drag writes are absolute, measured from the pose and the sizes the selection had at the
     * moment of the grab, so a session opened at another moment would measure the same pull against
     * other sizes. The grip is remembered here because the handle itself cannot be - see {@link
     * #dragGizmoBy(GizmoHandle, float, float)}.</p>
     *
     * @return false when no handle is drawn there, or when nothing is selected to drag
     */
    @Override
    public GizmoHandle beginGizmoDragAt(int x, int y) {
        GizmoHandle handle = renderer.gizmoHandleAt(x, y);
        if (handle == null || !scene.beginDrag()) {
            return null;
        }
        holdCamera();
        grabbedHandle = handle;
        resetUniformGrab();
        return handle;
    }

    @Override
    public void endGizmoDrag() {
        grabbedHandle = null;
        resetUniformGrab();
        scene.endDrag();
    }

    /**
     * Carries the selection through one step of the drag opened by {@link #beginGizmoDragAt(int, int)}.
     *
     * <p>{@code handle} says which grip is being dragged; the coordinates it carries are ignored,
     * because a drag outlives the frame it began in. Every frame re-derives the gizmo from where the
     * selection now sits, so the handle grabbed at the button press is equal to no handle on screen
     * once the first redraw has moved the part, and matching it by value would freeze the drag after
     * its first step. The grip is looked up again in the gizmo currently drawn instead, which also means
     * a handle that has genuinely gone away - the mode changed, the selection did - stops the drag
     * instead of moving the part along a handle the user can no longer see.</p>
     */
    @Override
    public void dragGizmoBy(GizmoHandle handle, float dxPixels, float dyPixels) {
        if (handle == null) {
            return;
        }
        GizmoHandle grip = grabbedHandle != null && sameGrip(grabbedHandle, handle)
                ? grabbedHandle
                : griffImAktuellenGizmo(handle);
        if (grip == null) {
            return; // no such handle is drawn, so there is nothing to drag
        }
        int height = renderer.viewport().height();
        if (height <= 0) {
            return; // nothing drawn, so a pixel is worth nothing
        }
        camera.planeOffsetBy(dxPixels, dyPixels, height, moveScratch);
        switch (grip.type()) {
            case MOVE_AXIS -> moveAlong(grip.axis(), moveScratch);
            case MOVE_PLANE -> {
                moveAlong(grip.planeFirstAxis(), moveScratch);
                moveAlong(grip.planeSecondAxis(), moveScratch);
            }
            case SCALE_AXIS -> stretchAlong(grip.axis(), moveScratch);
            case SCALE_UNIFORM -> stretchUniform(moveScratch);
        }
    }

    /** The handle of the gizmo now drawn that is the same grip as {@code handle}, or null. */
    private GizmoHandle griffImAktuellenGizmo(GizmoHandle handle) {
        GizmoLayout layout = renderer.gizmo();
        if (layout == null) {
            return null;
        }
        for (GizmoHandle each : layout.handles()) {
            if (sameGrip(each, handle)) {
                grabbedHandle = each;
                return each;
            }
        }
        return null;
    }

    /** Whether two handles describe the same grip, ignoring where they happen to sit. */
    private static boolean sameGrip(GizmoHandle a, GizmoHandle b) {
        return a.type() == b.type() && a.axis() == b.axis() && a.secondAxis() == b.secondAxis();
    }

    /** Forgets the travel and direction of a uniform-scale grab. */
    private void resetUniformGrab() {
        uniformAxis = null;
        uniformPixelsX = 0.0f;
        uniformPixelsY = 0.0f;
        uniformPixelsZ = 0.0f;
    }

    /** Adds the part of {@code offset} that lies along {@code axis} to the open drag's shift. */
    private void moveAlong(RenderScene.Axis axis, org.joml.Vector3f offset) {
        if (axis == null) {
            return;
        }
        float units = offset.dot(axis.x(), axis.y(), axis.z());
        if (units == 0.0f) {
            return;
        }
        scene.translateSelectedTo(axis, scene.translateAmount(axis) + units);
    }

    /**
     * Turns the part of {@code offset} along {@code axis} into a factor and adds it to the open drag.
     *
     * <p>The divisor is the size the selection had when the drag opened, which {@link
     * RenderScene#dragSize(RenderScene.Axis)} keeps, so the same pull always means the same growth:
     * measured against the current size instead, the handle would accelerate as the part grew.</p>
     */
    private void stretchAlong(RenderScene.Axis axis, org.joml.Vector3f offset) {
        if (axis == null) {
            return;
        }
        float hebel = scaleLever(axis);
        if (hebel <= 0.0f) {
            return;
        }
        float units = offset.dot(axis.x(), axis.y(), axis.z());
        if (units == 0.0f) {
            return;
        }
        scene.scaleSelectedTo(axis, begrenzeFaktor(scene.scaleFactor(axis) + units / hebel));
    }

    /**
     * Stretches every axis of the open drag by the same factor, pulled along whichever scene axis the
     * cursor first moved along.
     *
     * <p>The cube sits at the middle of the selection, so unlike an axis handle it carries no direction
     * of its own. The first move of the drag settles that direction for the rest of it; the amount is
     * then measured from the whole travel since the grab rather than from the last step, which is what
     * puts the part back at its old size when the cursor is pulled back.</p>
     */
    private void stretchUniform(org.joml.Vector3f step) {
        uniformPixelsX += step.x;
        uniformPixelsY += step.y;
        uniformPixelsZ += step.z;
        if (uniformAxis == null) {
            uniformAxis = dominantAxis(uniformPixelsX, uniformPixelsY, uniformPixelsZ);
            if (uniformAxis == null) {
                return;
            }
        }
        RenderScene.Axis axis = uniformAxis;
        float hebel = scaleLever(axis);
        if (hebel <= 0.0f) {
            return;
        }
        float units = uniformPixelsX * axis.x() + uniformPixelsY * axis.y() + uniformPixelsZ * axis.z();
        if (units == 0.0f) {
            return;
        }
        float factor = scene.scaleFactor(axis) + units / hebel;
        for (RenderScene.Axis each : RenderScene.Axis.values()) {
            scene.scaleSelectedTo(each, begrenzeFaktor(factor));
        }
    }

    /**
     * Keeps a dragged scale factor positive.
     *
     * <p>A handle dragged through the middle of the selection asks for a negative factor - the part
     * would have to turn inside out - and {@link RenderScene#scaleSelectedTo(RenderScene.Axis, float)}
     * rightly refuses that. Refusing here instead would throw out of a mouse-move handler, so the
     * gesture stops at a sliver instead: the part squashes to {@value #MIN_FAKTOR} of its size and stays
     * there until the cursor comes back.</p>
     */
    private static float begrenzeFaktor(float factor) {
        return Math.max(factor, MIN_FAKTOR);
    }

    /**
     * The size a scale handle is pulled against along {@code axis}.
     *
     * <p>A part that is flat along that axis has no size to divide by, which would make the handle
     * infinitely sensitive; the widest axis of the selection is used instead, so a sheet can still be
     * stretched along its own thickness.</p>
     */
    private float scaleLever(RenderScene.Axis axis) {
        float hebel = scene.dragSize(axis);
        if (hebel > 0.0f) {
            return hebel;
        }
        float breiteste = 0.0f;
        for (RenderScene.Axis each : RenderScene.Axis.values()) {
            breiteste = Math.max(breiteste, scene.dragSize(each));
        }
        if (breiteste > 0.0f) {
            return breiteste;
        }
        GizmoLayout layout = renderer.gizmo();
        return layout == null ? 0.0f : layout.laenge();
    }

    /** The scene axis closest to the direction {@code (x,y,z)} points in, or null for no direction. */
    private static RenderScene.Axis dominantAxis(float x, float y, float z) {
        RenderScene.Axis best = null;
        float groesster = 0.0f;
        for (RenderScene.Axis axis : RenderScene.Axis.values()) {
            float anteil = Math.abs(x * axis.x() + y * axis.y() + z * axis.z());
            if (anteil > groesster) {
                groesster = anteil;
                best = axis;
            }
        }
        return best;
    }

    @Override
    public RenderCapture capture(int width, int height) {
        return capture(width, height, null);
    }

    @Override
    public RenderCapture capture(int width, int height, CaptureView view) {
        if (closed) {
            throw new IllegalStateException("This renderer has been closed");
        }
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("A capture needs a positive size, not " + width + "x"
                    + height);
        }
        int wantedSamples = captureSampleCount();
        if (captureSurface == null) {
            captureSamples = wantedSamples;
            captureSurface = new OffscreenSurface(captureSamples);
            captureFrame = new RenderFrame();
        } else if (captureSamples != wantedSamples) {
            // The count is fixed when the surface is built, so a scene that changed its mind needs a
            // new surface. The read-back buffer is size-independent and stays.
            captureSurface.close();
            captureSamples = wantedSamples;
            captureSurface = new OffscreenSurface(captureSamples);
        }
        // What the window last showed, so a capture of a scene the host has since changed agrees with
        // the picture the user is looking at. Before the first frame there is nothing drawn, and
        // building the list here is what a host that captures without ever showing a window needs.
        DrawList draw = lastDraw == null ? DrawList.from(scene) : lastDraw;
        // A capture is a picture of the part, not of the tools lying on top of it: a thumbnail for a
        // report or a PNG for an export must not carry the handles of whatever mode the user happens to
        // be in. The layout is put back afterwards, so the window keeps its gizmo.
        GizmoLayout handles = renderer.gizmo();
        renderer.setGizmo(null);
        // The floor is a reading aid for the window too. A thumbnail or a printed picture is a picture of
        // the part, and the grid's axis ribbons read as stray red lines once the picture is on paper.
        boolean floor = renderer.groundGrid();
        renderer.setGroundGrid(false);
        // A rubber band caught mid-drag is a gesture in progress, not part of the part.
        float[] marquee = renderer.marqueeVertices();
        renderer.clearMarquee();
        // What the window's frame was measured at, recorded before the capture overwrites it: the
        // numbers describe the pixels the widget is holding, and they have to survive a capture of a
        // different size, or the next click is measured against the thumbnail instead.
        int windowWidth = renderer.viewport().width();
        int windowHeight = renderer.viewport().height();
        float pixelsPerWorldUnit = renderer.worldUnitsPerPixel();
        captureSurface.resize(width, height);
        // resize() keeps an existing framebuffer of the same size, and with it its binding, which the
        // frame drawn afterwards will have moved on from.
        captureSurface.bind();
        renderer.render(draw, view == null ? camera : captureCameraFor(view, draw, width, height),
                options, captureSurface);
        captureSurface.readInto(captureFrame);
        renderer.setGizmo(handles);
        renderer.setGroundGrid(floor);
        renderer.setMarqueeVertices(marquee);
        int[] argb = captureFrame.argb();
        // The capture left its own framebuffer current and its own viewport issued, and the renderer
        // now has the capture's size on record. Claiming the window back and putting the numbers back
        // is all the window needs: its framebuffer still holds the frame it was showing, and the
        // camera was never touched. Drawing a fresh window frame here would cost a whole frame per
        // capture, which is most of the time a run of captures takes.
        renderer.restoreWindow(surface, windowWidth, windowHeight, pixelsPerWorldUnit);
        return new RenderCapture(width, height, argb);
    }

    /**
     * The samples per pixel a capture surface should be built with.
     *
     * <p>The scene's own count, but never below {@link #MINDESTENS_CAPTURE_SAMPLES}. The window's count
     * is a frame-rate trade the user makes for the picture they are orbiting; a PNG exported for a
     * document is looked at on paper at a size nobody chose, and the one place jagged edges are noticed
     * is there. A scene asking for 8 still gets 8.</p>
     */
    private int captureSampleCount() {
        return Math.max(scene.sampleCount(), MINDESTENS_CAPTURE_SAMPLES);
    }

    /**
     * The camera one captured frame is drawn from, set to the view the caller asked for.
     *
     * <p>A camera of its own rather than a save-and-restore of the window's: a host exporting the
     * front, left and isometric views of a part would otherwise spend the whole export rewriting the
     * camera the user is orbiting, and would put back values that the drags of the last few seconds
     * never produced.</p>
     *
     * <p>The scene's size is learned before the pose is applied, because {@link Camera#setPose} turns a
     * distance in scene units into the zoom a camera stores by dividing by the extent it knows; a
     * camera that has never measured a scene divides by one instead, which would put the eye a scene's
     * width away rather than at the distance the host asked for.</p>
     *
     * <p>{@link FramingMode#AUTO} hands the distance back to the renderer, which is what a thumbnail
     * wants: the pose supplies where the eye looks from, and the frame is fitted to the size being
     * captured rather than to the window's aspect, so a square capture of a part seen in a wide window
     * is not letterboxed. {@link FramingMode#MANUAL} draws from the pose exactly as given, which is
     * what a saved camera means.</p>
     */
    private Camera captureCameraFor(CaptureView view, DrawList draw, int width, int height) {
        if (captureCamera == null) {
            captureCamera = new Camera();
        }
        captureCamera.setFramingMode(view.framing());
        captureCamera.setProjection(view.projection());
        captureCamera.frame(draw.centerX(), draw.centerY(), draw.centerZ(), draw.extent(),
                draw.sizeX(), draw.sizeY(), draw.sizeZ());
        captureCamera.setPose(view.pose());
        if (view.framing() == FramingMode.AUTO) {
            captureCamera.fitAll((float) width / height);
        }
        return captureCamera;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (captureSurface != null) {
            captureSurface.close();
            captureSurface = null;
        }
        if (captureFrame != null) {
            captureFrame.close();
            captureFrame = null;
        }
        renderer.close();
    }
}
