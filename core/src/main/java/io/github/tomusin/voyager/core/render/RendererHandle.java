package io.github.tomusin.voyager.core.render;

import io.github.tomusin.voyager.core.hub.RenderScene;

/**
 * One renderer, driven by the application that owns it.
 *
 * <p>The counterpart of {@link io.github.tomusin.voyager.core.RendererService}, which opens a window
 * and blocks. A handle never opens anything and never blocks: the application decides when a frame
 * is due, and this object draws one frame into the surface it was created with.</p>
 *
 * <h2>Threading</h2>
 *
 * <p>Every method must be called on the surface's UI thread, which is also the thread that owns the
 * OpenGL context. Nothing here starts a thread, so an embedding host can drive frames from its own
 * timer, paint event or animation loop while keeping the single-thread rule that lets the scene be
 * mutated between draws without racing the GPU.</p>
 *
 * <h2>Lifecycle</h2>
 *
 * <ol>
 *   <li>Obtain one from {@link RendererFactory}. Nothing reaches the driver yet.</li>
 *   <li>Call {@link #draw()} once per frame. The shader program is compiled on the first call, when
 *       a context is known to be current.</li>
 *   <li>Call {@link #close()} before the surface's context is destroyed, on the surface's thread.</li>
 * </ol>
 */
public interface RendererHandle extends AutoCloseable {

    /** The scene being drawn. The application mutates it freely; the next {@link #draw()} sees it. */
    RenderScene scene();

    /** Draw one frame into the surface and present it. */
    void draw();

    /** Turn the view by {@code dX} degrees about the horizontal axis and {@code dY} about the vertical. */
    void rotateBy(float dX, float dY);

    /**
     * Scale the distance to the scene by {@code factor}. Values below one move closer; the distance
     * is clamped so the camera can neither reach the pivot nor fly off to infinity.
     */
    void zoomBy(float factor);

    /** Return the view to the pose it started in, keeping the current framing. */
    void resetView();

    /** Show or hide the shaded triangles. */
    void setFaces(boolean enabled);

    /** Show or hide the triangle edges. */
    void setEdges(boolean enabled);

    /** Show or hide the vertices. */
    void setVertices(boolean enabled);

    /** Colour geometry by which model axis it lies along, instead of shading it. */
    void setCoordinateColors(boolean enabled);

    @Override
    void close();
}
