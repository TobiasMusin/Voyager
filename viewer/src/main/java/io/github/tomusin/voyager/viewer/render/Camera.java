package io.github.tomusin.voyager.viewer.render;

import org.joml.Matrix4f;
import org.joml.Vector2f;
import org.joml.Vector3f;

import io.github.tomusin.voyager.core.render.CameraPose;
import io.github.tomusin.voyager.core.render.FramingMode;
import io.github.tomusin.voyager.core.render.OrbitPose;
import io.github.tomusin.voyager.core.render.Projection;

/**
 * The orbit camera: a pivot, two rotation angles and a distance.
 *
 * <p>Angles are degrees. The distance is {@link #extent()} scaled by {@link #zoom()}, so a scene of
 * any size frames itself the same way and zoom is a pure multiplier.</p>
 *
 * <p>Not thread-safe. Whoever owns the surface mutates the camera on that surface's UI thread, which
 * is the same thread that draws.</p>
 *
 * <p>The camera also carries the {@link Projection}, because a fit and a zoom mean different things
 * in each: a perspective zoom moves the eye, an orthographic one grows the visible world. Keeping the
 * two together is what stops a fit from sizing a view the projection then ignores.</p>
 */
public final class Camera {

    /** Tilt about the horizontal axis, in degrees. */
    private float rotationX;
    /** Turn about the vertical axis, in degrees. */
    private float rotationY;
    /**
     * Roll about the camera's own viewing axis, in degrees.
     *
     * <p>The two turntable angles decide where the eye sits; this decides how the picture is tilted
     * once you are looking from there. Orbiting never changes it, and a camera the viewer drove has
     * none. It is here so that a host naming a camera by an eye, a target and an up vector can get the
     * picture that up describes instead of the nearest turntable view of the same line of sight.</p>
     */
    private float rotationZ;
    /** Distance as a multiple of the scene extent. */
    private float zoom;
    /** Longest side of the box that encloses the scene. */
    private float extent;
    /** The enclosing box's size along each axis, which is what makes a fit depend on the window. */
    private float sizeX;
    private float sizeY;
    private float sizeZ;
    /**
     * Centre of that enclosing box, which is not the same as the {@linkplain #pivotX() pivot}.
     *
     * <p>The clipping planes are measured against the box rather than against the distance, and the
     * box sits wherever the geometry puts it. Panning and cursor-anchored zooming both move the pivot
     * away from the middle of the scene, so a camera that assumed the two coincided would keep placing
     * its near plane as though the part were still in front of it — and would cut the front of the part
     * off as soon as the view turned.</p>
     */
    private float centreX;
    private float centreY;
    private float centreZ;
    /** Point the camera looks at. */
    private float pivotX;
    private float pivotY;
    private float pivotZ;
    /**
     * The distance a host asked for, kept until geometry gives the camera a scale to express it in.
     *
     * <p>Zoom is a multiple of the {@linkplain #extent() scene's} size, so a pose set before the first
     * frame has measured a scene cannot be stored as a zoom: there is nothing to multiply. The distance
     * is remembered here instead, which is what lets {@link #frame(float, float, float, float, float,
     * float, float)} turn it into a zoom as soon as the scene's size is known, and keeps the projection
     * finite in the meantime.</p>
     */
    private float requestedDistance;

    /** The pose a camera starts in, and the pose {@link #reset()} returns it to. */
    public static final float DEFAULT_ROTATION_X = CameraPose.DEFAULT_ROTATION_X;
    public static final float DEFAULT_ROTATION_Y = CameraPose.DEFAULT_ROTATION_Y;
    public static final float DEFAULT_ZOOM = OrbitPose.DEFAULT_ZOOM;

    /**
     * The vertical field of view a camera starts with, shared by {@link #projectionMatrix} and
     * {@link #fitAll(float)}.
     *
     * <p>Named here as well as in {@link Projection} because this module's tests and callers have always
     * read it off the camera; the value itself belongs to the projection so that a control panel, which
     * sees only core, can offer the same range.</p>
     */
    public static final float FIELD_OF_VIEW_DEGREES = Projection.DEFAULT_FIELD_OF_VIEW_DEGREES;

    /** The narrowest field of view worth offering a perspective camera. */
    public static final float MINIMUM_FIELD_OF_VIEW_DEGREES = Projection.MINIMUM_FIELD_OF_VIEW_DEGREES;
    /** The widest field of view worth offering a perspective camera. */
    public static final float MAXIMUM_FIELD_OF_VIEW_DEGREES = Projection.MAXIMUM_FIELD_OF_VIEW_DEGREES;

    /**
     * The slack {@link #fitAll(float)} leaves around the part.
     *
     * <p>A fit that filled the window edge to edge would hide a sliver of the part, and the first
     * orbit would push its corners out of the frustum. A few percent keeps everything visible while
     * still making the part as large as the window allows.</p>
     */
    public static final float FIT_MARGIN = 1.06f;

    /**
     * The near plane's fallback, as a fraction of the camera's distance, for when the eye has moved
     * inside the enclosing box.
     *
     * <p>Once the eye is among the geometry no plane can avoid cutting something, so the plane stops
     * tracking the box and merely keeps the depth range from collapsing to nothing. The same fraction
     * is what {@link #fitAll(float)} uses to guarantee that a corner leaning towards the eye still
     * clears the plane.</p>
     */
    public static final float NEAR_PLANE_FRACTION = 0.002f;

    /**
     * How much of the empty space in front of the enclosing box the near plane keeps.
     *
     * <p>Measured along the view axis, the box's nearest point is this fraction of its own reach short
     * of the plane. Depth precision is spent between the two planes, so a plane parked a fixed fraction
     * of the distance away wastes most of it on the empty air in front of a thin part, and the surfaces
     * of the part then flicker over each other as the view turns.</p>
     */
    public static final float NEAR_PLANE_SLACK = 0.02f;

    /**
     * How much room past the pivot the far plane leaves, as a multiple of the scene's extent.
     *
     * <p>The enclosing box's diagonal is a little under its longest side, so one and a half extents
     * clears every corner of the scene with slack for an explosion or a part the host moved.</p>
     */
    public static final float FAR_PLANE_EXTENTS = 1.5f;

