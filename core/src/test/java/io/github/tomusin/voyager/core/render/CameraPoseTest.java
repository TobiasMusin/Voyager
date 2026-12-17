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
