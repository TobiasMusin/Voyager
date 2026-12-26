package io.github.tomusin.voyager.core.render;

import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.render.gizmo.GizmoHandle;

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
     * Move in until the selected node fills the viewport <em>and</em> point the camera at it, carrying
     * the point the camera orbits along the way.
     *
     * <p>{@link #fitSelection()} keeps the orbit centre where it is, which is what makes a zoom gesture
     * feel stable: the scene grows around the point under the cursor. That is the wrong answer for
     * "take me to this part" — an off-centre part stays framed by the circle it sweeps around the old
     * centre, so it stays small and off to one side. This moves the orbit centre onto the part first,
     * which lets it be framed by its own size and land in the middle of the window.</p>
     *
     * <p>The orientation is never changed: the eye travels with the pivot, so the view direction is
     * exactly what it was. When nothing is selected this fits the whole scene, so the call is never a
     * no-op the user has to guess at.</p>
     *
     * <p>Like the other fits, it is measured against the frame last drawn and does nothing before the
     * first {@link #draw()}.</p>
     */
    void flyTo();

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

    /**
     * The vertical field of view in degrees, whichever projection is in use.
     *
     * <p>A parallel projection has no angle: what it shows is a height in scene units. What is reported
     * here is the angle the same picture would need from the current eye distance, which is what lets a
     * single angle control stay meaningful in both projections.</p>
     *
     * <p>The fallback reads the angle straight out of {@link #projection()} and the distance out of
     * {@link #cameraPose()}. A renderer that keeps its own camera should override it.</p>
     */
    default float fieldOfViewDegrees() {
        return impliedFieldOfViewDegrees(projection(), cameraPose().distance());
    }

    /**
     * Switches between a perspective and a parallel view of the same scene without the picture jumping.
     *
     * <p>The parallel view is sized to the height the current view implies, and the perspective view to
     * the angle the current parallel view implies, so a part the user has just framed stays the size it
     * was. Like {@link #setProjection(Projection)} this says nothing about where the camera is, so it is
     * not an act of ownership.</p>
     */
    default void toggleProjectionKeepingScale() {
        setProjection(scaledCounterpart(projection(), cameraPose().distance()));
    }

    /**
     * Sets the vertical field of view, keeping the framed part the same size on screen.
     *
     * <p>Under a parallel projection the angle is translated into the visible height it implies at the
     * current eye distance, so the same number means the same picture in either projection.</p>
     *
     * <p>The fallback can only do half the job: under a parallel projection it sets the implied height,
     * but under a perspective one the part keeps its size only if the eye also moves, and moving the eye
     * means {@link #setCamera(CameraPose, Projection)} — an act of ownership this method deliberately
     * avoids. A renderer with its own camera must override it to rescale the distance as well.</p>
     *
     * @throws IllegalArgumentException if outside {@link Projection#MINIMUM_FIELD_OF_VIEW_DEGREES} ..
     *     {@link Projection#MAXIMUM_FIELD_OF_VIEW_DEGREES}
     */
    default void setFieldOfViewDegrees(float degrees) {
        if (projection() instanceof Projection.Orthographic) {
            float radians = (float) Math.toRadians(degrees);
            setProjection(new Projection.Orthographic(
                    2.0f * cameraPose().distance() * (float) Math.tan(radians * 0.5)));
        } else {
            setProjection(new Projection.Perspective(degrees));
        }
    }

    /**
     * The angle a projection implies at a given eye distance, clamped to the drawable range.
     *
     * @param projection the projection in force
     * @param distance how far the eye is from the pivot, in scene units
     * @return the vertical angle in degrees
     */
    static float impliedFieldOfViewDegrees(Projection projection, float distance) {
        if (projection instanceof Projection.Perspective(float degrees)) {
            return degrees;
        }
        float halfHeight = Math.max(((Projection.Orthographic) projection).viewHeight(), 1e-6f) * 0.5f;
        float radians = 2.0f * (float) Math.atan2(halfHeight, Math.max(distance, 1e-6f));
        return (float) Math.min(Math.max(Math.toDegrees(radians), Projection.MINIMUM_FIELD_OF_VIEW_DEGREES),
                Projection.MAXIMUM_FIELD_OF_VIEW_DEGREES);
    }

    /**
     * The other projection, sized to show the same height at the same eye distance.
     *
     * @param projection the projection in force
     * @param distance how far the eye is from the pivot, in scene units
     * @return a perspective view if {@code projection} is parallel, and a parallel one otherwise
     */
    static Projection scaledCounterpart(Projection projection, float distance) {
        if (projection instanceof Projection.Orthographic) {
            return new Projection.Perspective(impliedFieldOfViewDegrees(projection, distance));
        }
        float radians = (float) Math.toRadians(((Projection.Perspective) projection).fovDegrees());
        return new Projection.Orthographic(2.0f * distance * (float) Math.tan(radians * 0.5));
    }

    /** Who owns the camera. See {@link FramingMode}. */
    FramingMode framingMode();

    /** Say who owns the camera. {@link FramingMode#AUTO} reframes on every draw. */
    void setFramingMode(FramingMode mode);

    /**
     * Whether moving or resizing a part keeps the view exactly as it is.
     *
     * <p>The two ways a viewer can answer a placement gesture. While the camera frames the scene
     * automatically, the point it looks at is the scene's centre, so dragging a part drags the centre
     * with it and the eye slides after the part: the piece leaves the middle of the window, and what
     * the user aimed at is not where the piece lands. Holding the camera instead pins the view for the
     * length of the manipulation, which is what placing a part against its neighbours needs - the part
     * moves under a stationary cursor and the surrounding assembly stays put.</p>
     *
     * <p>Holding is not a third framing mode: it hands the pivot over, exactly as
     * {@link #panBy(float, float)} or {@link #setCamera(CameraPose, Projection)} do, so the view stays
     * held afterwards rather than for one frame. {@link #resetView()}, {@link #fitAll()} and the other
     * fits take the camera back, and a resize stops reframing the picture, as it does after any pan.</p>
     *
     * <p>False by default, because a renderer that does nothing here cannot hold anything; see
     * {@link #setCameraHoldsWhileManipulating(boolean)}.</p>
     */
    default boolean cameraHoldsWhileManipulating() {
        return false;
    }

    /**
     * Say whether moving or resizing a part keeps the view as it is. See
     * {@link #cameraHoldsWhileManipulating()}.
     *
     * <p>Does nothing by default, so a widget can offer the choice without knowing which renderers act
     * on it; a renderer that acts on it answers true or false for what it actually does.</p>
     */
    default void setCameraHoldsWhileManipulating(boolean hold) {
    }

    /** Show or hide the shaded triangles. */
    void setFaces(boolean enabled);

    /** Show or hide the triangle edges. */
    void setEdges(boolean enabled);

    /** Show or hide the vertices. */
    void setVertices(boolean enabled);

    /** Colour geometry by which model axis it lies along, instead of shading it. */
    void setCoordinateColors(boolean enabled);

    /**
     * How the faces of a part are lit: interpolated per-corner normals, or one flat plane per triangle.
     *
     * <p>The difference the eye notices immediately. Flat shading paints every triangle one colour, so
     * a machined or cast part shows the individual facets of its tessellation — the part looks like a
     * model made of cardboard rather than like metal. Smooth shading interpolates the normals the file
     * authored for each corner across the triangle, which is what makes a curved surface read as
     * curved while the creases between faces stay sharp, because the file authored different normals
     * on either side of a crease.</p>
     *
     * <p>Smooth shading needs something to interpolate, so it only applies to geometry that carries
     * authored normals; a mesh without them is drawn flat whatever was asked for. Nothing is averaged
     * or recomputed to supply them: welding a mesh and averaging the result rounds the creases of a
     * prismatic part, which is worse than the facets it was meant to hide.</p>
     *
     * <p>{@link ShadingMode#SMOOTH} by default, because the tessellations a CAD file carries are fine
     * enough that flat shading reads as an artefact rather than as a style.</p>
     */
    default ShadingMode shadingMode() {
        return ShadingMode.defaultMode();
    }

    /**
     * Choose between smooth and flat shading. See {@link #shadingMode()}.
     *
     * <p>Does nothing by default, so a widget can offer the choice without knowing which renderers act
     * on it; a renderer that acts on it answers with what it actually draws.</p>
     */
    default void setShadingMode(ShadingMode mode) {
    }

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
     * Show or hide the measuring grid on the ground under the part.
     *
     * <p>The grid a CAD viewer puts under a model so its size can be read off the picture: a plane of
     * squares under the part's footprint, with the three world axes drawn through the origin in their
     * usual colours. It is a drawing aid rather than geometry, so it is never picked, never part of a
     * {@link DrawList}, and cannot be edited.</p>
     *
     * <p>The grid belongs to the view rather than to the model, which is why it is set here and not in
     * {@link DrawOptions}: {@code DrawOptions} says what the geometry looks like, and the same part
     * can be shown on the grid or off it without the model or its screenshots changing meaning. The
     * grid is drawn before the part and keeps its depth, so a part sitting on the floor hides the
     * squares behind it.</p>
     *
     * <p>Off by default. Nothing about a scene changes when this is switched: the grid is placed from
     * the bounds of the {@link DrawList} last drawn, and its spacing follows the zoom, so it can be
     * switched at any time, including between frames.</p>
     */
    void setGroundGrid(boolean enabled);

    /** Whether the measuring grid on the ground is being drawn. */
    boolean groundGrid();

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
     * The visible nodes whose picture overlaps a rectangle of the surface, for a rubber-band selection.
     *
     * <p>A marquee answers a different question than {@link #pickAt(int, int)}: a click asks what is
     * nearest one pixel, a rectangle asks what is anywhere inside it. Nodes are therefore matched on
     * their projected bounding box rather than on their triangles, which is what makes a rectangle drawn
     * around a partly hidden bolt still find the bolt, and what keeps the query cheap enough to answer on
     * every mouse move of the drag.</p>
     *
     * <p>Coordinates are device pixels from the surface's top-left corner, exactly as for {@link
     * #pickAt(int, int)}, and are measured against the frame last drawn. Hidden nodes are never returned:
     * a rectangle selects what the user can see. The nodes are the ones the draw list holds, so a group
     * whose children are drawn is reported by its own entry when it has one.</p>
     *
     * <p>Returns an empty list before the first {@link #draw()}, when the rectangle is empty, and for a
     * renderer that cannot answer it.</p>
     */
    default java.util.List<RenderSceneNode> nodesWithin(int x0, int y0, int x1, int y1) {
        return nodesWithin(x0, y0, x1, y1, MarqueeScope.LEAVES);
    }

    /**
     * The nodes a rubber band covers, at a chosen depth of the structure.
     *
     * <p>{@link MarqueeScope#LEAVES} reports only the parts that have no part carrying geometry below
     * them, which is what a band pointed at one part of an assembly means; {@link MarqueeScope#GROUPS}
     * also reports a group that has geometry of its own, and selecting such a group highlights its
     * whole subtree; {@link MarqueeScope#GROUPS_ONLY} answers with the group each covered part sits in
     * rather than with the part. The four-argument form asks for leaves.</p>
     */
    default java.util.List<RenderSceneNode> nodesWithin(int x0, int y0, int x1, int y1,
            MarqueeScope scope) {
        return java.util.List.of();
    }

    /**
     * Say which rubber-band rectangle the next frame paints, in device pixels from the surface's
     * top-left corner.
     *
     * <p>The rectangle is decoration for the gesture, not scene state: it is never pickable, never
     * counted by a fit, and never in a capture. A host calls this from its mouse-move handler while the
     * band is being dragged and {@link #clearMarquee()} when the button is released. Do nothing by
     * default, so a widget can drive the gesture against a renderer that paints nothing for it.</p>
     */
    default void showMarquee(int x0, int y0, int x1, int y1, boolean additive) {
    }

    /** Drop the rubber-band rectangle the last {@link #showMarquee} asked for. */
    default void clearMarquee() {
    }

    /**
     * The gizmo handle under a pixel of the frame last drawn, or {@code null}.
     *
     * <p>A gizmo is what a move or scale mode offers to drag with: coloured arrows and squares for
     * moving along an axis or a plane, thick staves and a centre cube for stretching. Which handles
     * exist, and where they sit, follows from {@link RenderScene#interactionMode()} and the current
     * selection, and the viewer draws them over the part without being asked.</p>
     *
     * <p>The answer is measured against the frame last drawn, so a click cannot hit a handle that was
     * never on screen. Before the first {@link #draw()}, or in {@link RenderScene.InteractionMode#SELECT},
     * this is always null. Coordinates are device pixels from the surface's top-left corner, exactly as
     * for {@link #pickAt(int, int)}.</p>
     */
    GizmoHandle gizmoHandleAt(int x, int y);

    /**
     * Say which gizmo handle the cursor is over, so the next frame paints that one lit up.
     *
     * <p>A gizmo offers six grips and the picture alone does not say which one a drag would take. A
     * host calls this from its mouse-move handler with what {@link #gizmoHandleAt(int, int)} answered,
     * and passes {@code null} when the cursor is over nothing. The handle is remembered by the grip it
     * describes rather than by its coordinates, because the gizmo is rebuilt around the selection on
     * every frame.</p>
     *
     * <p>Do nothing by default: a renderer that paints no handles has nothing to light up, and a widget
     * should not have to know which renderers do. Hovering never changes what a click or a drag does.</p>
     */
    default void setHoveredGizmoHandle(GizmoHandle handle) {
    }

    /**
     * Opens a drag of the gizmo handle under a pixel, and hands back the handle that was grabbed.
     *
     * <p>A drag has to be opened at the moment the button goes down: the amounts it writes are
     * absolute, measured from the pose and the sizes the selection had at that moment, so a drag that
     * opened later - on the first mouse move, say - would measure the same pull against a selection the
     * drag had already stretched, and a handle dragged out and back would leave the part at a size it
     * never had. This opens that session and remembers which grip was grabbed, which is what a later
     * {@link #dragGizmoBy(GizmoHandle, float, float)} is matched on.</p>
     *
     * <p>Returns null, having changed nothing, when no handle is drawn at that pixel - which includes
     * {@link RenderScene.InteractionMode#SELECT} and the time before the first {@link #draw()} - and
     * when nothing is selected to drag. A widget calls this from its mouse-down and only falls through
     * to its orbit or pan gesture when it gets null back; a non-null answer is the handle to keep and
     * hand to {@link #dragGizmoBy(GizmoHandle, float, float)} for every move of that drag.</p>
     */
    GizmoHandle beginGizmoDragAt(int x, int y);

    /**
     * Closes the drag opened by {@link #beginGizmoDragAt(int, int)} without changing any placement.
     *
     * <p>Call it when the button is released. The selection keeps the pose the drag left it in; what
     * ends is the memory the drag was measured from, so the next drag starts from where this one
     * finished. Calling it with no drag open is allowed and does nothing.</p>
     */
    void endGizmoDrag();

    /**
     * Carries the selection through one step of the drag opened by {@link #beginGizmoDragAt(int, int)},
     * by {@code dxPixels} to the right and {@code dyPixels} down, measured in device pixels.
     *
     * <p>The pixel step is turned into a scene-space step in the plane facing the viewer and read back
     * onto the handle's own axis, so a handle dragged towards the screen's upper right moves the part
     * along its axis by however far that is — however the view happens to be turned. A plane handle
     * moves along both axes of its plane; the centre handle of a scale gizmo stretches all three.</p>
     *
     * <p>{@code handle} is the handle {@link #gizmoHandleAt(int, int)} answered at the button press.
     * Only what it says about the grip matters - its form and the axes it moves along - because the
     * gizmo is rebuilt around the selection on every frame, so the coordinates it was grabbed with are
     * out of date as soon as the part has moved. A handle for which no matching grip is drawn any more
     * is ignored.</p>
     *
     * <p>The amount is absolute rather than a stream of steps: it accumulates in the scene's drag
     * session, which {@link #beginGizmoDragAt(int, int)} opened and which writes every node from the
     * pose it remembered there. Dragging a handle back to where it started therefore restores the
     * original pose exactly. Call {@link #endGizmoDrag()} when the button is released.</p>
     */
    void dragGizmoBy(GizmoHandle handle, float dxPixels, float dyPixels);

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

    /**
     * Draws the scene into a frame of {@code width} by {@code height} pixels from a view the caller
     * owns, and hands back the pixels.
     *
     * <p>This is the capture a host with its own cameras wants. The picture a drawing is built from is
     * usually asked for from several saved views in a row - front, left, isometric - and doing that
     * through {@link #capture(int, int)} means borrowing the window's camera: the host sets each view,
     * captures, and puts the original back, and whoever was orbiting the part in the meantime has their
     * view stolen for the length of the export. Here the view travels with the request, the window's
     * camera is never touched, and the frames can be captured one after another without the picture on
     * screen changing at all.</p>
     *
     * <p>Everything else is the same as {@link #capture(int, int)}: the same draw options, the same
     * background, no gizmo in the picture, and the window left showing its own frame with its own
     * viewport, so picking, panning and fitting keep agreeing with what the user sees.</p>
     *
     * <p>A handle that cannot draw from another view draws the frame the window shows and ignores
     * {@code view}; {@link #capture(int, int)} is the same picture either way.</p>
     *
     * @param width  frame width in pixels; must be positive
     * @param height frame height in pixels; must be positive
     * @param view   the view to draw from, or null for the window's own camera
     * @return the pixels, row-major from the top left
     * @throws IllegalArgumentException  when either size is not positive
     * @throws IllegalStateException     when the renderer has been closed, or when the driver refuses
     *                                   a framebuffer of that size
     */
    default RenderCapture capture(int width, int height, CaptureView view) {
        return capture(width, height);
    }

    @Override
    void close();
}
