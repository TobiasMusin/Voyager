package io.github.tomusin.voyager.core.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

/**
 * What the two camera notations owe each other.
 *
 * <p>A host stores its saved views as an eye, a target and an up vector; the renderer turns its view
 * with two turntable angles. {@link CameraPose#ofEyeAtUp} is the bridge, and the only way to know it
 * is right is to walk across and back: if the angles were read in the order they are applied, or if
 * the eye offset used a different axis order than the view matrix does, the round trip would land
 * somewhere else and every restored view would look at the scene from the wrong side.</p>
 */
class CameraPoseTest {

    private static final float EPSILON = 1e-5f;

    @Test
    void bothAnglesAtZeroPutTheEyeOnPlusZFromThePivot() {
        CameraPose pose = new CameraPose(2.0f, 3.0f, 4.0f, 5.0f, 0.0f, 0.0f);
        assertEquals(2.0f, pose.eyeX(), EPSILON);
        assertEquals(3.0f, pose.eyeY(), EPSILON);
        assertEquals(9.0f, pose.eyeZ(), EPSILON, "the eye sits in front of the screen, not behind it");
    }

    @Test
    void anEyeStraightAboveTheTargetIsANinetyDegreeTilt() {
        CameraPose pose = CameraPose.ofEyeAtUp(1.0f, 6.0f, 2.0f, 1.0f, 2.0f, 2.0f);
        assertEquals(90.0f, pose.rotationX(), EPSILON);
        assertEquals(4.0f, pose.distance(), EPSILON);
        assertEquals(1.0f, pose.eyeX(), EPSILON);
        assertEquals(6.0f, pose.eyeY(), EPSILON);
        assertEquals(2.0f, pose.eyeZ(), EPSILON);
    }

    @Test
    void anEyeBelowTheTargetIsANegativeTilt() {
        CameraPose pose = CameraPose.ofEyeAtUp(0.0f, -3.0f, 0.0f, 0.0f, 0.0f, 0.0f);
        assertEquals(-90.0f, pose.rotationX(), EPSILON);
    }

    @Test
    void anEyeBehindTheTargetTurnsTheViewAround() {
        CameraPose pose = CameraPose.ofEyeAtUp(0.0f, 0.0f, -7.0f, 0.0f, 0.0f, 0.0f);
        assertEquals(180.0f, Math.abs(pose.rotationY()), EPSILON);
        assertEquals(0.0f, pose.rotationX(), EPSILON);
        assertEquals(-7.0f, pose.eyeZ(), EPSILON);
    }

    @Test
    void anArbitraryEyeSurvivesTheTripThroughTheAnglesAndBack() {
        float[][] eyes = {
                {3.25f, -1.5f, 8.75f},
                {-4.0f, 2.5f, -6.5f},
                {0.5f, 0.25f, 0.125f},
                {120.0f, -30.0f, 45.0f},
        };
        for (float[] eye : eyes) {
            String label = Arrays.toString(eye);
            CameraPose pose = CameraPose.ofEyeAtUp(eye[0], eye[1], eye[2], -1.0f, 0.5f, 2.0f);
            assertEquals(eye[0], pose.eyeX(), 1e-4f, "x for eye " + label);
            assertEquals(eye[1], pose.eyeY(), 1e-4f, "y for eye " + label);
            assertEquals(eye[2], pose.eyeZ(), 1e-4f, "z for eye " + label);
        }
    }

    @Test
    void theViewDirectionIsUnitLengthAndRunsFromTheEyeToTheTarget() {
        CameraPose pose = CameraPose.ofEyeAtUp(4.0f, 5.0f, 6.0f, 1.0f, 1.0f, 2.0f);
        float x = pose.viewDirectionX();
        float y = pose.viewDirectionY();
        float z = pose.viewDirectionZ();
        assertEquals(1.0f, (float) Math.sqrt(x * x + y * y + z * z), EPSILON);
        assertEquals(1.0f, pose.eyeX() + x * pose.distance(), 1e-4f);
        assertEquals(1.0f, pose.eyeY() + y * pose.distance(), 1e-4f);
        assertEquals(2.0f, pose.eyeZ() + z * pose.distance(), 1e-4f);
    }

    @Test
    void theOpeningViewLooksDownOnThePartFromOneSide() {
        CameraPose pose = new CameraPose(0.0f, 0.0f, 0.0f, 1.0f,
                CameraPose.DEFAULT_ROTATION_X, CameraPose.DEFAULT_ROTATION_Y);
        assertTrue(pose.eyeY() > 0.0f, "the camera starts above the part");
        assertTrue(pose.eyeZ() > 0.0f, "the camera starts in front of the part");
        assertTrue(pose.eyeX() > 0.0f, "the camera starts off to one side rather than dead centre");
    }