    private Projection projection = new Projection.Perspective(FIELD_OF_VIEW_DEGREES);
    private FramingMode framingMode = FramingMode.AUTO;
    /** Reused by {@link #panBy(float, float, float)} so a drag allocates nothing. */
    private final Vector3f panScratch = new Vector3f();
    /** Reused by {@link #zoomAt(float, float, float, float, float)}. */
    private final Vector3f anchorScratch = new Vector3f();

    public Camera() {
        reset();
    }

    /**
     * Frames a scene, treating it as a sphere.
     *
     * <p>Enough for drawing; a fit wants the box's own shape, so prefer
     * {@link #frame(float, float, float, float, float, float, float)} when the sizes are known.</p>
     */
    public void frame(float cx, float cy, float cz, float extent) {
        frame(cx, cy, cz, extent, extent, extent, extent);
    }

    /**
     * Frames a scene.
     *
     * <p>In {@link FramingMode#AUTO} the renderer calls this for every frame, so a pivot the user
     * nudged is overwritten; {@link #movePivotBy(float, float, float)} is therefore only meaningful
     * between the nudge and the next {@code render}, which is exactly how the viewer uses it. In
     * {@link FramingMode#MANUAL} the application owns the pivot, so only the scene's size is learned
     * and the distance the host set is kept.</p>
     *
     * @param cx     scene centre x
     * @param cy     scene centre y
     * @param cz     scene centre z
     * @param extent longest side of the enclosing box, which sets the scale everything else uses
     * @param sizeX  enclosing box's size along x
     * @param sizeY  enclosing box's size along y
     * @param sizeZ  enclosing box's size along z
     */
    public void frame(float cx, float cy, float cz, float extent, float sizeX, float sizeY, float sizeZ) {
        // Read before the extent is replaced: while the camera has never measured a scene, distance()
        // answers with the distance a host asked for, and this is the frame that turns it into a zoom.
        boolean learningScale = this.extent <= 0.0f;
        float heldDistance = distance();
        this.extent = extent;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        this.centreX = cx;
        this.centreY = cy;
        this.centreZ = cz;
        if (framingMode == FramingMode.MANUAL) {
            // The scene's size is information, not a decision: the depth range and the conversion
            // between a distance and a zoom both need it. Re-derive the stored zoom from the distance
            // the host set, so a scene that changes size never drags the camera with it.
            if (extent > 0.0f) {
                zoom = heldDistance / extent;
                requestedDistance = heldDistance;
            }
            return;
        }
        pivotX = cx;
        pivotY = cy;
        pivotZ = cz;
        // Automatic framing owns the zoom, so it honours a pending distance exactly once, on the first
        // frame that learns a scale. After that the zoom is the camera's own and stays put.
        if (learningScale && requestedDistance > 0.0f && extent > 0.0f) {
            zoom = clampZoom(heldDistance / extent);
            requestedDistance = 0.0f;
        }
    }

    /** Back to the default pose, keeping the current pivot and extent. */
    public void reset() {
        rotationX = DEFAULT_ROTATION_X;
        rotationY = DEFAULT_ROTATION_Y;
        rotationZ = 0.0f;
        zoom = DEFAULT_ZOOM;
        requestedDistance = 0.0f;
    }

    /**
     * Moves in until the part fills the viewport, keeping the current orientation.
     *
     * <p>The difference from {@link #reset()} matters: reset answers "put the camera back", fitAll
     * answers "show me all of it from here". A part that renders as a dot in the middle of the
     * window is invisible either way at the default zoom, and only a fit reveals it.</p>
     *
     * <p>The answer depends on the window, which is why the aspect ratio is a parameter: the same
     * part that fills a wide window overflows a tall one. The fit is measured against the part's
     * bounding sphere rather than its box, so it holds however the view is turned afterwards — see
     * {@link #fit(float, float, float, float, float, float, float, float, float, float)}.</p>
     *
     * @param aspect viewport width divided by its height; a value at or below zero leaves the camera
     *               alone, because there is no window to fit into
     */
    public void fitAll(float aspect) {
        if (!canFit(aspect)) {
            return;
        }
        // Look at the box the geometry actually occupies, not at wherever the pivot happens to be.
        // Panning and cursor-anchored zooming slide the pivot across the scene, and a fit that left it
        // where the last gesture abandoned it would size a window around the part while the camera went
        // on looking at empty air — a fit that appeared to do nothing at all. "Fit all" means "show me
        // the whole part", so it takes the point of view back to the part.
        pivotX = centreX;
        pivotY = centreY;
        pivotZ = centreZ;
        fit(centreX, centreY, centreZ, centreX, centreY, centreZ, sizeX, sizeY, sizeZ, aspect);
    }

    /**
     * Frames one box — usually a selection — without moving the pivot it is being viewed around.
     *
     * <p>This is the answer to "zoom in on what I picked". The pivot stays where it is, so the orbit
     * keeps turning the part about the same point and the rest of the scene does not slide away; the
     * zoom alone brings the box to the size the window allows. Because the pivot stays, a part that is
     * nowhere near it travels a wide circle as the view turns, and the fit has to leave room for that
     * circle — which is why a part at the edge of the assembly does not fill the window the way one at
     * its centre does. {@link #fitBox(float, float, float, float, float, float, float)} is the version
     * for a host that wants the camera to look at the box instead, and fits it that much tighter.</p>
     *
     * @param aspect viewport width divided by its height; at or below zero leaves the camera alone
     */
    public void fitAround(float boxX, float boxY, float boxZ, float sizeX, float sizeY, float sizeZ,
            float aspect) {
        fit(pivotX, pivotY, pivotZ, boxX, boxY, boxZ, sizeX, sizeY, sizeZ, aspect);
    }

