package io.github.tomusin.voyager.core.render;

/**
 * Where the viewer is, in scene units.
 *
 * <p>This is the notation an embedding host thinks in: a pivot it can name, a distance it can measure
 * with a ruler, and two turntable angles. It is the resolved form of {@link OrbitPose}, which stores
 * the distance as a multiple of the scene's size instead of in units.</p>
 *
 * <p>The convention is right-handed and matches what a joml view matrix expects: the camera looks
 * down its own negative z axis, {@code rotationX} tilts about the horizontal axis and {@code rotationY}
 * turns about the vertical, both in degrees. A pose with both angles at zero puts the eye on
 * {@code +z} from the pivot, so world {@code +x} lands on the right of the picture and world
 * {@code +y} at the top.</p>
 *
 * @param pivotX    the point looked at, x
 * @param pivotY    the point looked at, y
 * @param pivotZ    the point looked at, z
 * @param distance  how far the eye sits from the pivot, in scene units; must be positive
 * @param rotationX tilt about the horizontal axis, in degrees
 * @param rotationY turn about the vertical axis, in degrees
 */
public record CameraPose(float pivotX, float pivotY, float pivotZ, float distance, float rotationX,
        float rotationY) {

    public CameraPose {
        if (!(distance > 0.0f)) {
            throw new IllegalArgumentException("An eye at or behind the pivot has no view: " + distance);
        }
    }

    /** The pose a camera starts in, which is also what a reset returns it to. */
    public static final float DEFAULT_ROTATION_X = 25.0f;
    public static final float DEFAULT_ROTATION_Y = -35.0f;
}
