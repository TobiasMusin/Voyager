package io.github.tomusin.voyager.viewer.render;

import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.render.GraphicsSurface;
import io.github.tomusin.voyager.core.render.RendererFactory;
import io.github.tomusin.voyager.core.render.RendererHandle;

/**
 * Contributes the viewer's renderer to an application that asks Core for a
 * {@link RendererFactory} and has this module on its path.
 *
 * <p>Nothing here touches a toolkit: the caller supplies the {@link GraphicsSurface}, so the same
 * renderer serves the standalone GLFW window and an embedded widget alike.</p>
 */
public final class ViewerRendererFactory implements RendererFactory {

    public ViewerRendererFactory() {
        // required no-argument constructor for ServiceLoader
    }

    @Override
    public RendererHandle create(RenderScene scene, GraphicsSurface surface) {
        return new EmbeddedRenderer(scene, surface);
    }
}
