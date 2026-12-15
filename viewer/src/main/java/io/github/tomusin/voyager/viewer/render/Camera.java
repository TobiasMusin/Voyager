package io.github.tomusin.voyager.viewer.render;

import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * The orbit camera: a pivot, two rotation angles and a distance.
 *
 * <p>Angles are degrees. The distance is {@link #extent()} scaled by {@link #zoom()}, so a scene of
 * any size frames itself the same way and zoom is a pure multiplier.</p>
 *
 * <p>Not thread-safe. Whoever owns the surface mutates the camera on that surface's UI thread, which
 * is the same thread that draws.</p>
 */
public final class Camera {

    /** Tilt about the horizontal axis, in degrees. */
    private float rotationX;
    /** Turn about the vertical axis, in degrees. */
    private float rotationY;
    /** Distance as a multiple of the scene extent. */
    private float zoom;
    /** Radius of the sphere that encloses the scene. */
    private float extent;
    /** Point the camera looks at. */
    private float pivotX;
    private float pivotY;
    private float pivotZ;

    /** The pose a camera starts in, and the pose {@link #reset()} returns it to. */
    public static final float DEFAULT_ROTATION_X = 25.0f;
    public static final float DEFAULT_ROTATION_Y = -35.0f;
    public static final float DEFAULT_ZOOM = 2.5f;

    public Camera() {
        reset();
    }

    /**
     * Frames a scene. Called for every frame by the renderer, so a pivot the user nudged is
     * overwritten; {@link #movePivotBy(float, float, float)} is therefore only meaningful between
     * the nudge and the next {@code render}, which is exactly how the viewer uses it.
     *
     * @param cx     scene centre x
     * @param cy     scene centre y
     * @param cz     scene centre z
     * @param extent longest side of the enclosing box
     */
    public void frame(float cx, float cy, float cz, float extent) {
        this.extent = extent;
        pivotX = cx;
        pivotY = cy;
        pivotZ = cz;
    }

    /** Back to the default pose, keeping the current pivot and extent. */
    public void reset() {
        rotationX = DEFAULT_ROTATION_X;
        rotationY = DEFAULT_ROTATION_Y;
        zoom = DEFAULT_ZOOM;
    }

    public void rotateBy(float dX, float dY) {
        rotationX += dX;
        rotationY += dY;
    }

    /** Multiplies the distance by {@code factor}; clamped so the camera can neither reach the pivot nor fly off to infinity. */
    public void zoomBy(float factor) {
        zoom = Math.min(100.0f, Math.max(0.05f, zoom * factor));
    }

    public void movePivotBy(float dx, float dy, float dz) {
        pivotX += dx;
        pivotY += dy;
        pivotZ += dz;
    }

    public float rotationX() {
        return rotationX;
    }

    public float rotationY() {
        return rotationY;
    }

    public float zoom() {
        return zoom;
    }

    public float extent() {
        return extent;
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
        // A scene with no geometry has no extent; a zero distance would collapse the projection
        // matrix, so the camera falls back to a unit distance and simply draws nothing.
        float d = extent * zoom;
        return d > 0.0f ? d : 1.0f;
    }

    public float nearDistance() {
        return distance() * 0.01f;
    }

    public float farDistance() {
        return distance() * 10.0f;
    }

    /** Fill the view matrix for the current pose. */
    public Matrix4f viewMatrix(Matrix4f out) {
        return out.identity()
                .translate(0.0f, 0.0f, -distance())
                .rotateX(rotationX)
                .rotateY(rotationY)
                .translate(-pivotX, -pivotY, -pivotZ);
    }

    /** Fill the perspective matrix for the current pose and the given viewport aspect ratio. */
    public Matrix4f projectionMatrix(Matrix4f out, float aspect) {
        float near = nearDistance();
        return out.setPerspective((float) Math.toRadians(45.0), aspect, near, farDistance());
    }

    /** Where the eye is in world space, for the shader's camera position. */
    public Vector3f eye(Vector3f out) {
        Matrix4f view = viewMatrix(new Matrix4f());
        Matrix4f inv = view.invert();
        out.set(0.0f, 0.0f, 0.0f);
        return inv.transformPosition(out);
    }
}