    /**
     * A host names its camera by an up vector, and a preset it saved leans about a degree away
     * from the up the two turntable angles would pick. The roll is the only angle that can honour that
     * lean without moving the eye, so {@code ofEyeAtUp} has to read it back: the picture's up is the
     * direction the camera's own +y axis points in the world, which is the second row of the view
     * rotation {@code Rx(tilt) · Ry(turn) · Rz(roll)}.
     */
    @Test
    void aLeaningUpComesBackAsARollThatPlacesThePicture() {
        // A saved preset, moved into the scene's Y-up space: its up leans about a degree
        // away from the one the two turntable angles would pick on their own. The target is the saved
        // eye plus the saved look direction, both mapped as points.
        float eyeX = 468.266f, eyeY = 3242.025f, eyeZ = 3782.776f;
        float atX = 2990.132f, atY = 1058.026f, atZ = -0.019f;
        float upX = 0.224144f, upY = 0.901221f, upZ = -0.370891f;

        CameraPose pose = CameraPose.ofEyeAtUp(eyeX, eyeY, eyeZ, atX, atY, atZ, upX, upY, upZ);
        assertEquals(-1.1021f, pose.rotationZ(), 1e-3f, "the lean came back as the wrong roll");

        Vector3d up = cameraUpOf(pose);
        double towards = up.dot(new Vector3d(upX, upY, upZ).normalize());
        assertEquals(1.0, towards, 1e-5, "the roll did not bring the camera's up onto the host's");
    }

    /** The roll that honours an up is the one that leaves the eye exactly where it was. */
    @Test
    void aRollNeverMovesTheEye() {
        CameraPose unrolled = CameraPose.ofEyeAtUp(3.0f, 5.0f, 9.0f, 0.0f, 0.0f, 0.0f);
        CameraPose rolled = CameraPose.ofEyeAtUp(3.0f, 5.0f, 9.0f, 0.0f, 0.0f, 0.0f, 0.7f, 0.5f, 0.5f);

        assertEquals(unrolled.eyeX(), rolled.eyeX(), 1e-4f);
        assertEquals(unrolled.eyeY(), rolled.eyeY(), 1e-4f);
        assertEquals(unrolled.eyeZ(), rolled.eyeZ(), 1e-4f);
        assertEquals(unrolled.distance(), rolled.distance(), 1e-4f);
        assertEquals(unrolled.rotationX(), rolled.rotationX(), 1e-4f);
        assertEquals(unrolled.rotationY(), rolled.rotationY(), 1e-4f);
    }

    /**
     * The up the two turntable angles imply already is the roll-free one, so asking for it must not
     * invent a roll - otherwise every view saved before the roll existed would come back tilted.
     */
    @Test
    void theUpTheTurntableWouldPickOnItsOwnGetsNoRoll() {
        CameraPose angles = new CameraPose(0.0f, 0.0f, 0.0f, 40.0f, 25.0f, -35.0f);
        Vector3d up = cameraUpOf(angles);

        CameraPose pose = CameraPose.ofEyeAtUp(angles.eyeX(), angles.eyeY(), angles.eyeZ(),
                angles.pivotX(), angles.pivotY(), angles.pivotZ(),
                (float) up.x, (float) up.y, (float) up.z);
        assertEquals(0.0f, pose.rotationZ(), 1e-4f, "a roll-free up was answered with a roll");
    }

    /**
     * An up that runs along the line of sight says nothing about the top of the picture: any roll would
     * do, and picking one at random would make a saved view jitter. The honest answer is no roll.
     */
    @Test
    void anUpAlongTheLineOfSightGetsNoRoll() {
        CameraPose pose = CameraPose.ofEyeAtUp(0.0f, 0.0f, 10.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 1.0f);
        assertEquals(0.0f, pose.rotationZ(), 1e-5f);
    }

    /** The six-number overload is the old one, and it must keep meaning "no roll". */
    @Test
    void theSixNumberOverloadHasNoRoll() {
        assertEquals(0.0f, CameraPose.ofEyeAtUp(3.0f, 5.0f, 9.0f, 0.0f, 0.0f, 0.0f).rotationZ());
    }

    /**
     * The camera's up in world space, rebuilt here from the pose's three angles rather than from
     * {@link CameraPose}'s own arithmetic: the view rotation maps world onto camera axes, so the
     * camera's +y axis in world space is that rotation's inverse applied to {@code (0,1,0)}.
     */
    private static Vector3d cameraUpOf(CameraPose pose) {
        double tilt = Math.toRadians(pose.rotationX());
        double turn = Math.toRadians(pose.rotationY());
        double roll = Math.toRadians(pose.rotationZ());
        double sinTilt = Math.sin(tilt), cosTilt = Math.cos(tilt);
        double sinTurn = Math.sin(turn), cosTurn = Math.cos(turn);
        double sinRoll = Math.sin(roll), cosRoll = Math.cos(roll);
        // Rx(tilt) · Ry(turn) · Rz(roll) transposed, times (0,1,0).
        return new Vector3d(
                cosTurn * sinRoll + sinTurn * sinTilt * cosRoll,
                cosTilt * cosRoll,
                sinTurn * sinRoll - cosTurn * sinTilt * cosRoll);
    }

    /** A stand-in for the vector type core deliberately does not carry. */
    private static final class Vector3d {
        private double x, y, z;

        private Vector3d(double x, double y, double z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        private Vector3d normalize() {
            double length = Math.sqrt(x * x + y * y + z * z);
            x /= length;
            y /= length;
            z /= length;
            return this;
        }

        private double dot(Vector3d other) {
            return x * other.x + y * other.y + z * other.z;
        }
    }

    @Test
    void anEyeOnItsOwnTargetIsNoViewAndIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> CameraPose.ofEyeAtUp(2.0f, 2.0f, 2.0f, 2.0f, 2.0f, 2.0f));
    }

    @Test
    void aPoseWithNoDistanceIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new CameraPose(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f));
    }
}