    /**
     * Move in until one box — usually a selection — fills the viewport, and look at that box rather
     * than at the scene's centre.
     *
     * <p>The box is measured by the sphere that holds it rather than by its own shape, so the fit holds
     * through any orbit that follows: a sphere looks the same from every direction, while a box's
     * silhouette changes with the view. The zoom that results is still a multiple of the
     * {@linkplain #extent() scene's} extent rather than the box's, which is what keeps the camera's
     * distance, depth range and any pose the host set on one consistent scale.</p>
     *
     * @param aspect viewport width divided by its height; at or below zero leaves the camera alone
     */
    public void fitBox(float cx, float cy, float cz, float sizeX, float sizeY, float sizeZ, float aspect) {
        fit(cx, cy, cz, cx, cy, cz, sizeX, sizeY, sizeZ, aspect);
    }

    /**
     * Move the camera so it looks straight at one box and that box fills the viewport.
     *
     * <p>This is the "fly to" of every CAD viewer, and the difference from {@link #fitAround(float,
     * float, float, float, float, float, float)} is the whole point of it: a fit of the selection that
     * keeps the pivot leaves a part far from the middle of the assembly small in the picture, because
     * the sphere that holds it also has to hold the circle it sweeps while the view turns. Here the
     * pivot is carried to the box, so the part is framed by its own size and lands in the middle of
     * the window. The orientation is left alone, so the part does not spin while it is approached —
     * whoever asked for it keeps the angle they were looking at it from.</p>
     *
     * <p>Because the eye is derived from the pivot, moving the pivot slides the eye with it: the view
     * direction never changes, and the part travels to the centre of the picture rather than the
     * camera swinging around to find it.</p>
     *
     * <p>As with the other fits, the box is measured by the sphere that holds it, so the framing holds
     * through any orbit that follows.</p>
     *
     * @param aspect viewport width divided by its height; at or below zero leaves the camera alone
     */
    public void focusOn(float cx, float cy, float cz, float sizeX, float sizeY, float sizeZ,
            float aspect) {
        if (!canFit(aspect)) {
            return; // the whole gesture is skipped, pivot included, so the camera is left as it was
        }
        pivotX = cx;
        pivotY = cy;
        pivotZ = cz;
        fit(cx, cy, cz, cx, cy, cz, sizeX, sizeY, sizeZ, aspect);
    }

    /**
     * Whether a fit can be measured at all: there has to be a window to fit into and a scene whose size
     * the distance can be expressed in.
     */
    private boolean canFit(float aspect) {
        return aspect > 0.0f && extent > 0.0f;
    }

    /**
     * @param cx    what to look at
     * @param cy    what to look at
     * @param cz    what to look at
     * @param boxX  centre of the box to fit
     * @param boxY  centre of the box to fit
     * @param boxZ  centre of the box to fit
     * @param sizeX the box's size along x
     * @param sizeY the box's size along y
     * @param sizeZ the box's size along z
     * @param aspect viewport width divided by its height
     */
    private void fit(float cx, float cy, float cz, float boxX, float boxY, float boxZ,
            float sizeX, float sizeY, float sizeZ, float aspect) {
        if (!canFit(aspect)) {
            return; // nothing framed, or no viewport to fit against
        }

        // The box is fitted by the smallest sphere that holds it, measured from the point the camera
        // turns about. A box cannot be fitted once and for all: its silhouette is the box's shape seen
        // from the camera's direction, so a fit measured corner by corner is only true at the rotation
        // it was made, and the very next orbit swings the corners the fit never measured out of the
        // window. A sphere is the one shape whose silhouette is the same from every direction, so a fit
        // against it holds however the user turns the view -- which is the guarantee a "fit all" button
        // is for. The cost is real and deliberate: a flat part seen face on is framed by its diagonal
        // rather than by its width, so it appears smaller than it could.
        float radius = enclosingSphereRadius(cx, cy, cz, boxX, boxY, boxZ, sizeX, sizeY, sizeZ);

        if (projection instanceof Projection.Orthographic) {
            // There is no eye to move, so the fit grows or shrinks the visible world instead. Only the
            // two axes the window clips matter: depth is unbounded in a parallel projection. The width
            // follows from the height and the aspect, so a narrow window has to show more world
            // vertically to hold the same sphere.
            float viewHeight = Math.max(2.0f * radius, 2.0f * radius / aspect) * FIT_MARGIN;
            projection = new Projection.Orthographic(Math.max(viewHeight, DrawList.MINIMUM_EXTENT));
            // A parallel projection has no eye to pull back, but its depth range is still the one the
            // camera's distance implies. So a fit has to repair the distance too: an eye that ended up
            // inside the enclosing box leaves the near plane in front of nothing, and the whole part
            // then sits behind the far plane — a picture that is empty and that no amount of fitting
            // brings back.
            ensureEyeOutside(reachFromPivot(currentRotation()));
            return;
        }

        float verticalHalfAngle = fieldOfViewRadians() * 0.5f;
        float verticalTangent = (float) Math.tan(verticalHalfAngle);
        // A sphere is inside the frustum when the cone that just touches it is inside the frustum, and
        // that cone is narrower than the one through the sphere's widest point: the geometry is
        // sin(half-angle) = radius / distance, not the tangent used for a flat plate. Getting this wrong
        // leaves a sliver of the part cut off at the very pose the fit was made for.
        float verticalSine = (float) Math.sin(verticalHalfAngle);
        // The horizontal half-angle follows from the window: its tangent is the vertical's times the
        // aspect. A portrait window is the narrower side, so the sphere has to clear whichever of the
        // two is tighter.
        float horizontalTangent = aspect * verticalTangent;
        float horizontalSine = horizontalTangent / (float) Math.sqrt(1.0 + horizontalTangent * horizontalTangent);
        float required = radius / Math.min(verticalSine, horizontalSine) * FIT_MARGIN;
        zoom = clampZoom(required / extent);
    }

