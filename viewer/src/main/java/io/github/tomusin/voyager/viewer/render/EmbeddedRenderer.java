package io.github.tomusin.voyager.viewer.render;

import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.render.GraphicsSurface;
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
        renderer.render(DrawList.from(scene), camera, options, surface);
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
    public void resetView() {
        camera.reset();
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
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        renderer.close();
    }
}
