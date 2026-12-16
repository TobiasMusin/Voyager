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
    void fitAllMovesInWithoutTouchingThePoseOrTheFraming() {
        Camera camera = new Camera();
        camera.frame(3.0f, -4.0f, 5.0f, 12.0f, 12.0f, 4.0f, 4.0f);
        camera.rotateBy(40.0f, -90.0f);

        camera.fitAll(1.0f);

        assertTrue(camera.zoom() < Camera.DEFAULT_ZOOM, "a fit has to be closer than the default pose");
        assertEquals(Camera.DEFAULT_ROTATION_X + 40.0f, camera.rotationX(),
                "a fit must not undo the orbit the user chose");
        assertEquals(Camera.DEFAULT_ROTATION_Y - 90.0f, camera.rotationY());
        assertEquals(3.0f, camera.pivotX());
        assertEquals(12.0f, camera.extent());
    }

    /**
     * A fit is only meaningful against a window, and the same part that suits a wide one overflows a
     * tall one. The measured CoffeeMaker was 244x417 pixels in a 446x814 viewport, so a single fixed
     * zoom would have clipped it there while fitting a landscape window.
     */
    @Test
    void fitAllPullsCloserForAWideWindowThanForATallOne() {
        Camera wide = new Camera();
        wide.frame(0.0f, 0.0f, 0.0f, 12.0f, 12.0f, 4.0f, 4.0f);
        wide.fitAll(2.0f);

        Camera tall = new Camera();
        tall.frame(0.0f, 0.0f, 0.0f, 12.0f, 12.0f, 4.0f, 4.0f);
        tall.fitAll(0.5f);

        assertTrue(wide.zoom() < tall.zoom(),
                "a tall window has to sit further back than a wide one for the same part");
    }

    /**
     * The whole point of a fit is that the part is then as large as the window allows, so the box
     * must land inside the frustum. Checking the projected extent is how that is verified without a
     * driver: anything beyond the near plane that projects past the clip bounds would be cut off.
     */
    @Test
    void aFittedPartFitsTheWindowItWasFittedTo() {
        for (float aspect : new float[] {0.5f, 1.0f, 2.5f}) {
            for (float[] pose : new float[][] {{0.0f, 0.0f}, {25.0f, -35.0f}, {70.0f, 130.0f}}) {
                Camera camera = new Camera();
                camera.frame(0.0f, 0.0f, 0.0f, 12.0f, 4.0f, 12.0f, 6.0f);
                camera.rotateBy(pose[0], pose[1]);
                camera.fitAll(aspect);

                // joml's mul applies its argument first, so the projection comes first for world -> clip.
                Matrix4f clip = camera.projectionMatrix(new Matrix4f(), aspect).mul(camera.viewMatrix(new Matrix4f()));
                for (int corner = 0; corner < 8; corner++) {
                    float x = ((corner & 1) == 0 ? -2.0f : 2.0f);
                    float y = ((corner & 2) == 0 ? -6.0f : 6.0f);
                    float z = ((corner & 4) == 0 ? -3.0f : 3.0f);
                    org.joml.Vector4f p = clip.transform(new org.joml.Vector4f(x, y, z, 1.0f));
                    assertTrue(p.w > 0.0f, "a fitted corner ended up behind the near plane");
                    assertTrue(Math.abs(p.x) <= p.w && Math.abs(p.y) <= p.w,
                            "corner " + corner + " of a part fitted to aspect " + aspect + " at pose "
                                    + pose[0] + "," + pose[1] + " falls outside the viewport");
                }
            }
        }
    }

    /** A fit before any framing has happened has no window and no geometry, so it must change nothing. */
    @Test
    void fitAllOnAnUnframedCameraLeavesItAlone() {
        Camera camera = new Camera();
        camera.fitAll(0.0f);
        assertEquals(Camera.DEFAULT_ZOOM, camera.zoom());
        assertTrue(camera.distance() > 0.0f, "an unframed camera still needs a usable distance");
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