    /**
     * The radius of the sphere that holds the box, measured from the point the camera turns about.
     *
     * <p>Two parts add up: the box's own radius, half its diagonal, and how far its centre sits from
     * the pivot. The second matters because the pivot is not always the box's centre —
     * {@link #fitAround(float, float, float, float, float, float, float)} deliberately leaves it alone —
     * and a part off to one side sweeps a wide circle as the view turns. Measuring the circle rather
     * than the part is what keeps the part inside the window while it travels.</p>
     */
    private static float enclosingSphereRadius(float cx, float cy, float cz, float boxX, float boxY,
            float boxZ, float sizeX, float sizeY, float sizeZ) {
        float offX = boxX - cx, offY = boxY - cy, offZ = boxZ - cz;
        float halfDiagonal = 0.5f * (float) Math.sqrt(sizeX * sizeX + sizeY * sizeY + sizeZ * sizeZ);
        return halfDiagonal + (float) Math.sqrt(offX * offX + offY * offY + offZ * offZ);
    }

    /**
     * Moves the eye out to the distance the enclosing box needs, if it is nearer than that.
     *
     * <p>Both clipping planes are measured from the box rather than from the distance, which only works
     * while the eye is outside the box. Once it is inside, the near plane collapses towards the eye and
     * everything the camera is looking at falls behind the far plane.</p>
     *
     * @param reach how far the box leans towards the viewer, measured along the view axis
     */
    private void ensureEyeOutside(float reach) {
        if (extent <= 0.0f || reach <= DrawList.MINIMUM_EXTENT) {
            return;
        }
        float needed = reach / (1.0f - NEAR_PLANE_SLACK);
        if (distance() < needed) {
            zoom = clampZoom(needed / extent);
        }
    }

    public void rotateBy(float dX, float dY) {
        rotationX += dX;
        rotationY += dY;
    }

    /**
     * Scales the view by {@code factor}.
     *
     * <p>Perspective moves the eye, clamped so it can neither reach the pivot nor fly off to
     * infinity. Orthographic has no eye to move, so it grows the visible world by the same factor and
     * clamps against the scene instead: a parallel projection could otherwise be zoomed to a height of
     * zero, which collapses the matrix.</p>
     */
    public void zoomBy(float factor) {
        if (projection instanceof Projection.Orthographic(float viewHeight)) {
            projection = new Projection.Orthographic(clampViewHeight(viewHeight * factor));
            return;
        }
        zoom = clampZoom(zoom * factor);
        // Until a scene has been measured there is nothing for the zoom to multiply, so the pending
        // distance is what distance() answers with. A zoom has to move it too, or the first frame
        // would convert the old value and undo the gesture.
        if (requestedDistance > 0.0f && extent <= 0.0f) {
            requestedDistance = clampZoom(requestedDistance * factor);
        }
    }

    private static float clampZoom(float value) {
        return Math.min(OrbitPose.MAXIMUM_ZOOM, Math.max(OrbitPose.MINIMUM_ZOOM, value));
    }

    /**
     * Keeps a parallel projection's visible height within the same reach the perspective zoom clamps
     * allow, so that switching between the two cannot park the picture somewhere the wheel then refuses
     * to move. A height of zero would collapse the matrix, hence the floor.
     */
    private float clampViewHeight(float viewHeight) {
        float smallest = Math.max(extent * OrbitPose.MINIMUM_ZOOM, DrawList.MINIMUM_EXTENT);
        float largest = Math.max(extent * OrbitPose.MAXIMUM_ZOOM, smallest * 100.0f);
        return Math.min(largest, Math.max(smallest, viewHeight));
    }

    /**
     * Zooms about a point on the screen, so that the picture under the cursor stays under it.
     *
     * <p>{@link #zoomBy(float)} scales about the pivot, which is the middle of the scene's box. On a
     * hollow assembly the middle is often a hole, so zooming in there narrows the view onto empty space
     * and the picture goes blank while the camera is still perfectly framed. Anchoring on the cursor is
     * what a user means by "zoom in here", and it is the only way to reach a part that is not at the
     * centre.</p>
     *
     * <p>The anchor is the point of the pivot's plane that currently sits under the cursor, which is how
     * every CAD view behaves: the depth of the surface there is not known to the camera, and does not
     * need to be, because the shift is measured in the view plane either way.</p>
     *
     * @param factor           how much bigger the picture should get; {@code > 1} zooms in
     * @param xPx              the cursor's x in the window being drawn into, in device pixels
     * @param yPx              the cursor's y in the window being drawn into, in device pixels
     * @param viewportWidthPx  the width of the window being drawn into, in device pixels
     * @param viewportHeightPx the height of the window being drawn into, in device pixels
     */
    public void zoomAt(float factor, float xPx, float yPx, float viewportWidthPx, float viewportHeightPx) {
        float perPixelBefore = worldUnitsPerPixel(viewportHeightPx);
        zoomBy(factor);
        float perPixelAfter = worldUnitsPerPixel(viewportHeightPx);
        if (perPixelBefore <= 0.0f || perPixelAfter <= 0.0f) {
            return;
        }
        // The zoom may have been clamped, so the anchor is moved by the factor that really happened.
        float applied = perPixelAfter / perPixelBefore;
        // Where the cursor is pointing, measured from the pivot in scene units.
        planeOffsetInto(xPx - viewportWidthPx * 0.5f, yPx - viewportHeightPx * 0.5f, perPixelBefore,
                anchorScratch);
        // After the zoom that same screen offset is worth 'applied' times less world, so the pivot has
        // to close the difference for the point to land back under the cursor.
        movePivotBy(anchorScratch.x * (1.0f - applied), anchorScratch.y * (1.0f - applied),
                anchorScratch.z * (1.0f - applied));
    }

    public void movePivotBy(float dx, float dy, float dz) {
        pivotX += dx;
        pivotY += dy;
        pivotZ += dz;
    }

