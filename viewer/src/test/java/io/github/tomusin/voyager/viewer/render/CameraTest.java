package io.github.tomusin.voyager.viewer.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.render.CameraPose;
import io.github.tomusin.voyager.core.render.FramingMode;
import io.github.tomusin.voyager.core.render.OrbitPose;
import io.github.tomusin.voyager.core.render.Projection;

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

    /**
     * A parallel projection has no eye to pull in, so a fit and a zoom both change the visible world
     * instead. If they moved the distance instead, the picture would not change at all and the user
     * would be left with a part that cannot be resized.
     */
    @Test
    void anOrthographicFitBringsTheWholePartInsideTheWindow() {
        for (float aspect : new float[] {0.5f, 1.0f, 2.5f}) {
            Camera camera = new Camera();
            camera.frame(0.0f, 0.0f, 0.0f, 12.0f, 4.0f, 12.0f, 6.0f);
            camera.setProjection(Projection.orthographic(1000.0f));
            camera.fitAll(aspect);

            if (!(camera.projection() instanceof Projection.Orthographic(float viewHeight))) {
                throw new AssertionError("a fit must not change the kind of projection");
            }
            assertTrue(viewHeight < 1000.0f, "a fit did not change the view at all");

            Matrix4f clip = camera.projectionMatrix(new Matrix4f(), aspect).mul(camera.viewMatrix(new Matrix4f()));
            for (int corner = 0; corner < 8; corner++) {
                float x = ((corner & 1) == 0 ? -2.0f : 2.0f);
                float y = ((corner & 2) == 0 ? -6.0f : 6.0f);
                float z = ((corner & 4) == 0 ? -3.0f : 3.0f);
                org.joml.Vector4f p = clip.transform(new org.joml.Vector4f(x, y, z, 1.0f));
                assertEquals(1.0f, p.w, 1e-5f, "a parallel projection must not scale w");
                assertTrue(Math.abs(p.x) <= 1.0f && Math.abs(p.y) <= 1.0f,
                        "corner " + corner + " of a part fitted to aspect " + aspect
                                + " falls outside the viewport");
            }
        }
    }

    /**
     * A narrow window has to show more world vertically than a wide one to hold the same width,
     * because in a parallel projection the width follows from the height and the aspect. This is the
     * orthographic counterpart of the wide-versus-tall perspective fit.
     */
    @Test
    void anOrthographicFitShowsMoreWorldInANarrowWindowThanInAWideOne() {
        Camera wide = new Camera();
        wide.frame(0.0f, 0.0f, 0.0f, 12.0f, 12.0f, 4.0f, 4.0f);
        wide.setProjection(Projection.orthographic(1.0f));
        wide.fitAll(4.0f);

        Camera narrow = new Camera();
        narrow.frame(0.0f, 0.0f, 0.0f, 12.0f, 12.0f, 4.0f, 4.0f);
        narrow.setProjection(Projection.orthographic(1.0f));
        narrow.fitAll(0.5f);

        float wideHeight = ((Projection.Orthographic) wide.projection()).viewHeight();
        float narrowHeight = ((Projection.Orthographic) narrow.projection()).viewHeight();
        assertTrue(narrowHeight > wideHeight,
                "a narrow window has to show more world vertically to hold the same width");
        for (Camera camera : new Camera[] {wide, narrow}) {
            float aspect = camera == wide ? 4.0f : 0.5f;
            Matrix4f clip = camera.projectionMatrix(new Matrix4f(), aspect)
                    .mul(camera.viewMatrix(new Matrix4f()));
            for (int corner = 0; corner < 8; corner++) {
                float x = ((corner & 1) == 0 ? -6.0f : 6.0f);
                float y = ((corner & 2) == 0 ? -2.0f : 2.0f);
                float z = ((corner & 4) == 0 ? -2.0f : 2.0f);
                org.joml.Vector4f p = clip.transform(new org.joml.Vector4f(x, y, z, 1.0f));
                assertTrue(Math.abs(p.x) <= 1.0f && Math.abs(p.y) <= 1.0f,
                        "corner " + corner + " fell outside a window of aspect " + aspect);
            }
        }
    }

    /**
     * The visible height is the number the caller owns, so a hand-set height must mean exactly what it
     * says at the moment it is set. A fit margin applied inside the matrix instead would make the
     * number a lie, and a draughtsman who asks for 40 millimetres would get 40 divided by 1.06.
     */
    @Test
    void anOrthographicViewHeightIsTheVisibleWorldHeight() {
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 10.0f);
        camera.setProjection(Projection.orthographic(40.0f));

        Matrix4f view = camera.viewMatrix(new Matrix4f());
        // The camera is orbited, so the picture's up is not the world's y axis. Its row for view y is
        // the world direction that counts as up, and half the view height along it is the top edge.
        org.joml.Vector4f top = camera.projectionMatrix(new Matrix4f(), 1.6f).mul(view, new Matrix4f())
                .transform(new org.joml.Vector4f(20.0f * view.m01(), 20.0f * view.m11(), 20.0f * view.m21(),
                        1.0f));
        assertEquals(1.0f, top.w, 1e-5f, "a parallel projection must not scale w");
        assertEquals(1.0f, top.y, 1e-4f, "the visible height is not what was asked for");
    }

    /**
     * Zooming a parallel projection grows the world it shows. It also has to stop: with no eye there is
     * no near plane to bump into, so an unclamped zoom could reach a height of zero and collapse the
     * matrix into something that draws nothing.
     */
    @Test
    void anOrthographicZoomScalesTheVisibleWorldAndStaysInRange() {
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 10.0f);
        camera.setProjection(Projection.orthographic(20.0f));

        camera.zoomBy(2.0f);
        assertEquals(40.0f, ((Projection.Orthographic) camera.projection()).viewHeight(), 1e-4f);

        for (int i = 0; i < 40; i++) {
            camera.zoomBy(0.1f);
        }
        float smallest = ((Projection.Orthographic) camera.projection()).viewHeight();
        assertTrue(smallest > 0.0f, "an orthographic zoom collapsed the view");
        assertEquals(10.0f * OrbitPose.MINIMUM_ZOOM, smallest, 1e-4f, "the zoom ran away inwards");

        for (int i = 0; i < 60; i++) {
            camera.zoomBy(10.0f);
        }
        assertEquals(10.0f * OrbitPose.MAXIMUM_ZOOM,
                ((Projection.Orthographic) camera.projection()).viewHeight(), 1e-3f, "the zoom ran away outwards");

        Matrix4f projection = camera.projectionMatrix(new Matrix4f(), 1.0f);
        for (int row = 0; row < 4; row++) {
            for (int column = 0; column < 4; column++) {
                assertTrue(Float.isFinite(projection.get(row, column)),
                        "projection element " + row + "," + column + " is not finite");
            }
        }
    }

    /**
     * Switching projections mid-session must not clip what was already on screen, so both kinds use
     * the same depth range. A perspective-to-ortho switch that reset near and far would make the back
     * half of a part vanish.
     */
    @Test
    void switchingProjectionsKeepsTheDepthRange() {
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 10.0f);
        Matrix4f perspective = camera.projectionMatrix(new Matrix4f(), 1.5f);

        camera.useOrthographicKeepingScale();
        Matrix4f ortho = camera.projectionMatrix(new Matrix4f(), 1.5f);

        if (!(camera.projection() instanceof Projection.Orthographic(float viewHeight))) {
            throw new AssertionError("the switch did not produce a parallel projection");
        }
        float distance = camera.distance();
        float implied = 2.0f * distance * (float) Math.tan(Math.toRadians(Camera.FIELD_OF_VIEW_DEGREES) * 0.5);
        assertEquals(implied, viewHeight, 1e-3f, "the switch resized the picture instead of keeping it");

        // joml's setOrtho maps the near plane to -1 and the far plane to +1, which is readable
        // straight off the matrix. Reusing the perspective camera's range is what keeps geometry that
        // was visible before from vanishing on the switch.
        float near = camera.nearDistance();
        float far = camera.farDistance();
        assertEquals(-2.0f / (far - near), ortho.m22(), 1e-4f, "the ortho depth range is not the camera's");
        assertEquals(-(far + near) / (far - near), ortho.m32(), 1e-4f, "the ortho depth range is not the camera's");
        assertTrue(perspective.m22() < 0.0f, "a perspective depth mapping has to increase with distance");
    }

    /**
     * The specular highlight is measured from the viewer, and a parallel projection has no eye to
     * measure from. The direction back to the viewer is the view axis, and it must be the exact
     * opposite of the way the camera looks - get this wrong and the highlight lands on the back of
     * the part, which still draws a plausible picture.
     */
    @Test
    void theParallelViewDirectionPointsBackAtTheViewer() {
        for (float[] pose : new float[][] {{0.0f, 0.0f}, {25.0f, -35.0f}, {-70.0f, 170.0f}}) {
            Camera camera = new Camera();
            camera.frame(1.0f, 2.0f, 3.0f, 10.0f);
            camera.setFramingMode(FramingMode.MANUAL);
            camera.setPose(new CameraPose(1.0f, 2.0f, 3.0f, 30.0f, pose[0], pose[1]));

            org.joml.Vector3f towardsViewer = camera.viewDirectionTowardsViewer(new org.joml.Vector3f());
            assertEquals(1.0f, towardsViewer.length(), 1e-4f, "the view direction has to be a unit vector");

            org.joml.Vector3f eye = camera.eye(new org.joml.Vector3f());
            org.joml.Vector3f fromPivotToEye = eye.sub(1.0f, 2.0f, 3.0f, new org.joml.Vector3f()).normalize();
            assertEquals(fromPivotToEye.x, towardsViewer.x, 1e-4f,
                    "at pose " + pose[0] + "," + pose[1] + " the parallel view direction is not the way the eye sits");
            assertEquals(fromPivotToEye.y, towardsViewer.y, 1e-4f);
            assertEquals(fromPivotToEye.z, towardsViewer.z, 1e-4f);
        }
    }

    /**
     * A zoom-to-selection has to leave the orbit alone. The user is looking at the assembly from an
     * angle they chose; if the fit also moved the pivot or the angles, the part they just picked would
     * end up somewhere else in the picture rather than larger in it.
     */
    @Test
    void fittingASelectionChangesOnlyTheDistance() {
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 100.0f, 100.0f, 40.0f, 20.0f);
        camera.rotateBy(18.0f, -64.0f);
        float before = camera.zoom();

        camera.fitAround(12.0f, -6.0f, 3.0f, 8.0f, 8.0f, 8.0f, 1.6f);

        assertEquals(0.0f, camera.pivotX());
        assertEquals(0.0f, camera.pivotY());
        assertEquals(0.0f, camera.pivotZ());
        assertEquals(Camera.DEFAULT_ROTATION_X + 18.0f, camera.rotationX());
        assertEquals(Camera.DEFAULT_ROTATION_Y - 64.0f, camera.rotationY());
        assertEquals(100.0f, camera.extent(), "a selection fit must not rescale the scene");
        assertTrue(camera.zoom() < before, "a fit on a small box has to move in");
    }

    /**
     * The box being framed is usually off to one side of the pivot, and the frustum narrows towards
     * the eye, so the distance has to cover the box's offset from what the camera looks at as well as
     * the box itself. Measuring only the box - which is the tempting shortcut - clips the far side of
     * the assembly and is the bug this guards.
     */
    @Test
    void aSelectionAwayFromThePivotStillFitsTheWindow() {
        for (float[] pose : new float[][] {{0.0f, 0.0f}, {25.0f, -35.0f}, {70.0f, 130.0f}}) {
            for (float aspect : new float[] {0.6f, 1.0f, 2.2f}) {
                Camera camera = new Camera();
                camera.frame(0.0f, 0.0f, 0.0f, 100.0f, 100.0f, 40.0f, 20.0f);
                camera.rotateBy(pose[0], pose[1]);
                camera.fitAround(30.0f, 8.0f, -6.0f, 4.0f, 4.0f, 4.0f, aspect);

                Matrix4f clip = camera.projectionMatrix(new Matrix4f(), aspect).mul(camera.viewMatrix(new Matrix4f()));
                for (int corner = 0; corner < 8; corner++) {
                    float x = 30.0f + ((corner & 1) == 0 ? -2.0f : 2.0f);
                    float y = 8.0f + ((corner & 2) == 0 ? -2.0f : 2.0f);
                    float z = -6.0f + ((corner & 4) == 0 ? -2.0f : 2.0f);
                    org.joml.Vector4f p = clip.transform(new org.joml.Vector4f(x, y, z, 1.0f));
                    assertTrue(p.w > 0.0f, "a fitted selection landed behind the near plane at pose "
                            + pose[0] + "," + pose[1]);
                    assertTrue(Math.abs(p.x) <= p.w && Math.abs(p.y) <= p.w,
                            "corner " + corner + " of a selection fitted at aspect " + aspect + " pose "
                                    + pose[0] + "," + pose[1] + " falls outside the viewport");
                }
            }
        }
    }

    /**
     * The point of the feature is that the picked part gets bigger. If the fit measured the scene
     * instead of the selection, the zoom would come out the same as fitAll's and the button would
     * appear to do nothing.
     */
    @Test
    void fittingASelectionMovesInFurtherThanFittingTheWholeScene() {
        Camera whole = new Camera();
        whole.frame(0.0f, 0.0f, 0.0f, 100.0f, 100.0f, 40.0f, 20.0f);
        whole.fitAll(1.6f);

        Camera selected = new Camera();
        selected.frame(0.0f, 0.0f, 0.0f, 100.0f, 100.0f, 40.0f, 20.0f);
        selected.fitAround(0.0f, 0.0f, 0.0f, 8.0f, 8.0f, 8.0f, 1.6f);

        assertTrue(selected.zoom() < whole.zoom(),
                "fitting a small part left the camera no closer than fitting the whole assembly");
    }

    /**
     * A parallel projection has no eye to pull in, so a selection fit shrinks the visible world to the
     * box instead. The zoom clamps are stated in multiples of the scene's extent, which is why the
     * result is checked against the window rather than against the box's own size.
     */
    @Test
    void anOrthographicFitOfASelectionShowsJustEnoughWorld() {
        for (float aspect : new float[] {0.6f, 1.0f, 2.2f}) {
            Camera camera = new Camera();
            camera.frame(0.0f, 0.0f, 0.0f, 100.0f, 100.0f, 40.0f, 20.0f);
            camera.setProjection(Projection.orthographic(4000.0f));
            camera.fitAround(30.0f, 8.0f, -6.0f, 4.0f, 4.0f, 4.0f, aspect);

            if (!(camera.projection() instanceof Projection.Orthographic(float viewHeight))) {
                throw new AssertionError("a fit must not change the kind of projection");
            }
            assertTrue(viewHeight < 4000.0f, "an orthographic selection fit did not change the view");
            assertTrue(viewHeight > 0.0f);

            Matrix4f clip = camera.projectionMatrix(new Matrix4f(), aspect).mul(camera.viewMatrix(new Matrix4f()));
            for (int corner = 0; corner < 8; corner++) {
                float x = 30.0f + ((corner & 1) == 0 ? -2.0f : 2.0f);
                float y = 8.0f + ((corner & 2) == 0 ? -2.0f : 2.0f);
                float z = -6.0f + ((corner & 4) == 0 ? -2.0f : 2.0f);
                org.joml.Vector4f p = clip.transform(new org.joml.Vector4f(x, y, z, 1.0f));
                assertEquals(1.0f, p.w, 1e-5f, "a parallel projection must not scale w");
                assertTrue(Math.abs(p.x) <= 1.0f && Math.abs(p.y) <= 1.0f,
                        "corner " + corner + " of a selection fitted to aspect " + aspect
                                + " falls outside the viewport");
            }
        }
    }

    /** A fit against a window that does not exist yet must leave the camera alone, as fitAll's does. */
    @Test
    void fittingASelectionOnAnUnframedCameraLeavesItAlone() {
        Camera camera = new Camera();
        camera.fitAround(1.0f, 2.0f, 3.0f, 4.0f, 4.0f, 4.0f, 0.0f);
        assertEquals(Camera.DEFAULT_ZOOM, camera.zoom());
        assertTrue(camera.distance() > 0.0f);
    }
}
