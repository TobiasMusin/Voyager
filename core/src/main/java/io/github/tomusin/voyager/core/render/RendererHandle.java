package io.github.tomusin.voyager.core.render;

import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;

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

    /**
     * The scene being drawn. The application mutates it freely; the next {@link #draw()} sees it.
     *
     * <p>Everything that is scene state rather than view state is set here, lights included:
     * {@link RenderScene#setLights(java.util.List)} and {@link RenderScene#setMaxLights(int)} say how
     * the part is lit. Any number of lights may be registered; at most {@code maxLights} of them
     * contribute to an image, and which ones is decided every frame by distance from the middle of
     * what is being drawn.</p>
     */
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

    /**
     * Zooms about a pixel of the frame last drawn.
     *
     * <p>{@link #zoomBy(float)} scales about the middle of the scene's box, which on a hollow assembly
     * is a hole: zooming in there narrows the view onto empty space and the picture goes blank even
     * though the camera is still framed on the scene. This keeps the point under {@code (xPx, yPx)}
     * under the cursor instead, which is what a wheel over a part means and the only way to reach a
     * part that is not at the centre.</p>
     *
     * <p>The pixel is in the window being drawn into, in device pixels, so a caller on a scaled display
     * has to convert its cursor position first. Before the first {@link #draw()} there is no window to
     * scale against, and this behaves like {@link #zoomBy(float)}.</p>
     */
    void zoomAt(float factor, float xPx, float yPx);

    /**
     * Whether the renderer has measured a scene yet, which is what gives a zoom and a pan a scale to
     * work in.
     *
     * <p>False before the first frame has gone into a window of a real size. A host that asks where the
     * camera is at that moment is better served by the camera the view would build for itself than by
     * the placeholder this renderer is still holding.</p>
     */
    boolean hasMeasuredScene();

    /**
     * The rectangle the frame last drawn was painted into, in device pixels.
     *
     * <p>A fit, a pan and a pick are all measured against that rectangle, so a host that thinks a fit
     * came out too small can set this beside the size of the widget it is looking at: when the two
     * disagree, the camera was fitted to a window the user was not seeing. Both sides are zero until
     * something has really been drawn.</p>
     */
    Viewport viewport();

    /**
     * Slide the picture sideways by a drag of {@code dxPixels} to the right and {@code dyPixels} down,
     * measured in device pixels.
     *
     * <p>Unlike an orbit, this moves the point the camera looks at, so the geometry under the cursor
     * follows the cursor. The pixel counts are converted to world units against the frame last drawn,
     * which is why a pan before the first {@link #draw()} does nothing: there is no window whose pixel
     * size could be used. Panning hands the camera over to the caller the same way
     * {@link #setCamera(CameraPose, Projection)} does — the framing stops being automatic, or the next
     * draw would pull the view back to the scene's centre and the drag would be lost.</p>
     */
    void panBy(float dxPixels, float dyPixels);

    /**
     * Carries the selected nodes with a drag of {@code dxPixels} to the right and {@code dyPixels}
     * down, measured in device pixels.
     *
     * <p>This is a pan that moves the geometry instead of the camera: the parts under the cursor follow
     * the cursor, in the plane facing the viewer, however the view happens to be turned. Every selected
     * node moves by the same scene offset, so a group drags as one rigid body. A group move is recorded
     * as an edit on each node exactly like a nudge, so it reaches the draw list, the bounds a fit
     * measures, and an export of the edits — and {@link RenderScene#resetSelected()} takes it back.</p>
     *
     * <p>Nothing is selected, or nothing has been drawn yet, and the call does nothing: without a frame
     * there is no viewport whose pixels could be worth a world distance. To move by scene units instead
     * of pixels, use {@link RenderScene#moveSelected(float, float, float)}.</p>
     */
    void moveSelectedBy(float dxPixels, float dyPixels);

    /**
     * Pushes the selected nodes along the line of sight by {@code pixels}, measured against the frame
     * last drawn. Positive moves them towards the viewer.
     *
     * <p>A drag in the view plane cannot reach depth, which is the one direction a move gesture needs
     * and cannot get; a viewer usually binds this to a modifier held during the same drag. The distance
     * a pixel is worth is the same one {@link #panBy(float, float)} uses, so the part moves as far
     * as the cursor appears to travel.</p>
     */
    void moveSelectedTowardsViewer(float pixels);

    /** Return the view to the pose it started in, keeping the current framing. */
    void resetView();

    /**
     * Move in until the scene fills the viewport, keeping the current orientation.
     *
     * <p>Distinct from {@link #resetView()}: reset answers "put the camera back where it started",
     * this answers "show me all of the part from wherever I am now". A host usually offers both.</p>
     *
     * <p>The fit is measured against the surface's size in the frame last drawn, so calling this
     * before the first {@link #draw()} does nothing - there is no window to fit into yet.</p>
     */
    void fitAll();

    /**
     * Move in until the selected node and everything below it fill the viewport, keeping the current
     * orientation and the point the camera is orbiting.
     *
     * <p>The target is {@linkplain RenderScene#selectedNode() the scene's current selection}, which is
     * what "zoom to selection" means to whoever is using the viewer: they pick something in the tree or
     * in the picture, then ask for it large. When nothing is selected this fits the whole scene, so the
     * call is never a no-op the user has to guess at.</p>
     *
     * <p>Like {@link #fitAll()}, it is measured against the frame last drawn and does nothing before
     * the first {@link #draw()}.</p>
     */
    void fitSelection();

    /**
     * Move in until everything that is currently visible fills the viewport, and look at that rather
     * than at the middle of the whole scene.
     *
     * <p>{@link #fitAll()} measures the scene as loaded, hidden parts included, so that hiding
     * something never jumps the camera. That is the right answer for a viewer, and the wrong one for a
     * host that opened one piece of an assembly and switched the rest off: it asked to see the piece,
     * and measuring the parts it turned off keeps the piece small. This fits what is on screen and
     * points the camera at it.</p>
     *
     * <p>The scene's full size still sets the scale — the distance, the depth range and the zoom are
     * all multiples of it — so the two fits agree about how far away the eye is per unit of scene. When
     * nothing visible holds geometry this fits the whole scene, so it is never a no-op.</p>
     *
     * <p>Like the other fits, it is measured against the frame last drawn and does nothing before the
     * first {@link #draw()}.</p>
     */
    void fitVisible();

    /**
     * Put the camera where the application asked and stop reframing it.
     *
     * <p>Setting a camera is an explicit act of ownership, so it switches {@link #framingMode()} to
     * {@link FramingMode#MANUAL} on the caller's behalf; a host that wants the automatic framing
     * back says so with {@link #setFramingMode(FramingMode)}.</p>
     *
     * <p>The distance and pivot are in scene units — the same units the geometry is in, which is why
     * {@link io.github.tomusin.voyager.core.Units} has to be settled before a saved camera means
     * anything.</p>
     */
    void setCamera(CameraPose pose, Projection projection);

    /** The camera as an orbit: pivot, angles, and a zoom that is a multiple of the scene's size. */
    OrbitPose orbitPose();

    /** The pose the last frame was drawn from, in scene units. */
    CameraPose cameraPose();

    /** How the scene is being flattened: perspective or orthographic. */
    Projection projection();

    /**
     * Changes how the scene is flattened, without saying anything about where the camera is.
     *
     * <p>A host that flips between a perspective and an orthographic view of the same part wants the
     * part to stay where it is. {@link #setCamera(CameraPose, Projection)} cannot express that: it
     * hands over a distance, and a distance read from a camera that has not measured the scene yet is
     * meaningless — it would park the eye at a unit distance from the pivot, inside the model, with
     * every triangle behind the far plane. An orthographic height that the caller has really measured
     * is fine here; a height guessed from a distance is not.</p>
     *
     * @param projection the projection to use
     */
    void setProjection(Projection projection);

    /** Who owns the camera. See {@link FramingMode}. */
    FramingMode framingMode();

    /** Say who owns the camera. {@link FramingMode#AUTO} reframes on every draw. */
    void setFramingMode(FramingMode mode);

    /** Show or hide the shaded triangles. */
    void setFaces(boolean enabled);

    /** Show or hide the triangle edges. */
    void setEdges(boolean enabled);

    /** Show or hide the vertices. */
    void setVertices(boolean enabled);

    /** Colour geometry by which model axis it lies along, instead of shading it. */
    void setCoordinateColors(boolean enabled);

    /**
     * Say what each frame is cleared to, alpha included.
     *
     * <p>Components are in [0,1]. The alpha is only visible offscreen: a host rendering into an
     * offscreen surface and reading the pixels back gets whatever was cleared between the triangles,
     * so a background at alpha 0 is how a cut-out of the part is written to a PNG. A window's own
     * transparency is decided by the window system rather than by this, so on screen the alpha makes
     * no difference.</p>
     *
     * <p>The default is the lighter grey-blue a CAD part reads well against, at alpha 1.</p>
     */
    void setBackgroundColor(float red, float green, float blue, float alpha);

    /**
     * Say what the backdrop fades from at the bottom edge of the picture to at the top one.
     *
     * <p>The same kind of vertical gradient a CAD viewer has always shown behind a part. The fade is
     * in the picture rather than in the world, so orbiting the part leaves the backdrop where it is.
     * {@code alpha} applies to both ends; see {@link #setBackgroundColor(float, float, float, float)}
     * for where an alpha below 1 is visible at all.</p>
     *
     * <p>Asking for two ends of the same colour is the same as {@link #setBackgroundColor(float, float,
     * float, float)}: nothing is drawn that a plain clear would not have painted.</p>
     */
    void setBackgroundGradient(float bottomRed, float bottomGreen, float bottomBlue,
            float topRed, float topGreen, float topBlue, float alpha);

    /**
     * The node drawn at a pixel of the surface, or {@code null} when the pixel is off the geometry.
     *
     * <p>The way back from the picture to the scene graph. A host calls this from its own mouse
     * handler and passes the result to {@link RenderScene#select}, which tells every listener - so a
     * tree on the left moves its selection, and the next {@link #draw()} highlights the node in 3D.
     * The other direction needs nothing here: selecting a node in the scene graph is already visible
     * to the next frame.</p>
     *
     * <p>Coordinates are in the surface's own space, counted from its top-left corner, and are
     * measured against the frame last drawn. Calling this before the first {@link #draw()} returns
     * null, because nothing has been drawn to agree with.</p>
     */
    RenderSceneNode pickAt(int x, int y);

    /**
     * Draws the scene into a frame of {@code width} by {@code height} pixels and hands back the pixels.
     *
     * <p>This is how a host gets a picture of the part rather than a picture of its window: a PNG for
     * a report, a thumbnail for a list, an image to paste next to a dimension. Nothing is written to a
     * file here — core holds no imaging dependency — so the caller encodes the pixels in whatever
     * format it needs, at whatever bit depth.</p>
     *
     * <p>The frame is rendered from the same camera, the same draw options and the same background as
     * the window, so the image matches what is on screen apart from its size. Because the fit is
     * measured against the frame being captured, a capture at an aspect the window does not have is
     * framed for that aspect rather than letterboxed.</p>
     *
     * <p>The alpha channel is whatever {@link #setBackgroundColor(float, float, float, float)} cleared
     * between the triangles, which is how a cut-out is made. The pixels are not flipped: row zero is
     * the top row.</p>
     *
     * <p>Asking for a frame the window has never been drawn at does not disturb the window: the view
     * is measured against the window's own frame again afterwards, so picking, panning and fitting keep
     * agreeing with what the user sees. A host that wants the window to show the same image simply
     * asks for another frame after the capture.</p>
     *
     * @param width  frame width in pixels; must be positive
     * @param height frame height in pixels; must be positive
     * @return the pixels, row-major from the top left
     * @throws IllegalArgumentException  when either size is not positive
     * @throws IllegalStateException     when the renderer has been closed, or when the driver refuses
     *                                   a framebuffer of that size
     */
    RenderCapture capture(int width, int height);

    @Override
    void close();
}