    /**
     * Slides the picture sideways by a drag measured in device pixels.
     *
     * <p>The pivot moves with the picture, so the point that was under the cursor stays under it: the
     * scene follows the hand instead of the camera swinging about a fixed centre. Nothing is clamped —
     * panning is how a user reaches the part that is currently off the edge, so a limit here would
     * defeat the gesture.</p>
     *
     * <p>The world distance a pixel is worth depends on the projection, which is why the camera does
     * the arithmetic rather than the caller: see {@link #worldUnitsPerPixel(float)}. A camera that has
     * not been given geometry yet has no scale to pan in and does nothing.</p>
     *
     * @param dxPixels      how far the cursor moved to the right, in device pixels
     * @param dyPixels      how far the cursor moved down, in device pixels
     * @param viewportHeightPx the height of the window being drawn into, in device pixels
     */
    public void panBy(float dxPixels, float dyPixels, float viewportHeightPx) {
        float perPixel = worldUnitsPerPixel(viewportHeightPx);
        if (perPixel <= 0.0f) {
            return;
        }
        // The picture has to follow the cursor, so the camera moves the other way: dragging right
        // slides the pivot left along the camera's own right axis. Screen y grows downwards while the
        // camera's up axis points up, which is the other sign flip.
        planeOffsetInto(dxPixels, dyPixels, perPixel, panScratch);
        // planeOffsetInto answers "which way would the geometry have to move to follow the cursor",
        // and the camera has to go the other way for the picture to follow it.
        movePivotBy(-panScratch.x, -panScratch.y, -panScratch.z);
    }

    /**
     * The world-space shift that carries the picture with the cursor, written into {@code dest}.
     *
     * <p>This is a pan with the sign flipped: a pan slides the camera to move the picture, while a
     * caller dragging geometry wants the offset itself, so it can move the parts instead. Right and up
     * are the camera's own axes, which is what makes a drag feel like grabbing the part however the
     * view is turned.</p>
     *
     * @param dxPixels         how far the cursor moved to the right, in device pixels
     * @param dyPixels         how far the cursor moved down, in device pixels
     * @param viewportHeightPx the height of the window being drawn into, in device pixels
     * @param dest             receives the offset in scene units; left untouched when there is no
     *                         viewport to scale against
     */
    public void planeOffsetBy(float dxPixels, float dyPixels, float viewportHeightPx, Vector3f dest) {
        planeOffsetInto(dxPixels, dyPixels, worldUnitsPerPixel(viewportHeightPx), dest);
    }

    private void planeOffsetInto(float dxPixels, float dyPixels, float perPixel, Vector3f dest) {
        if (perPixel <= 0.0f) {
            return;
        }
        float along = dxPixels * perPixel;
        float up = -dyPixels * perPixel;

        // The view matrix is the camera's orientation inverted, so the columns of this rotation are
        // the camera's axes written in world coordinates -- the same trick fit() uses.
        Matrix4f rotation = currentRotation();
        dest.set(rotation.m00() * along + rotation.m01() * up,
                rotation.m10() * along + rotation.m11() * up,
                rotation.m20() * along + rotation.m21() * up);
    }

    /**
     * How much of the world one device pixel is worth at the pivot.
     *
     * <p>Perspective: the frustum is {@value #FIELD_OF_VIEW_DEGREES} degrees wide vertically, so the
     * slice of world in view at the pivot is {@code 2 · distance · tan(fov/2)}. Orthographic: the
     * visible height is stored outright, and there is no distance that changes it — which is exactly
     * why a pan at a fixed zoom looks the same size however far in the camera is.</p>
     *
     * @param viewportHeightPx the height of the window being drawn into, in device pixels
     * @return world units per pixel, or zero when there is nothing to scale against
     */
    public float worldUnitsPerPixel(float viewportHeightPx) {
        if (viewportHeightPx <= 0.0f) {
            return 0.0f;
        }
        if (projection instanceof Projection.Orthographic(float viewHeight)) {
            return viewHeight / viewportHeightPx;
        }
        return 2.0f * distance() * (float) Math.tan(fieldOfViewRadians() * 0.5) / viewportHeightPx;
    }

    /**
     * Adopts a pose the application supplied, in scene units.
     *
     * <p>The distance is converted into the zoom this camera stores, so a later
     * {@link #fitAll(float)} or {@link #zoomBy(float)} keeps working in multipliers. That conversion
     * needs an extent, which is why a camera whose scene has no geometry divides by a unit distance
     * rather than by zero.</p>
     */
    public void setPose(CameraPose pose) {
        pivotX = pose.pivotX();
        pivotY = pose.pivotY();
        pivotZ = pose.pivotZ();
        rotationX = pose.rotationX();
        rotationY = pose.rotationY();
        rotationZ = pose.rotationZ();
        float reference = extent > 0.0f ? extent : 1.0f;
        zoom = pose.distance() / reference;
        requestedDistance = pose.distance();
    }

    /** The pose in the orbit notation: pivot, angles, and a zoom that is a multiple of the extent. */
    public OrbitPose orbitPose() {
        return new OrbitPose(pivotX, pivotY, pivotZ, rotationX, rotationY, rotationZ, zoom);
    }

    /** The pose in scene units, which is what a host that knows its units wants back. */
    public CameraPose pose() {
        return new CameraPose(pivotX, pivotY, pivotZ, distance(), rotationX, rotationY, rotationZ);
    }

    /**
     * Become the other camera: same picture, same framing mode, same learned scene size.
     *
     * <p>{@link #setPose(CameraPose)} deliberately does not do this. A host that names a pose is
     * taking the camera over, so that call converts a distance into a zoom against whatever extent
     * the camera happens to hold and switches nothing else. A hit test needs the opposite: a copy
     * that answers about the very frame on screen, including the extent that frame was drawn with.
     * Copying the extent is what makes the copy's {@link #distance()} - and therefore its near and
     * far planes, its projection and its pixel measurements - identical to the original's.</p>
     */
    public void copyFrom(Camera other) {
        projection = other.projection;
        framingMode = other.framingMode;
        extent = other.extent;
        sizeX = other.sizeX;
        sizeY = other.sizeY;
        sizeZ = other.sizeZ;
        centreX = other.centreX;
        centreY = other.centreY;
        centreZ = other.centreZ;
        pivotX = other.pivotX;
        pivotY = other.pivotY;
        pivotZ = other.pivotZ;
        rotationX = other.rotationX;
        rotationY = other.rotationY;
        rotationZ = other.rotationZ;
        zoom = other.zoom;
        requestedDistance = other.requestedDistance;
    }

