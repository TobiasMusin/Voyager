package io.github.tomusin.voyager.viewer.render;

import io.github.tomusin.voyager.core.BoundingBox;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.render.CameraPose;
import io.github.tomusin.voyager.core.render.FramingMode;
import io.github.tomusin.voyager.core.render.GraphicsSurface;
import io.github.tomusin.voyager.core.render.OrbitPose;
import io.github.tomusin.voyager.core.render.Projection;
import io.github.tomusin.voyager.core.render.RenderCapture;
import io.github.tomusin.voyager.core.render.RendererHandle;
import io.github.tomusin.voyager.core.render.Viewport;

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
     * The framebuffer a capture is drawn into, built the first time one is asked for and kept
     * afterwards: a host that captures a thumbnail every time the selection changes would otherwise
     * rebuild a few megabytes of driver objects per capture.
     */
    private OffscreenSurface captureSurface;
    /** The read-back buffer behind {@link #captureSurface}, likewise reused. */
    private RenderFrame captureFrame;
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
        renderer.render(lastDraw, camera, options, surface);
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
        renderer.moveInPlane(camera, dxPixels, dyPixels, moveScratch);
        scene.moveSelected(moveScratch.x, moveScratch.y, moveScratch.z);
    }

    @Override
    public void moveSelectedTowardsViewer(float pixels) {
        if (scene.selectionSize() == 0) {
            return;
        }
        renderer.moveTowardsViewer(camera, pixels, moveScratch);
        scene.moveSelected(moveScratch.x, moveScratch.y, moveScratch.z);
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

    @Override
    public void setProjection(Projection projection) {
        // Deliberately not setCamera: switching how the scene is flattened is not an act of ownership,
        // and there is no distance here to pin. The camera keeps whatever framing it had.
        camera.setProjection(java.util.Objects.requireNonNull(projection, "projection"));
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

    @Override
    public RenderCapture capture(int width, int height) {
        if (closed) {
            throw new IllegalStateException("This renderer has been closed");
        }
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("A capture needs a positive size, not " + width + "x"
                    + height);
        }
        if (captureSurface == null) {
            captureSurface = new OffscreenSurface();
            captureFrame = new RenderFrame();
        }
        // What the window last showed, so a capture of a scene the host has since changed agrees with
        // the picture the user is looking at. Before the first frame there is nothing drawn, and
        // building the list here is what a host that captures without ever showing a window needs.
        DrawList draw = lastDraw == null ? DrawList.from(scene) : lastDraw;
        captureSurface.resize(width, height);
        // resize() keeps an existing framebuffer of the same size, and with it its binding, which the
        // frame drawn afterwards will have moved on from.
        captureSurface.bind();
        renderer.render(draw, camera, options, captureSurface);
        captureSurface.readInto(captureFrame);
        int[] argb = captureFrame.argb();
        // The capture overwrote the viewport the renderer measures picks, pans and fits against, and
        // drew over whatever the widget's framebuffer held. Another window frame puts both back; the
        // camera is untouched by it, because framing has already learned the scene's size.
        draw();
        return new RenderCapture(width, height, argb);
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
