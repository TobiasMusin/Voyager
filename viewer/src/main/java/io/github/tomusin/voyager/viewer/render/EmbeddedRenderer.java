package io.github.tomusin.voyager.viewer.render;

import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.render.CameraPose;
import io.github.tomusin.voyager.core.render.FramingMode;
import io.github.tomusin.voyager.core.render.GraphicsSurface;
import io.github.tomusin.voyager.core.render.OrbitPose;
import io.github.tomusin.voyager.core.render.Projection;
import io.github.tomusin.voyager.core.render.RendererHandle;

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
        renderer.fitAll(camera);
    }

    @Override
    public void fitSelection() {
        renderer.fitSelection(camera, scene.selectedNode());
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
    public RenderSceneNode pickAt(int x, int y) {
        // The camera the renderer framed during the last draw, which is the pose those pixels came from.
        return lastDraw == null ? null : renderer.pickAt(lastDraw, camera, x, y);
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        renderer.close();
    }
}