    public Projection projection() {
        return projection;
    }

    public FramingMode framingMode() {
        return framingMode;
    }

    public void setFramingMode(FramingMode framingMode) {
        this.framingMode = framingMode;
    }

    /** Sets the projection. A parallel projection's view height is the visible world height. */
    public void setProjection(Projection projection) {
        this.projection = projection;
    }

    /**
     * Switch to a parallel projection sized so that nothing on screen jumps.
     *
     * <p>The visible height is the one the current distance and field of view imply. A host that
     * switches between a perspective and an orthographic view of the same part wants the part to stay
     * put; a caller that has a real height to offer should use {@link #setProjection(Projection)}.</p>
     *
     * <p>Asking twice changes nothing the second time. A height derived from the eye distance is a
     * one-off conversion, so replaying it would shrink or grow the picture every time the host
     * restated its choice of projection.</p>
     */
    public void useOrthographicKeepingScale() {
        if (projection instanceof Projection.Orthographic) {
            return;
        }
        projection = new Projection.Orthographic(
                2.0f * distance() * (float) Math.tan(fieldOfViewRadians() * 0.5));
    }

    /**
     * Switch to a perspective projection sized so that nothing on screen jumps.
     *
     * <p>The angle is the one the current parallel height needs from where the eye sits, so the eye does
     * not move and the same height is framed by construction. Asking twice changes nothing the second
     * time, for the same reason as {@link #useOrthographicKeepingScale()}: the conversion is a one-off.</p>
     *
     * <p>An angle outside the documented range cannot be drawn, so a height that extreme is met by
     * moving the eye instead: the angle goes to the nearest allowed value and the distance takes the
     * rest, which keeps the picture the same size either way.</p>
     */
    public void usePerspectiveKeepingScale() {
        if (!(projection instanceof Projection.Orthographic ortho)) {
            return;
        }
        float halfHeight = Math.max(ortho.viewHeight(), DrawList.MINIMUM_EXTENT) * 0.5f;
        float wanted = (float) Math.toDegrees(2.0f * Math.atan2(halfHeight,
                Math.max(distance(), DrawList.MINIMUM_EXTENT)));
        float degrees = Math.min(Math.max(wanted, Projection.MINIMUM_FIELD_OF_VIEW_DEGREES),
                Projection.MAXIMUM_FIELD_OF_VIEW_DEGREES);
        projection = new Projection.Perspective(degrees);
        if (wanted != degrees && extent > 0.0f) {
            float tanHalf = (float) Math.tan(Math.toRadians(degrees) * 0.5);
            zoom = clampZoom(halfHeight / (tanHalf * extent));
            requestedDistance = zoom * extent;
        }
    }

    /**
     * The vertical field of view in degrees, whichever projection is in use.
     *
     * <p>A parallel projection has no angle: what it shows is a height in scene units. Reported here it
     * is the angle the same picture would need from where the eye currently sits, which is what lets a
     * control panel keep one angle field meaningful in both modes and switch modes without the part
     * changing size.</p>
     */
    public float fieldOfViewDegrees() {
        return (float) Math.toDegrees(fieldOfViewRadians());
    }

    /**
     * Sets the vertical field of view, keeping the part the same size on screen.
     *
     * <p>Perspective: the eye moves along its own view ray until the old angle at the old distance
     * frames the same height as the new angle at the new one. Widening the angle therefore pulls the eye
     * in rather than zooming out, which is what makes the change readable as a lens change and not as a
     * zoom. Because the eye distance is what {@code zoom} encodes, the zoom is rescaled by the same ratio
     * and a later fit-to-scene still derives the right distance.</p>
     *
     * <p>Parallel: the angle is translated into the visible height implied at the current eye distance,
     * so the same number means the same picture in both modes.</p>
     *
     * @throws IllegalArgumentException if outside {@link #MINIMUM_FIELD_OF_VIEW_DEGREES} .. {@link
     *     #MAXIMUM_FIELD_OF_VIEW_DEGREES}
     */
    public void setFieldOfViewDegrees(float degrees) {
        if (!(Projection.MINIMUM_FIELD_OF_VIEW_DEGREES <= degrees
                && degrees <= Projection.MAXIMUM_FIELD_OF_VIEW_DEGREES)) {
            throw new IllegalArgumentException("field of view " + degrees + " degrees is outside "
                    + Projection.MINIMUM_FIELD_OF_VIEW_DEGREES + " .. "
                    + Projection.MAXIMUM_FIELD_OF_VIEW_DEGREES + " degrees");
        }
        if (projection instanceof Projection.Orthographic) {
            float radians = (float) Math.toRadians(degrees);
            projection = new Projection.Orthographic(clampViewHeight(
                    2.0f * distance() * (float) Math.tan(radians * 0.5)));
            return;
        }
        Projection.Perspective current = (Projection.Perspective) projection;
        float oldHalf = (float) Math.tan(Math.toRadians(current.fovDegrees()) * 0.5);
        float newHalf = (float) Math.tan(Math.toRadians(degrees) * 0.5);
        projection = new Projection.Perspective(degrees);
        if (oldHalf <= 0.0f || newHalf <= 0.0f) {
            return;
        }
        // Same framed height: distance * tan(angle/2) must not change, so distance follows the inverse
        // ratio. Clamped by the same limits the wheel uses, so a wide angle can never park the camera
        // somewhere the gestures then refuse to move it away from.
        float scaled = distance() * (oldHalf / newHalf);
        if (extent > 0.0f) {
            zoom = clampZoom(scaled / extent);
            requestedDistance = zoom * extent;
        } else {
            // Nothing has been measured yet, so the distance is what distance() answers with directly.
            requestedDistance = clampZoom(scaled);
        }
    }

    /** The vertical field of view of the current perspective projection, in radians. */
    private float fieldOfViewRadians() {
        if (projection instanceof Projection.Orthographic(float viewHeight)) {
            // A parallel projection has no angle of its own; this is the one the picture it shows would
            // need from where the eye sits. Nothing that builds a matrix asks for it under a parallel
            // projection, so it exists for the read-back alone.
            return 2.0f * (float) Math.atan2(Math.max(viewHeight, DrawList.MINIMUM_EXTENT) * 0.5f,
                    Math.max(distance(), DrawList.MINIMUM_EXTENT));
        }
        return (float) Math.toRadians(((Projection.Perspective) projection).fovDegrees());
    }

