package io.github.tomusin.voyager.core.render;

/**
 * Where the viewer is, expressed as a multiple of the scene's size instead of in scene units.
 *
 * <p>A file in millimetres and the same file in metres then orbit identically, and a zoom gesture is
 * the same multiplier for both. This is what an interactive viewer stores, because the gesture is a
 * multiplier ("half as far away") rather than a distance.</p>
 *
 * <p>The two notations carry the same information: {@code distance = zoom x extent}. Which one a host
 * prefers depends on whether it knows the scene's units; {@link CameraPose} is the one to use when it
 * does.</p>
 *
 * @param pivotX    the point looked at, x
 * @param pivotY    the point looked at, y
 * @param pivotZ    the point looked at, z
 * @param rotationX tilt about the horizontal axis, in degrees
 * @param rotationY turn about the vertical axis, in degrees
 * @param zoom      the distance as a multiple of the scene's extent; clamped when applied
 */
public record OrbitPose(float pivotX, float pivotY, float pivotZ, float rotationX, float rotationY,
        float rotationZ, float zoom) {

    /**
     * A pose with no roll, which is what a turntable camera and any pose written before the roll
     * existed are. The zoom stays last, so the notation a viewer stores is unchanged.
     */
    public OrbitPose(float pivotX, float pivotY, float pivotZ, float rotationX, float rotationY,
            float zoom) {
        this(pivotX, pivotY, pivotZ, rotationX, rotationY, 0.0f, zoom);
    }

    /** The zoom a camera starts in, and the zoom a reset returns it to. */
    public static final float DEFAULT_ZOOM = 2.5f;
    /** The closest a camera may come to the pivot, as a multiple of the extent. */
    public static final float MINIMUM_ZOOM = 0.05f;
    /** The furthest a camera may move from the pivot, as a multiple of the extent. */
    public static final float MAXIMUM_ZOOM = 100.0f;

    /** The pose a viewer starts in, framed on the origin. */
    public static OrbitPose startingPose() {
        return new OrbitPose(0.0f, 0.0f, 0.0f, CameraPose.DEFAULT_ROTATION_X, CameraPose.DEFAULT_ROTATION_Y,
                DEFAULT_ZOOM);
    }
}
