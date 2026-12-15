package io.github.tomusin.voyager.core.render;

import io.github.tomusin.voyager.core.hub.RenderScene;

/**
 * Opens a renderer onto a surface the application already owns.
 *
 * <p>Discovered with {@link java.util.ServiceLoader}, exactly like
 * {@link io.github.tomusin.voyager.core.RendererService}. The difference is who owns the window:
 * {@code RendererService} opens a window of its own and blocks, which is what a command-line tool
 * wants; a factory draws into a widget the caller built, which is what an embedded view wants.</p>
 *
 * <p>Core declares this seam and implements nothing behind it, so Core stays free of any rendering
 * dependency. An application that has no renderer on its classpath simply finds no factory.</p>
 */
public interface RendererFactory {

    /**
     * Binds a renderer to one scene and one surface.
     *
     * <p>The returned handle reaches the driver lazily, on its first frame, so it is safe to create
     * one before the widget has a context. The scene and the surface must outlive the handle.</p>
     *
     * @throws IllegalStateException if the surface cannot support a renderer
     */
    RendererHandle create(RenderScene scene, GraphicsSurface surface);
}
