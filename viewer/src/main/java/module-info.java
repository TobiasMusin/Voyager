/**
 * Voyager Viewer: interactive OpenGL window for the JT scene graph.
 *
 * <p>Contributes itself to any application that asks Core for a
 * {@link io.github.tomusin.voyager.core.RendererService} and happens to have this
 * module on the module path or classpath.
 */
module io.github.tomusin.voyager.viewer {
    exports io.github.tomusin.voyager.viewer;
    exports io.github.tomusin.voyager.viewer.render;

    requires io.github.tomusin.voyager.core;
    requires java.desktop;
    requires org.lwjgl;
    requires org.lwjgl.glfw;
    requires org.lwjgl.opengl;
    requires org.joml;

    provides io.github.tomusin.voyager.core.RendererService
            with io.github.tomusin.voyager.viewer.ViewerRendererService;
    provides io.github.tomusin.voyager.core.render.RendererFactory
            with io.github.tomusin.voyager.viewer.render.ViewerRendererFactory;
}