    public float rotationX() {
        return rotationX;
    }

    public float rotationY() {
        return rotationY;
    }

    /** The roll about the viewing axis, in degrees. Zero for a view the viewer drove. */
    public float rotationZ() {
        return rotationZ;
    }

    public float zoom() {
        return zoom;
    }

    public float extent() {
        return extent;
    }

    public float sizeX() {
        return sizeX;
    }

    public float sizeY() {
        return sizeY;
    }

    public float sizeZ() {
        return sizeZ;
    }

    public float pivotX() {
        return pivotX;
    }

    public float pivotY() {
        return pivotY;
    }

    public float pivotZ() {
        return pivotZ;
    }

    /** Distance from the pivot to the eye. */
    public float distance() {
        // A scene with no geometry has no extent, so there is nothing for the zoom to multiply. While
        // that is true the camera answers with the distance a host asked for; a camera that was never
        // given either falls back to a unit distance, which keeps the projection finite and simply
        // draws nothing.
        float d = extent * zoom;
        if (d > 0.0f) {
            return d;
        }
        return requestedDistance > 0.0f ? requestedDistance : 1.0f;
    }

    /**
     * The near plane, tucked in close behind whatever of the scene is nearest the eye.
     *
     * <p>A plane measured only against the distance is the wrong shape: zoomed in, the distance
     * shrinks to the size of the detail being inspected while the rest of the part is still in the
     * picture, and a plane a fixed fraction of that distance ends up inside the geometry. So the
     * plane is pulled back whenever the whole enclosing box still lies in front of it, and only
     * approaches the eye once the eye has moved into the box.</p>
     *
     * <p>Pulling it back is worth just as much as keeping it out: a thin assembly fitted to the window
     * has the eye several extents away from its nearest surface, and a plane a fixed fraction of that
     * distance spends most of the depth buffer on empty air. The surfaces left over share the rest, and
     * z-fighting looks like the part is being cut open whenever the view turns.</p>
     */
    public float nearDistance() {
        // The empty air between the eye and the nearest point of the box. Everything in front of that
        // point is guaranteed to hold nothing, so the plane belongs at its far edge.
        float gap = nearestDepth();
        if (gap <= DrawList.MINIMUM_EXTENT) {
            // The eye has moved among the geometry, so no plane can avoid cutting something. A fraction
            // of the distance keeps the depth range sane instead of collapsing it to nothing.
            return Math.max(DrawList.MINIMUM_EXTENT, distance() * NEAR_PLANE_FRACTION);
        }
        return Math.max(DrawList.MINIMUM_EXTENT, gap * (1.0f - NEAR_PLANE_SLACK));
    }

    /**
     * How far the enclosing box's nearest point is from the eye, along the view axis.
     *
     * <p>Zero or negative once the eye has moved into or past the box, which is how callers tell that
     * no plane can keep the whole scene.</p>
     */
    private float nearestDepth() {
        if (extent <= 0.0f) {
            return distance(); // no box to measure, so the distance alone is all there is
        }
        return nearestDepth(currentRotation());
    }

    private float nearestDepth(Matrix4f rotation) {
        return distance() - reachFromPivot(rotation);
    }

    /**
     * How far the enclosing box leans towards the viewer, measured along the view axis from the pivot.
     *
     * <p>Two parts add up: where the box sits relative to the pivot, and how far the box itself reaches
     * along the view axis. The second is half the projection of the box's sizes onto that axis,
     * {@code 0.5 * (|sizeX·m02| + |sizeY·m12| + |sizeZ·m22|)}, which is the exact worst corner and is
     * steadier than testing the eight of them, since testing corners lets the plane jump whenever a
     * different corner takes over. The first matters because the pivot is not the box's centre: panning
     * and cursor-anchored zooming both slide the pivot across the scene, and a plane that ignored the
     * offset would keep placing itself as though the part were still centred in front of the eye.</p>
     */
    private float reachFromPivot(Matrix4f rotation) {
        return offsetTowards(rotation) + halfReach(rotation, sizeX, sizeY, sizeZ);
    }

    /**
     * How far the box's centre leans towards the viewer, measured along the view axis from the pivot.
     * Negative when the box hangs back behind the point the camera turns about.
     */
    private float offsetTowards(Matrix4f rotation) {
        return rotation.m02() * (centreX - pivotX) + rotation.m12() * (centreY - pivotY)
                + rotation.m22() * (centreZ - pivotZ);
    }

    /** The camera's orientation, mapping world directions onto the camera's axes. */
    private Matrix4f currentRotation() {
        // The angles are stored in degrees while joml works in radians, and the view matrix is the
        // camera's orientation inverted, so this rotation is the one that maps world directions onto
        // the camera's axes.
        return rotatedBy(new Matrix4f().identity());
    }

    /**
     * Appends this camera's three angles to {@code out}, in the order the view matrix uses them.
     *
     * <p>The roll comes first, which in joml's post-multiplying order puts it leftmost and therefore
     * nearest the camera: it turns the picture about the viewing axis, which is the only reading of a
     * roll that keeps the eye where the two turntable angles put it. Applied last instead, the same
     * angle would tilt the eye around the world's vertical and move the picture rather than rotate
     * it.</p>
     */
    private Matrix4f rotatedBy(Matrix4f out) {
        return out.rotateZ((float) Math.toRadians(rotationZ))
                .rotateX((float) Math.toRadians(rotationX))
                .rotateY((float) Math.toRadians(rotationY));
    }

    /** How far a box leans towards the viewer along the view axis, in the given orientation. */
    private static float halfReach(Matrix4f rotation, float sizeX, float sizeY, float sizeZ) {
        return 0.5f * (Math.abs(rotation.m02() * sizeX) + Math.abs(rotation.m12() * sizeY)
                + Math.abs(rotation.m22() * sizeZ));
    }

