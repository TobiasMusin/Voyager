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

    /**
     * The turntable angles that put the eye at {@code (eyeX, eyeY, eyeZ)} looking at
     * {@code (atX, atY, atZ)}.
     *
     * <p>A host that stores a camera as an eye, a target and an up vector - the notation most 3D
     * tooling and most saved-view files use - otherwise has to redo this trigonometry by hand, and
     * getting the axis order wrong is easy: the view is built by tilting about the horizontal axis
     * first and turning about the vertical second, so the angles have to be read back in the opposite
     * order. The {@code up} vector is not used: this notation has no roll, so the eye-to-target line
     * fixes both angles on its own, and a caller with a rolled camera has nowhere to put it.</p>
     *
     * @param eyeX eye position x
     * @param eyeY eye position y
     * @param eyeZ eye position z
     * @param atX  the point looked at, x
     * @param atY  the point looked at, y
     * @param atZ  the point looked at, z
     * @return the equivalent pose, with the eye-to-target length as the distance
     * @throws IllegalArgumentException when eye and target coincide, which is no view at all
     */
    public static CameraPose ofEyeAtUp(float eyeX, float eyeY, float eyeZ, float atX, float atY, float atZ) {
        float dx = eyeX - atX;
        float dy = eyeY - atY;
        float dz = eyeZ - atZ;
        // The horizontal angle is read off the x/z pair first, because the turn is applied last.
        // atan2 handles the eye directly above or below the pivot, where x and z alone say nothing
        // about the tilt. The x term is negated because the turn runs the other way round to the
        // positive x direction the eye offset uses.
        float rotationY = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float horizontal = (float) Math.hypot(dx, dz);
        float rotationX = (float) Math.toDegrees(Math.atan2(dy, horizontal));
        float distance = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        return new CameraPose(atX, atY, atZ, distance, rotationX, rotationY);
    }

    /** Where the eye of this pose is, x. Read back with {@link #eyeY()} and {@link #eyeZ()}. */
    public float eyeX() {
        return pivotX + eyeOffsetX();
    }

    /** Where the eye of this pose is, y. Read back with {@link #eyeX()} and {@link #eyeZ()}. */
    public float eyeY() {
        return pivotY + eyeOffsetY();
    }

    /** Where the eye of this pose is, z. Read back with {@link #eyeX()} and {@link #eyeY()}. */
    public float eyeZ() {
        return pivotZ + eyeOffsetZ();
    }

    /**
     * The direction from the pivot towards the eye, x.
     *
     * <p>Unit length, and the negation of the direction the camera looks. The three components are
     * offered rather than a vector type because core carries no vector class of its own and stays free
     * of any maths library.</p>
     */
    public float viewDirectionX() {
        return -toEyeX();
    }

    /** The direction from the pivot towards the eye, y. See {@link #viewDirectionX()}. */
    public float viewDirectionY() {
        return -toEyeY();
    }

    /** The direction from the pivot towards the eye, z. See {@link #viewDirectionX()}. */
    public float viewDirectionZ() {
        return -toEyeZ();
    }

    private float eyeOffsetX() {
        return distance * toEyeX();
    }

    private float eyeOffsetY() {
        return distance * toEyeY();
    }

    private float eyeOffsetZ() {
        return distance * toEyeZ();
    }

    private float toEyeX() {
        float tilt = (float) Math.cos(Math.toRadians(rotationX));
        return -tilt * (float) Math.sin(Math.toRadians(rotationY));
    }

    private float toEyeY() {
        return (float) Math.sin(Math.toRadians(rotationX));
    }

    private float toEyeZ() {
        float tilt = (float) Math.cos(Math.toRadians(rotationX));
        return tilt * (float) Math.cos(Math.toRadians(rotationY));
    }
}
