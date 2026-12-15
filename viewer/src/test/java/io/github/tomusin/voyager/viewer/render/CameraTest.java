package io.github.tomusin.voyager.viewer.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

/**
 * The camera is the only thing that turns a scene's volume into a projection, so a collapsed
 * distance or an unclamped zoom shows up as a black viewport rather than an exception.
 */
class CameraTest {

    @Test
    void framingADegenerateSceneStillGivesAUsableProjection() {
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 0.0f);

        assertTrue(camera.distance() > 0.0f, "a zero extent collapsed the camera distance");
        Matrix4f projection = camera.projectionMatrix(new Matrix4f(), 1.0f);
        for (int row = 0; row < 4; row++) {
            for (int column = 0; column < 4; column++) {
                assertTrue(Float.isFinite(projection.get(row, column)),
                        "projection element " + row + "," + column + " is not finite");
            }
        }
    }

    @Test
    void zoomIsClampedAtBothEnds() {
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 10.0f);
        float start = camera.distance();

        for (int i = 0; i < 50; i++) {
            camera.zoomBy(10.0f);
        }
        assertEquals(100.0f, camera.zoom(), "zoom ran away upwards");

        for (int i = 0; i < 100; i++) {
            camera.zoomBy(0.01f);
        }
        assertEquals(0.05f, camera.zoom(), "zoom reached the pivot");
        assertTrue(camera.distance() > 0.0f);
        assertTrue(camera.distance() < start, "the starting distance was not between the clamps");
    }

    @Test
    void resetReturnsTheDefaultPoseButKeepsTheFraming() {
        Camera camera = new Camera();
        camera.frame(3.0f, -4.0f, 5.0f, 12.0f);
        camera.rotateBy(40.0f, -90.0f);
        camera.zoomBy(0.2f);

        camera.reset();

        assertEquals(Camera.DEFAULT_ROTATION_X, camera.rotationX());
        assertEquals(Camera.DEFAULT_ROTATION_Y, camera.rotationY());
        assertEquals(Camera.DEFAULT_ZOOM, camera.zoom());
        assertEquals(12.0f, camera.extent());
        assertEquals(3.0f, camera.pivotX());
        assertEquals(-4.0f, camera.pivotY());
        assertEquals(5.0f, camera.pivotZ());
    }

    @Test
    void theEyeSitsOnTheAxisThroughThePivot() {
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 2.0f);
        float distance = camera.distance();

        org.joml.Vector3f eye = camera.eye(new org.joml.Vector3f());
        assertEquals(distance, eye.length(), 1e-3f, "the eye is not one camera distance from the pivot");
    }
}