    /**
     * The far plane, which has to clear the whole scene rather than a multiple of the distance.
     *
     * <p>A multiple of the distance fails the moment the camera moves in: at a twentieth of the
     * scene's size, ten distances still ends short of the geometry behind the pivot, and the back
     * half of the part vanishes as soon as the view is turned.</p>
     */
    public float farDistance() {
        float d = distance();
        // The scene's far side, measured the same way the near plane measures its near side, plus the
        // usual slack: a part the host moved or an exploded view can leave the box the camera last
        // measured, and losing the back half of the picture is worse than spending depth precision.
        float back = extent > 0.0f ? farthestDepth(currentRotation()) - d : extent;
        return d + Math.max(Math.max(FAR_PLANE_EXTENTS * Math.max(extent, DrawList.MINIMUM_EXTENT), back),
                d * 0.5f);
    }

    /** How far the enclosing box's farthest point is from the eye, along the view axis. */
    private float farthestDepth(Matrix4f rotation) {
        return distance() + halfReach(rotation, sizeX, sizeY, sizeZ) - offsetTowards(rotation);
    }

    /** Fill the view matrix for the current pose. */
    public Matrix4f viewMatrix(Matrix4f out) {
        // The eye's translation goes on before the angles so that it is leftmost in the pose a host
        // stores, and
        // the angles themselves go in the order {@link #rotatedBy(Matrix4f)} explains.
        return rotatedBy(out.identity().translate(0.0f, 0.0f, -distance()))
                .translate(-pivotX, -pivotY, -pivotZ);
    }

    /**
     * Fill the projection matrix for the current projection and the given viewport aspect ratio.
     *
     * <p>The orthographic depth range is the one the perspective camera would use, so switching
     * projections never clips geometry that was visible before.</p>
     */
    public Matrix4f projectionMatrix(Matrix4f out, float aspect) {
        float near = nearDistance();
        float far = farDistance();
        if (projection instanceof Projection.Orthographic(float viewHeight)) {
            // The visible height is the number the caller owns; the width follows from the window.
            // The fit margin is applied by fitAll, not here, so a hand-set height means exactly what
            // it says.
            float halfHeight = Math.max(viewHeight, DrawList.MINIMUM_EXTENT) * 0.5f;
            float halfWidth = halfHeight * (aspect > 0.0f ? aspect : 1.0f);
            return out.setOrtho(-halfWidth, halfWidth, -halfHeight, halfHeight, near, far);
        }
        return out.setPerspective(fieldOfViewRadians(), aspect, near, far);
    }

    /** Where the eye is in world space, for the shader's camera position. */
    public Vector3f eye(Vector3f out) {
        Matrix4f view = viewMatrix(new Matrix4f());
        Matrix4f inv = view.invert();
        out.set(0.0f, 0.0f, 0.0f);
        return inv.transformPosition(out);
    }

    /**
     * Where a point of the scene lands in a picture of {@code width} by {@code height} pixels.
     *
     * <p>This is {@link Picker}'s unprojection the other way round, and it has to agree with it
     * exactly: a marquee that selected by projecting boxes while a click selects by unprojecting a
     * ray would disagree about the same pixel on the same frame. The matrices are therefore the same
     * two this camera hands the renderer, and the y axis is flipped the same way, because pixel rows
     * count down from the top while device coordinates count up from the bottom.</p>
     *
     * <p>The point is projected with the pose the camera holds now. A caller comparing the answer with
     * the pixels on screen frames the camera first, exactly as {@link Picker#pickAt} does, so that a
     * frame drawn in automatic framing and a query made after it use one pose.</p>
     *
     * @param out where to write the pixel coordinates, counted from the surface's top-left corner
     * @return {@code out}, or {@code null} when the point is behind the camera or the projection has
     *         collapsed, in which case there is no pixel to report
     */
    public Vector2f projectPoint(float x, float y, float z, int width, int height, Vector2f out) {
        if (width <= 0 || height <= 0) {
            return null;
        }
        Matrix4f view = viewMatrix(new Matrix4f());
        Matrix4f clip = projectionMatrix(new Matrix4f(), (float) width / height).mul(view);
        // joml names an element by column first and row second, so one row of the matrix is the run of
        // accessors that share their second digit. Reading them the other way round turns the matrix
        // into its own transpose: w then picks up the projection's translation column instead of the
        // view depth, and every point in the scene divides down onto the same pixel.
        float w = clip.m03() * x + clip.m13() * y + clip.m23() * z + clip.m33();
        if (!(Math.abs(w) > 1e-9f)) {
            return null; // on the projection's degenerate plane, so the point has no place in the picture
        }
        float ndcX = (clip.m00() * x + clip.m10() * y + clip.m20() * z + clip.m30()) / w;
        float ndcY = (clip.m01() * x + clip.m11() * y + clip.m21() * z + clip.m31()) / w;
        float ndcZ = (clip.m02() * x + clip.m12() * y + clip.m22() * z + clip.m32()) / w;
        if (ndcZ < -1.0f || ndcZ > 1.0f) {
            return null; // clipped away by the near or far plane, so it is not on screen either
        }
        return out.set((ndcX + 1.0f) * 0.5f * width, (1.0f - ndcY) * 0.5f * height);
    }

    /**
     * The direction a ray travels backwards from the picture to the viewer, for shading.
     *
     * <p>An orthographic view has no eye, so a view vector measured from a point on the surface is
     * meaningless; every ray is parallel to the view axis, which is what this returns. It points the
     * opposite way to the camera's own look direction, because the specular term wants the direction
     * from the surface towards the viewer.</p>
     */
    public Vector3f viewDirectionTowardsViewer(Vector3f out) {
        // The view matrix maps world directions onto camera axes, so its third column is the camera's
        // own z axis expressed in world space. The camera looks down negative z, so the way back to
        // the viewer is positive z.
        Matrix4f view = viewMatrix(new Matrix4f());
        return out.set(view.m02(), view.m12(), view.m22()).normalize();
    }
}
