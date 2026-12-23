package io.github.tomusin.voyager.viewer.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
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

    /**
     * A host configures its view as soon as it creates it, which is before any geometry has told the
     * camera how big the world is. Since a zoom is a multiple of the scene's size, the distance has to
     * be held outright until the first frame can express it as a zoom.
     */
    @Test
    void aPoseSetBeforeTheFirstFrameSurvivesTheFirstFrame() {
        Camera camera = new Camera();
        camera.setFramingMode(FramingMode.MANUAL);
        camera.setPose(new CameraPose(10.0f, 20.0f, 30.0f, 250.0f, 25.0f, -35.0f));

        assertEquals(250.0f, camera.distance(), 1e-4f, "no scale was known, so the distance had to be held");
        assertEquals(0.0f, camera.extent(), "the camera claimed a scale it never measured");

        camera.frame(0.0f, 0.0f, 0.0f, 100.0f, 100.0f, 40.0f, 10.0f);

        assertEquals(250.0f, camera.distance(), 1e-3f, "the first frame threw away the distance the host set");
        assertEquals(100.0f, camera.extent(), "the first frame did not learn the scene's size");
        assertEquals(2.5f, camera.zoom(), 1e-4f, "the distance was not converted into a zoom");
        assertEquals(10.0f, camera.pivotX(), "manual framing moved the pivot");
    }

    /** The same pose has to answer a query and build a matrix before anything has been drawn. */
    @Test
    void aPoseSetBeforeTheFirstFrameStillGivesAUsableProjection() {
        Camera camera = new Camera();
        camera.setFramingMode(FramingMode.MANUAL);
        camera.setPose(new CameraPose(0.0f, 0.0f, 0.0f, 250.0f, 25.0f, -35.0f));

        assertEquals(250.0f, camera.pose().distance(), 1e-4f, "the pose did not round-trip");
        assertTrue(camera.nearDistance() > 0.0f && camera.farDistance() > camera.nearDistance(),
                "the depth range collapsed before the first frame");
        Matrix4f projection = camera.projectionMatrix(new Matrix4f(), 1.5f);
        for (int row = 0; row < 4; row++) {
            for (int column = 0; column < 4; column++) {
                assertTrue(Float.isFinite(projection.get(row, column)),
                        "projection element " + row + "," + column + " is not finite");
            }
        }
    }

    /**
     * Automatic framing owns the zoom, so it only borrows a pending distance for the first frame. A
     * later reset has to return to the default pose rather than to whatever the host asked for.
     */
    @Test
    void automaticFramingAppliesAPendingDistanceOnce() {
        Camera camera = new Camera();
        camera.setPose(new CameraPose(0.0f, 0.0f, 0.0f, 20.0f, 25.0f, -35.0f));

        camera.frame(0.0f, 0.0f, 0.0f, 10.0f);
        assertEquals(20.0f, camera.distance(), 1e-3f, "the first frame ignored the distance the host set");

        camera.frame(1.0f, 0.0f, 0.0f, 4.0f);
        assertEquals(8.0f, camera.distance(), 1e-3f, "automatic framing kept re-applying the old distance");

        camera.reset();
        assertEquals(Camera.DEFAULT_ZOOM * 4.0f, camera.distance(), 1e-3f, "reset kept the pending distance");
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

    /**
     * A fit is worthless if the next orbit undoes it, and the user asked for exactly that guarantee:
     * however the view is turned, the geometry stays inside the window. Fitting the enclosing box
     * corner by corner cannot deliver it, because the corners are measured in the camera's axes at the
     * rotation the fit was made — the very next orbit moves them. Fitting the box's bounding sphere is
     * rotation-independent by construction, and this is what pins it down.
     *
     * <p>A thin plate is included on purpose: its bounding box is nearly flat, so a fit that only
     * holds at one rotation leaves the eye inside the plate once the view turns, and the picture goes
     * empty rather than merely clipped.</p>
     */
    @Test
    void aFitHoldsAtEveryRotation() {
        // centre, sizes: a chunky box, a flat plate, and a tall narrow part.
        float[][] boxes = {
                {0.0f, 0.0f, 0.0f, 12.0f, 4.0f, 12.0f},
                {0.0f, 0.0f, 0.0f, 1000.0f, 4.0f, 700.0f},
                {0.0f, 0.0f, 0.0f, 6.0f, 900.0f, 5.0f},
        };
        for (float[] box : boxes) {
            for (float aspect : new float[] {0.4f, 1.0f, 2.5f}) {
                for (float[] start : new float[][] {{0.0f, 0.0f}, {25.0f, -35.0f}, {70.0f, 130.0f}}) {
                    for (boolean orthographic : new boolean[] {false, true}) {
                        Camera camera = new Camera();
                        camera.frame(box[0], box[1], box[2],
                                Math.max(box[3], Math.max(box[4], box[5])), box[3], box[4], box[5]);
                        camera.rotateBy(start[0], start[1]);
                        if (orthographic) {
                            camera.setProjection(Projection.orthographic(100000.0f));
                        }
                        camera.fitAll(aspect);

                        for (float dx = -180.0f; dx <= 180.0f; dx += 15.0f) {
                            for (float dy = -85.0f; dy <= 85.0f; dy += 15.0f) {
                                camera.rotateBy(dx, dy);
                                assertWholeBoxInsideWindow(camera, box, aspect,
                                        (orthographic ? "parallel " : "perspective ") + "fit of "
                                                + box[3] + "x" + box[4] + "x" + box[5] + " at aspect "
                                                + aspect + " fitted from " + start[0] + "," + start[1]
                                                + " then turned " + dx + "," + dy);
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * A selection is fitted around the pivot the camera already turns about, so the guarantee has to
     * survive an orbit too — the box is both off-centre and free to turn.
     */
    @Test
    void aSelectionFitHoldsAtEveryRotation() {
        for (float aspect : new float[] {0.6f, 1.0f, 2.2f}) {
            for (float[] start : new float[][] {{0.0f, 0.0f}, {25.0f, -35.0f}, {70.0f, 130.0f}}) {
                Camera camera = new Camera();
                camera.frame(0.0f, 0.0f, 0.0f, 100.0f, 100.0f, 40.0f, 20.0f);
                camera.rotateBy(start[0], start[1]);
                camera.fitAround(30.0f, 8.0f, -6.0f, 4.0f, 4.0f, 4.0f, aspect);

                for (float dx = -180.0f; dx <= 180.0f; dx += 20.0f) {
                    for (float dy = -85.0f; dy <= 85.0f; dy += 15.0f) {
                        camera.rotateBy(dx, dy);
                        assertWholeBoxInsideWindow(camera,
                                new float[] {30.0f, 8.0f, -6.0f, 4.0f, 4.0f, 4.0f}, aspect,
                                "selection fitted from " + start[0] + "," + start[1] + " at aspect "
                                        + aspect + " then turned " + dx + "," + dy);
                    }
                }
            }
        }
    }

    /**
     * Every corner of the box has to land inside the clip volume — in front of the near plane and
     * within the window — after the camera has been turned to the pose the camera object is in.
     *
     * <p>The matrices are rebuilt for every pose: the clipping planes track the box rather than the
     * distance, so they move with the orbit just as the view does.</p>
     */
    private static void assertWholeBoxInsideWindow(Camera camera, float[] box, float aspect,
            String what) {
        // joml's mul applies its argument first, so the projection comes first for world -> clip.
        Matrix4f clip = camera.projectionMatrix(new Matrix4f(), aspect)
                .mul(camera.viewMatrix(new Matrix4f()));
        for (int corner = 0; corner < 8; corner++) {
            float x = box[0] + ((corner & 1) == 0 ? -0.5f : 0.5f) * box[3];
            float y = box[1] + ((corner & 2) == 0 ? -0.5f : 0.5f) * box[4];
            float z = box[2] + ((corner & 4) == 0 ? -0.5f : 0.5f) * box[5];
            org.joml.Vector4f p = clip.transform(new org.joml.Vector4f(x, y, z, 1.0f));
            assertTrue(p.w > 0.0f, what + ": corner " + corner + " fell behind the near plane");
            assertTrue(Math.abs(p.x) <= p.w && Math.abs(p.y) <= p.w,
                    what + ": corner " + corner + " at " + x + "," + y + "," + z
                            + " falls outside the viewport");
            assertTrue(Math.abs(p.z) <= p.w,
                    what + ": corner " + corner + " at " + x + "," + y + "," + z
                            + " falls outside the depth range " + camera.nearDistance()
                            + ".." + camera.farDistance());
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
     * A parallel projection has no eye, but its clipping planes are still the ones the camera's
     * distance implies, so an eye that ended up inside the part leaves the near plane in front of
     * nothing and the whole part falls behind the far plane. A fit that only resized the view would
     * leave that picture empty for good: the user presses "fit all" and still sees nothing.
     */
    @Test
    void anOrthographicFitRepairsADistanceThatPutTheEyeInsideThePart() {
        for (float aspect : new float[] {0.5f, 1.0f, 2.5f}) {
            Camera camera = new Camera();
            camera.frame(0.0f, 0.0f, 0.0f, 12.0f, 4.0f, 12.0f, 6.0f);
            camera.setPose(new CameraPose(0.0f, 0.0f, 0.0f, 1.0f, 25.0f, -35.0f));
            camera.setProjection(Projection.orthographic(2.0f));
            camera.fitAll(aspect);

            Matrix4f view = camera.viewMatrix(new Matrix4f());
            for (int corner = 0; corner < 8; corner++) {
                float x = ((corner & 1) == 0 ? -2.0f : 2.0f);
                float y = ((corner & 2) == 0 ? -6.0f : 6.0f);
                float z = ((corner & 4) == 0 ? -3.0f : 3.0f);
                org.joml.Vector4f seen = view.transform(new org.joml.Vector4f(x, y, z, 1.0f));
                float depth = -seen.z;
                assertTrue(depth >= camera.nearDistance() && depth <= camera.farDistance(),
                        "corner " + corner + " sits outside the depth range "
                                + camera.nearDistance() + ".." + camera.farDistance()
                                + " after fitting to aspect " + aspect);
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
     * The angle reads back as the angle that was set, under either projection.
     *
     * <p>A control panel keeps one angle field for both projections, so the number it reads has to be the
     * number it last wrote — and under a parallel projection it has to be the angle the current picture
     * implies, which is the only thing that makes the field mean the same thing in both modes.</p>
     */
    @Test
    void theAngleReadsBackWhatWasSetUnderEitherProjection() {
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 10.0f);
        assertEquals(Camera.FIELD_OF_VIEW_DEGREES, camera.fieldOfViewDegrees(), 1e-4f,
                "the angle a camera starts with is not the default");

        camera.setFieldOfViewDegrees(70.0f);
        assertEquals(70.0f, camera.fieldOfViewDegrees(), 1e-4f, "the angle did not read back");

        camera.useOrthographicKeepingScale();
        float distance = camera.distance();
        float implied = 2.0f * (float) Math.toDegrees(Math.atan(
                ((Projection.Orthographic) camera.projection()).viewHeight() / (2.0f * distance)));
        assertEquals(implied, camera.fieldOfViewDegrees(), 1e-3f,
                "a parallel view reports an angle that is not the one its own picture implies");
    }

    /**
     * Changing the angle keeps the framed part the same size on screen.
     *
     * <p>The eye moves along its own view ray instead: widening the angle brings it closer by exactly the
     * ratio the tangents demand, so the part keeps its size and only the perspective distortion changes.
     * Without that, a lens control would double as a zoom control and the two would be impossible to tell
     * apart on screen.</p>
     */
    @Test
    void changingTheAngleMovesTheEyeInsteadOfResizingThePart() {
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 10.0f);
        float before = camera.worldUnitsPerPixel(600.0f);
        float distance = camera.distance();

        camera.setFieldOfViewDegrees(90.0f);

        assertEquals(before, camera.worldUnitsPerPixel(600.0f), 1e-3f,
                "the angle change resized the picture instead of moving the eye");
        assertTrue(camera.distance() < distance, "widening the angle did not bring the eye closer");
    }

    /**
     * A fit asked for after an angle change keeps the distance that change chose.
     *
     * <p>{@link Camera#frame} re-derives the zoom from the distance it holds whenever it learns a scene's
     * size, so an angle change that only adjusted the zoom would be undone by the next frame of a scene
     * that has not been measured yet — the part would jump back to its old size.</p>
     */
    @Test
    void aFitAfterAnAngleChangeKeepsTheDistanceTheAngleChose() {
        Camera camera = new Camera();
        camera.setFramingMode(FramingMode.MANUAL);
        camera.frame(0.0f, 0.0f, 0.0f, 10.0f);
        camera.setFieldOfViewDegrees(20.0f);
        float distance = camera.distance();

        camera.frame(1.0f, 2.0f, 3.0f, 40.0f);

        assertEquals(distance, camera.distance(), 1e-3f, "learning a new scene size undid the angle change");
    }

    /**
     * Telling a parallel view an angle sets the height that angle implies at the current distance.
     *
     * <p>Otherwise the angle field would do nothing at all the moment the user switched projections, and
     * the same number would mean two different pictures depending on a setting they cannot see from the
     * field.</p>
     */
    @Test
    void aParallelViewToldAnAngleShowsTheHeightThatAngleImplies() {
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 10.0f);
        camera.useOrthographicKeepingScale();

        camera.setFieldOfViewDegrees(60.0f);

        if (!(camera.projection() instanceof Projection.Orthographic(float viewHeight))) {
            throw new AssertionError("an angle given to a parallel projection changed its kind");
        }
        float implied = 2.0f * camera.distance() * (float) Math.tan(Math.toRadians(60.0f) * 0.5);
        assertEquals(implied, viewHeight, 1e-3f, "the height is not the one the angle implies");
        assertEquals(60.0f, camera.fieldOfViewDegrees(), 1e-3f, "the angle did not read back");
    }

    /**
     * A parallel view's height stays inside the range the camera can draw.
     *
     * <p>A parallel projection's matrix is built straight from the height, so a height of zero — or one
     * far larger than the scene — produces a matrix that maps everything to a line or to nothing, and the
     * viewport goes black with no gesture that brings it back.</p>
     */
    @Test
    void aParallelViewNeverGetsAHeightItCannotDraw() {
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 10.0f);
        camera.useOrthographicKeepingScale();

        for (float degrees : new float[] {Projection.MINIMUM_FIELD_OF_VIEW_DEGREES,
                Projection.MAXIMUM_FIELD_OF_VIEW_DEGREES}) {
            camera.setFieldOfViewDegrees(degrees);
            if (!(camera.projection() instanceof Projection.Orthographic(float viewHeight))) {
                throw new AssertionError("the projection changed kind");
            }
            assertTrue(viewHeight > 0.0f && Float.isFinite(viewHeight),
                    "the height at " + degrees + " degrees cannot be drawn");
            assertTrue(Float.isFinite(camera.projectionMatrix(new Matrix4f(), 1.6f).m00()),
                    "the projection matrix at " + degrees + " degrees is not usable");
        }
    }

    /**
     * An angle the camera would not draw is refused rather than quietly accepted.
     *
     * <p>A zero or negative angle produces a degenerate matrix, and a control panel that clamps to the
     * documented range needs something to clamp against.</p>
     */
    @Test
    void anAngleOutsideTheRangeIsRefused() {
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 10.0f);
        for (float degrees : new float[] {0.0f, -5.0f, Projection.MAXIMUM_FIELD_OF_VIEW_DEGREES + 1.0f}) {
            assertThrows(IllegalArgumentException.class, () -> camera.setFieldOfViewDegrees(degrees),
                    "the camera accepted " + degrees + " degrees");
        }
        assertEquals(Camera.FIELD_OF_VIEW_DEGREES, camera.fieldOfViewDegrees(), 1e-4f,
                "a refused angle still changed the camera");
    }

    /**
     * Going back to a perspective view keeps the picture the size the parallel one had.
     *
     * <p>The angle is derived from the height in force, so the eye does not move and the same height is
     * framed by construction. Asking twice must not repeat the conversion: it is a one-off, and replaying
     * it would grow or shrink the part every time the host restated its choice.</p>
     */
    @Test
    void goingBackToAPerspectiveViewKeepsThePictureTheSameSize() {
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 10.0f);
        camera.useOrthographicKeepingScale();
        float height = ((Projection.Orthographic) camera.projection()).viewHeight();
        float distance = camera.distance();

        camera.usePerspectiveKeepingScale();

        if (camera.projection() instanceof Projection.Orthographic) {
            throw new AssertionError("the switch back to perspective did not happen");
        }
        assertEquals(distance, camera.distance(), 1e-3f, "the switch moved the eye");
        float framed = 2.0f * camera.distance()
                * (float) Math.tan(Math.toRadians(camera.fieldOfViewDegrees()) * 0.5);
        assertEquals(height, framed, 1e-2f, "the switch resized the picture");

        camera.setFieldOfViewDegrees(Projection.MAXIMUM_FIELD_OF_VIEW_DEGREES);
        float after = camera.worldUnitsPerPixel(600.0f);
        camera.usePerspectiveKeepingScale();
        assertEquals(after, camera.worldUnitsPerPixel(600.0f), 1e-3f,
                "asking for perspective again changed the picture");
    }

    /**
     * A depth range measured only against the camera's distance is the wrong shape for a model. Zoomed
     * in, the distance shrinks to the size of the detail being inspected while the rest of the part is
     * still in the picture, so the far plane stops short of the geometry behind the pivot and the back
     * half of the part disappears the moment the view is turned. While the eye is outside the enclosing
     * box, both planes have to stay outside it.
     */
    @Test
    void zoomingInKeepsTheWholeSceneBetweenThePlanes() {
        float extent = 100.0f;
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, extent);

        for (int step = 0; step < 10; step++) {
            camera.zoomBy(0.8f);
            float distance = camera.distance();
            if (distance <= extent) {
                break;
            }
            // The box's reach along the view axis is never more than its longest side, so the nearest
            // face is at least one extent short of the pivot and the furthest is at most one extent
            // past it. The plane may tuck in towards that face, but never past it.
            assertTrue(camera.nearDistance() <= distance - reachTowardsViewer(camera, extent, extent, extent),
                    "the near plane cut into the scene at a distance of " + distance);
            assertTrue(camera.farDistance() >= distance + extent,
                    "the far plane stopped short of the scene at a distance of " + distance);
        }
    }

    /**
     * Once the eye has moved among the geometry no plane can avoid cutting something, but the range
     * still has to stay finite and ordered - a far plane derived from a distance alone can end up in
     * front of the near plane at the closest zoom.
     */
    @Test
    void theDepthRangeSurvivesTheClosestZoom() {
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 100.0f);
        for (int step = 0; step < 12; step++) {
            camera.zoomBy(0.5f);
        }

        float near = camera.nearDistance();
        float far = camera.farDistance();
        assertTrue(near > 0.0f && Float.isFinite(near), "the near plane collapsed at the closest zoom");
        assertTrue(far > near && Float.isFinite(far), "the depth range collapsed at the closest zoom");
    }

    /**
     * A thin assembly fitted to the window leaves the eye several extents away from its nearest
     * surface. A near plane a fixed fraction of that distance sits in the empty air well in front of
     * the part, and the little precision left over is shared by every surface of the part, which shows
     * up as surfaces flickering over each other while the view turns. The plane has to follow the box.
     */
    @Test
    void theNearPlaneTracksTheNearestGeometryRatherThanTheDistance() {
        // A plate a metre across and a millimetre thick, seen from the default pose.
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 1000.0f, 1000.0f, 1000.0f, 1.0f);
        camera.fitAll(1.6f);

        float distance = camera.distance();
        float near = camera.nearDistance();
        float far = camera.farDistance();
        // The box leans towards the viewer, so the nearest point of the part is that much closer than
        // the pivot. Everything in the empty air in front of it is guaranteed to hold nothing.
        float gap = distance - reachTowardsViewer(camera, 1000.0f, 1000.0f, 1.0f);

        assertTrue(near <= gap, "the near plane cut the nearest corner off: distance " + distance
                + ", near " + near + ", nearest geometry at " + gap);
        assertTrue(near > 0.9f * gap,
                "the near plane left most of the empty air in front of the part: distance " + distance
                        + ", near " + near + ", nearest geometry at " + gap);
        // The whole point of the tighter plane: the depth buffer is spent on the part rather than on
        // the empty air between the eye and it.
        assertTrue(far - near < 0.75f * far, "the depth range is still dominated by empty space: "
                + "near " + near + ", far " + far);
    }

    /**
     * Tucking the plane in must never cut a corner off a box the eye is outside of, at any window shape
     * or orientation. A corner behind the near plane projects to nothing, which is exactly the symptom
     * the tighter plane is meant to avoid.
     */
    @Test
    void aTighterNearPlaneStillLeavesTheFramedBoxInFrontOfIt() {
        for (float aspect : new float[] {0.5f, 1.0f, 2.5f}) {
            for (float[] pose : new float[][] {{0.0f, 0.0f}, {25.0f, -35.0f}, {70.0f, 130.0f}}) {
                for (float[] size : new float[][] {{1000.0f, 1000.0f, 1.0f}, {1.0f, 1000.0f, 1000.0f},
                        {12.0f, 4.0f, 12.0f}}) {
                    Camera camera = new Camera();
                    camera.frame(0.0f, 0.0f, 0.0f, 1000.0f, size[0], size[1], size[2]);
                    camera.rotateBy(pose[0], pose[1]);
                    camera.fitAll(aspect);

                    Matrix4f clip = camera.projectionMatrix(new Matrix4f(), aspect)
                            .mul(camera.viewMatrix(new Matrix4f()));
                    for (int corner = 0; corner < 8; corner++) {
                        float x = ((corner & 1) == 0 ? -size[0] : size[0]) * 0.5f;
                        float y = ((corner & 2) == 0 ? -size[1] : size[1]) * 0.5f;
                        float z = ((corner & 4) == 0 ? -size[2] : size[2]) * 0.5f;
                        org.joml.Vector4f p = clip.transform(new org.joml.Vector4f(x, y, z, 1.0f));
                        assertTrue(p.w > 0.0f, "a corner was cut at aspect " + aspect + " pose "
                                + pose[0] + "," + pose[1] + " size " + size[0] + "," + size[1] + ","
                                + size[2]);
                    }
                }
            }
        }
    }

    /**
     * Panning and cursor-anchored zooming slide the pivot across the scene, so the geometry the camera
     * is looking at is no longer centred on the point it turns about. Both clipping planes are measured
     * against the enclosing box, so a camera that placed them as though the box still sat in front of
     * the pivot cuts the front of the part off — the "clipping planes are too narrow, it clips whenever
     * I turn it" symptom.
     */
    @Test
    void panningKeepsTheWholeSceneBetweenThePlanes() {
        float[] size = {1964.0f, 177.0f, 1377.0f};
        for (float[] pan : new float[][] {{900.0f, 0.0f, 0.0f}, {0.0f, 800.0f, 0.0f},
                {-1500.0f, 0.0f, 600.0f}}) {
            Camera camera = new Camera();
            camera.setFramingMode(FramingMode.MANUAL);
            camera.frame(0.0f, 0.0f, 0.0f, 1964.0f, size[0], size[1], size[2]);
            camera.fitAll(1.6f);
            camera.movePivotBy(pan[0], pan[1], pan[2]);

            for (int turn = 0; turn < 8; turn++) {
                camera.rotateBy(45.0f, 0.0f);
                Matrix4f view = camera.viewMatrix(new Matrix4f());
                float near = camera.nearDistance();
                float far = camera.farDistance();
                String where = " after panning " + pan[0] + "," + pan[1] + "," + pan[2]
                        + " and turning " + (45 * (turn + 1)) + " degrees";
                for (int corner = 0; corner < 8; corner++) {
                    float x = ((corner & 1) == 0 ? -size[0] : size[0]) * 0.5f;
                    float y = ((corner & 2) == 0 ? -size[1] : size[1]) * 0.5f;
                    float z = ((corner & 4) == 0 ? -size[2] : size[2]) * 0.5f;
                    org.joml.Vector3f p = view.transformPosition(new org.joml.Vector3f(x, y, z));
                    float depth = -p.z;
                    assertTrue(depth >= near, "the near plane cut a corner" + where
                            + ": corner at " + depth + ", near " + near);
                    assertTrue(depth <= far, "the far plane stopped short of a corner" + where
                            + ": corner at " + depth + ", far " + far);
                }
            }
        }
    }

    /**
     * A wheel over empty space, or a long pan, leaves the pivot far from the part. Zooming about the
     * pivot then narrows the view onto nothing and the picture goes blank; the only way back is a fit,
     * and a fit that only resized a window around the part while the camera went on looking at the empty
     * spot it was left pointing at would bring nothing back. That is the "I saw it for a second, then it
     * went black and Fit all does not help" symptom.
     */
    @Test
    void fitAllRecoversFromAGestureThatLeftTheCameraLookingAtNothing() {
        float[] size = {1964.0f, 177.0f, 1377.0f};
        for (float[] pan : new float[][] {{900.0f, 0.0f, 0.0f}, {0.0f, 800.0f, 0.0f},
                {-1500.0f, 0.0f, 600.0f}}) {
            for (float aspect : new float[] {0.5f, 1.6f}) {
                Camera camera = new Camera();
                camera.setFramingMode(FramingMode.MANUAL);
                camera.frame(0.0f, 0.0f, 0.0f, 1964.0f, size[0], size[1], size[2]);
                camera.fitAll(aspect);
                camera.movePivotBy(pan[0], pan[1], pan[2]);
                camera.zoomBy(0.25f);

                camera.fitAll(aspect);

                String where = " after panning " + pan[0] + "," + pan[1] + "," + pan[2];
                assertEquals(0.0f, camera.pivotX(), 1e-3f, "a fit left the pivot off the scene" + where);
                assertEquals(0.0f, camera.pivotY(), 1e-3f, "a fit left the pivot off the scene" + where);
                assertEquals(0.0f, camera.pivotZ(), 1e-3f, "a fit left the pivot off the scene" + where);

                Matrix4f clip = camera.projectionMatrix(new Matrix4f(), aspect)
                        .mul(camera.viewMatrix(new Matrix4f()));
                for (int corner = 0; corner < 8; corner++) {
                    float x = ((corner & 1) == 0 ? -size[0] : size[0]) * 0.5f;
                    float y = ((corner & 2) == 0 ? -size[1] : size[1]) * 0.5f;
                    float z = ((corner & 4) == 0 ? -size[2] : size[2]) * 0.5f;
                    org.joml.Vector4f p = clip.transform(new org.joml.Vector4f(x, y, z, 1.0f));
                    assertTrue(p.w > 0.0f, "a corner was cut by the fitted view" + where);
                    assertTrue(Math.abs(p.x) <= p.w && Math.abs(p.y) <= p.w,
                            "a corner was outside the window after a fit" + where + ": corner at "
                                    + p.x / p.w + "," + p.y / p.w);
                }
            }
        }
    }

    /** A scene with no size at all still has to answer with a usable depth range. */
    @Test
    void theNearPlaneStaysUsableOnADegenerateScene() {
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f);

        float near = camera.nearDistance();
        assertTrue(near > 0.0f && Float.isFinite(near), "an unmeasured scene collapsed the near plane");
        assertTrue(camera.farDistance() > near, "an unmeasured scene collapsed the depth range");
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

    /**
     * A fly-to is a fit that also looks at the part, so the pivot has to end up on it. The angles and
     * the scene's scale are untouched: whoever asked to be taken to a part expects to keep the angle
     * they were looking at it from, and a fit that rescaled the scene would change what every later
     * gesture means.
     */
    @Test
    void flyingToASelectionCarriesThePivotOntoIt() {
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 100.0f, 100.0f, 40.0f, 20.0f);
        camera.rotateBy(18.0f, -64.0f);
        float before = camera.zoom();

        camera.focusOn(12.0f, -6.0f, 3.0f, 8.0f, 8.0f, 8.0f, 1.6f);

        assertEquals(12.0f, camera.pivotX());
        assertEquals(-6.0f, camera.pivotY());
        assertEquals(3.0f, camera.pivotZ());
        assertEquals(Camera.DEFAULT_ROTATION_X + 18.0f, camera.rotationX());
        assertEquals(Camera.DEFAULT_ROTATION_Y - 64.0f, camera.rotationY());
        assertEquals(100.0f, camera.extent(), "a fly-to must not rescale the scene");
        assertTrue(camera.zoom() < before, "a fly-to onto a small box has to move in");
    }

    /**
     * The difference between a fly-to and a zoom-to-selection is worth a number: a part far from the
     * old pivot is framed by the wide circle it sweeps as the view turns, so it stays a thumbnail. The
     * fly-to frames the part by its own size instead, which is the whole reason the menu offers both.
     */
    @Test
    void flyingToAnOffCentreSelectionMovesInFurtherThanFittingAroundTheOldPivot() {
        Camera around = new Camera();
        around.frame(0.0f, 0.0f, 0.0f, 100.0f, 100.0f, 40.0f, 20.0f);
        around.fitAround(40.0f, 0.0f, 0.0f, 4.0f, 4.0f, 4.0f, 1.6f);

        Camera flown = new Camera();
        flown.frame(0.0f, 0.0f, 0.0f, 100.0f, 100.0f, 40.0f, 20.0f);
        flown.focusOn(40.0f, 0.0f, 0.0f, 4.0f, 4.0f, 4.0f, 1.6f);

        assertTrue(flown.zoom() < around.zoom(),
                "a fly-to left the part no larger than a fit that kept the old pivot: "
                        + flown.zoom() + " against " + around.zoom());
    }

    /**
     * A fly-to is usually the start of an inspection, so the framing has to survive the orbit that
     * follows it. Checking the corners at several poses and window shapes is what catches a fit that
     * measured the box from the camera's direction at the moment it was made and nowhere else.
     */
    @Test
    void aFlownToSelectionStillFillsTheWindowAfterAnyRotation() {
        for (float[] pose : new float[][] {{0.0f, 0.0f}, {25.0f, -35.0f}, {70.0f, 130.0f}}) {
            for (float aspect : new float[] {0.6f, 1.0f, 2.2f}) {
                Camera camera = new Camera();
                camera.frame(0.0f, 0.0f, 0.0f, 100.0f, 100.0f, 40.0f, 20.0f);
                camera.rotateBy(pose[0], pose[1]);
                camera.focusOn(30.0f, 8.0f, -6.0f, 4.0f, 4.0f, 4.0f, aspect);
                camera.rotateBy(37.0f, -105.0f);

                Matrix4f clip = camera.projectionMatrix(new Matrix4f(), aspect)
                        .mul(camera.viewMatrix(new Matrix4f()));
                for (int corner = 0; corner < 8; corner++) {
                    float x = 30.0f + ((corner & 1) == 0 ? -2.0f : 2.0f);
                    float y = 8.0f + ((corner & 2) == 0 ? -2.0f : 2.0f);
                    float z = -6.0f + ((corner & 4) == 0 ? -2.0f : 2.0f);
                    org.joml.Vector4f p = clip.transform(new org.joml.Vector4f(x, y, z, 1.0f));
                    assertTrue(p.w > 0.0f, "a flown-to selection landed behind the near plane at pose "
                            + pose[0] + "," + pose[1]);
                    assertTrue(Math.abs(p.x) <= p.w && Math.abs(p.y) <= p.w,
                            "corner " + corner + " of a selection flown to at aspect " + aspect + " pose "
                                    + pose[0] + "," + pose[1] + " falls outside the viewport");
                }
            }
        }
    }

    /**
     * A parallel projection has no eye to carry, so a fly-to shrinks the visible world and moves the
     * pivot. The part has to end up in the middle of the picture, which is what the pivot move is for.
     */
    @Test
    void anOrthographicFlightToASelectionShowsJustEnoughWorld() {
        for (float aspect : new float[] {0.6f, 1.0f, 2.2f}) {
            Camera camera = new Camera();
            camera.frame(0.0f, 0.0f, 0.0f, 100.0f, 100.0f, 40.0f, 20.0f);
            camera.setProjection(Projection.orthographic(4000.0f));
            camera.focusOn(30.0f, 8.0f, -6.0f, 4.0f, 4.0f, 4.0f, aspect);

            if (!(camera.projection() instanceof Projection.Orthographic(float viewHeight))) {
                throw new AssertionError("a fly-to must not change the kind of projection");
            }
            assertTrue(viewHeight < 4000.0f, "an orthographic fly-to did not change the view");
            assertTrue(viewHeight > 0.0f);

            Matrix4f clip = camera.projectionMatrix(new Matrix4f(), aspect)
                    .mul(camera.viewMatrix(new Matrix4f()));
            for (int corner = 0; corner < 8; corner++) {
                float x = 30.0f + ((corner & 1) == 0 ? -2.0f : 2.0f);
                float y = 8.0f + ((corner & 2) == 0 ? -2.0f : 2.0f);
                float z = -6.0f + ((corner & 4) == 0 ? -2.0f : 2.0f);
                org.joml.Vector4f p = clip.transform(new org.joml.Vector4f(x, y, z, 1.0f));
                assertEquals(1.0f, p.w, 1e-5f, "a parallel projection must not scale w");
                assertTrue(Math.abs(p.x) <= 1.0f && Math.abs(p.y) <= 1.0f,
                        "corner " + corner + " of a selection flown to at aspect " + aspect
                                + " falls outside the viewport");
            }
        }
    }

    /** A fly-to against a window that does not exist yet must leave the camera alone. */
    @Test
    void flyingToASelectionOnAnUnframedCameraLeavesItAlone() {
        Camera camera = new Camera();
        camera.focusOn(1.0f, 2.0f, 3.0f, 4.0f, 4.0f, 4.0f, 0.0f);
        assertEquals(0.0f, camera.pivotX());
        assertEquals(0.0f, camera.pivotY());
        assertEquals(0.0f, camera.pivotZ());
        assertEquals(Camera.DEFAULT_ZOOM, camera.zoom());
        assertTrue(camera.distance() > 0.0f);
    }

    /**
     * The whole point of a pan: the bit of the part under the cursor follows the cursor. A pivot moved
     * along the wrong axis, or with the wrong sign, still moves the picture, so only measuring the
     * pixel a point lands on catches it. The point is chosen level with the pivot — a point nearer or
     * further away is magnified differently by the perspective, which is a fact about the projection
     * rather than about the pan.
     */
    @Test
    void aPanCarriesThePictureWithTheCursor() {
        for (float[] pose : new float[][] {{0.0f, 0.0f}, {25.0f, -35.0f}, {70.0f, 130.0f}}) {
            for (float[] drag : new float[][] {{40.0f, 0.0f}, {0.0f, 25.0f}, {-18.0f, 31.0f}}) {
                Camera camera = new Camera();
                camera.frame(0.0f, 0.0f, 0.0f, 120.0f, 100.0f, 40.0f, 60.0f);
                camera.rotateBy(pose[0], pose[1]);

                org.joml.Vector3f across = screenRight(camera, 6.0f);

                float[] before = pixelOf(camera, 1000.0f, 700.0f, across.x, across.y, across.z);
                camera.panBy(drag[0], drag[1], 700.0f);
                float[] after = pixelOf(camera, 1000.0f, 700.0f, across.x, across.y, across.z);

                assertEquals(before[0] + drag[0], after[0], 0.02f,
                        "a drag of " + drag[0] + "," + drag[1] + " at pose " + pose[0] + "," + pose[1]
                                + " did not carry the picture with the cursor");
                assertEquals(before[1] + drag[1], after[1], 0.02f,
                        "a drag of " + drag[0] + "," + drag[1] + " at pose " + pose[0] + "," + pose[1]
                                + " did not carry the picture with the cursor");
            }
        }
    }

    /**
     * A pan slides the picture, it never pushes the camera through the scene. The pivot's travel has
     * to lie in the plane the user is looking at and be exactly as long as the drag is worth — a pan
     * that leaked into the depth axis would zoom the picture without the user touching the wheel.
     */
    @Test
    void aPanMovesThePivotInPlaneOnly() {
        for (float[] pose : new float[][] {{0.0f, 0.0f}, {25.0f, -35.0f}, {70.0f, 130.0f}}) {
            Camera camera = new Camera();
            camera.frame(4.0f, -9.0f, 2.0f, 120.0f);
            camera.rotateBy(pose[0], pose[1]);
            float pivotX = camera.pivotX(), pivotY = camera.pivotY(), pivotZ = camera.pivotZ();
            org.joml.Vector3f eye = camera.eye(new org.joml.Vector3f());
            // The axis the camera looks down, from the eye to what it is looking at.
            float towardsX = pivotX - eye.x, towardsY = pivotY - eye.y, towardsZ = pivotZ - eye.z;

            camera.panBy(40.0f, -15.0f, 700.0f);
            float dx = camera.pivotX() - pivotX, dy = camera.pivotY() - pivotY, dz = camera.pivotZ() - pivotZ;

            float travelled = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
            float expected = (float) Math.hypot(40.0, -15.0) * camera.worldUnitsPerPixel(700.0f);
            assertEquals(expected, travelled, 1e-3f, "the pivot slid the wrong distance for the drag");

            float along = Math.abs(dx * towardsX + dy * towardsY + dz * towardsZ) / (float) Math
                    .sqrt(towardsX * towardsX + towardsY * towardsY + towardsZ * towardsZ);
            assertEquals(0.0f, along, 1e-3f, "a pan pushed the camera along its own view axis");
        }
    }

    /**
     * A parallel projection has no eye, so the world a pixel is worth comes out of the visible height
     * alone. If a pan used the distance instead, the same drag would slide a zoomed-in orthographic
     * view by a different amount than a zoomed-out one, which is not how a drawing behaves.
     */
    @Test
    void anOrthographicPanSlidesTheSameWorldAtEveryZoom() {
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 120.0f);
        camera.setProjection(Projection.orthographic(120.0f));
        float perZoom = camera.worldUnitsPerPixel(600.0f);
        assertEquals(0.2f, perZoom, 1e-5f, "a pixel is not the slice of world the visible height implies");

        camera.zoomBy(0.25f);
        assertEquals(0.05f, camera.worldUnitsPerPixel(600.0f), 1e-5f,
                "an orthographic pixel changed size without the visible height changing");

        float pivotX = camera.pivotX();
        float pivotY = camera.pivotY();
        float pivotZ = camera.pivotZ();
        camera.panBy(60.0f, 0.0f, 600.0f);
        float moved = (float) Math.sqrt((camera.pivotX() - pivotX) * (camera.pivotX() - pivotX)
                + (camera.pivotY() - pivotY) * (camera.pivotY() - pivotY)
                + (camera.pivotZ() - pivotZ) * (camera.pivotZ() - pivotZ));
        assertEquals(3.0f, moved, 1e-4f,
                "a 60 pixel drag did not slide the world by the 3 units the visible height implies");
    }

    /** Panning is how a user reaches what is off the edge, so nothing may clamp it. */
    @Test
    void aPanIsNotClamped() {
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 10.0f);
        for (int i = 0; i < 200; i++) {
            camera.panBy(50.0f, 0.0f, 500.0f);
        }
        assertTrue(Math.abs(camera.pivotX()) + Math.abs(camera.pivotY()) + Math.abs(camera.pivotZ()) > 10.0f,
                "a long pan stopped short of the scene's own size");
    }

    /** Without a window there is no pixel size to convert, so a pan must change nothing. */
    @Test
    void panningWithoutAWindowLeavesTheCameraAlone() {
        Camera camera = new Camera();
        camera.frame(1.0f, 2.0f, 3.0f, 10.0f);
        camera.panBy(40.0f, -20.0f, 0.0f);
        assertEquals(1.0f, camera.pivotX());
        assertEquals(2.0f, camera.pivotY());
        assertEquals(3.0f, camera.pivotZ());
    }

    /**
     * A wheel over a part has to zoom onto that part. Zooming about the pivot instead narrows the view
     * onto the middle of the scene's box, which on a hollow assembly is empty: the picture goes blank
     * while the camera is still framed on the scene, and nothing but a fit can bring the geometry back.
     */
    @Test
    void aZoomAboutAPixelKeepsThePictureUnderTheCursor() {
        for (Projection projection : new Projection[] {Projection.perspective(45.0f),
                Projection.orthographic(120.0f)}) {
            for (float[] pose : new float[][] {{0.0f, 0.0f}, {25.0f, -35.0f}, {70.0f, 130.0f}}) {
                for (float factor : new float[] {0.7f, 1.4f}) {
                    Camera camera = new Camera();
                    camera.frame(4.0f, -9.0f, 2.0f, 120.0f, 100.0f, 40.0f, 60.0f);
                    camera.setProjection(projection);
                    camera.rotateBy(pose[0], pose[1]);

                    // A point in the plane the camera is looking at, off to one side of the pivot.
                    org.joml.Vector3f right = screenRight(camera, 30.0f);
                    org.joml.Vector3f up = screenUp(camera).mul(18.0f);
                    float x = camera.pivotX() + right.x + up.x;
                    float y = camera.pivotY() + right.y + up.y;
                    float z = camera.pivotZ() + right.z + up.z;

                    float[] at = pixelOf(camera, 1000.0f, 700.0f, x, y, z);
                    camera.zoomAt(factor, at[0], at[1], 1000.0f, 700.0f);
                    float[] after = pixelOf(camera, 1000.0f, 700.0f, x, y, z);

                    assertEquals(at[0], after[0], 0.05f, "a zoom about a pixel slid the point sideways in "
                            + projection + " at pose " + pose[0] + "," + pose[1]);
                    assertEquals(at[1], after[1], 0.05f, "a zoom about a pixel slid the point up or down in "
                            + projection + " at pose " + pose[0] + "," + pose[1]);
                }
            }
        }
    }

    /** A zoom about the middle of the window is an ordinary zoom: the pivot stays put. */
    @Test
    void aZoomAboutTheMiddleOfTheWindowLeavesThePivotAlone() {
        Camera camera = new Camera();
        camera.frame(4.0f, -9.0f, 2.0f, 120.0f);
        camera.setProjection(Projection.orthographic(120.0f));
        camera.rotateBy(25.0f, -35.0f);

        camera.zoomAt(0.6f, 500.0f, 350.0f, 1000.0f, 700.0f);

        assertEquals(4.0f, camera.pivotX(), 1e-4f);
        assertEquals(-9.0f, camera.pivotY(), 1e-4f);
        assertEquals(2.0f, camera.pivotZ(), 1e-4f);
        assertEquals(72.0f, ((Projection.Orthographic) camera.projection()).viewHeight(), 1e-4f,
                "a zoom about the middle did not scale the visible world");
    }

    /**
     * A parallel view has to keep zooming even when the anchor is off the geometry, but never past the
     * limits a plain zoom uses. A zoom that could shrink the visible height to nothing collapses the
     * projection matrix and the picture goes black for good.
     */
    @Test
    void aZoomAboutAPixelIsStillClampedToTheScene() {
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 200.0f);
        camera.setProjection(Projection.orthographic(200.0f));

        for (int i = 0; i < 60; i++) {
            camera.zoomAt(0.5f, 900.0f, 600.0f, 1000.0f, 700.0f);
        }
        float smallest = 200.0f * OrbitPose.MINIMUM_ZOOM;
        assertEquals(smallest, ((Projection.Orthographic) camera.projection()).viewHeight(), 1e-3f,
                "an anchored orthographic zoom went past the near limit");
        for (int i = 0; i < 120; i++) {
            camera.zoomAt(2.0f, 10.0f, 10.0f, 1000.0f, 700.0f);
        }
        assertEquals(200.0f * OrbitPose.MAXIMUM_ZOOM,
                ((Projection.Orthographic) camera.projection()).viewHeight(), 1e-2f,
                "an anchored orthographic zoom went past the far limit");
    }

    /** Without a window there is nothing to anchor against, but the zoom itself must still happen. */
    @Test
    void zoomingAboutAPixelWithoutAWindowStillZooms() {
        Camera camera = new Camera();
        camera.frame(1.0f, 2.0f, 3.0f, 10.0f);
        camera.setProjection(Projection.orthographic(10.0f));

        camera.zoomAt(0.5f, 400.0f, 300.0f, 800.0f, 0.0f);

        assertEquals(5.0f, ((Projection.Orthographic) camera.projection()).viewHeight(), 1e-5f);
        assertEquals(1.0f, camera.pivotX());
        assertEquals(2.0f, camera.pivotY());
        assertEquals(3.0f, camera.pivotZ());
    }

    /**
     * Where a world point lands on screen, in device pixels of a window {@code width} by
     * {@code height}. The same pair of matrices the renderer hands to the GPU.
     */
    /**
     * The camera's own right axis in world coordinates, scaled to the given length. The view matrix
     * turns world coordinates into camera coordinates, so its columns are the camera's axes written in
     * world coordinates. A point placed with this axis sits at the pivot's depth, which is what makes
     * it usable for measuring how far the picture moved.
     */
    private static org.joml.Vector3f screenRight(Camera camera, float length) {
        org.joml.Matrix4f view = camera.viewMatrix(new org.joml.Matrix4f());
        return new org.joml.Vector3f(view.m00(), view.m10(), view.m20()).normalize().mul(length);
    }

    /** The camera's own up axis in world coordinates — the view matrix's second column. */
    private static org.joml.Vector3f screenUp(Camera camera) {
        org.joml.Matrix4f view = camera.viewMatrix(new org.joml.Matrix4f());
        return new org.joml.Vector3f(view.m01(), view.m11(), view.m21()).normalize();
    }

    /**
     * How far an axis-aligned box of these sizes leans towards the viewer, measured along the view
     * axis from the pivot. The view matrix maps world directions onto camera axes, so its third column
     * is the camera's z axis in world coordinates, and the box's worst corner projects to half the sum
     * of the sizes' magnitudes onto that axis.
     */
    private static float reachTowardsViewer(Camera camera, float sizeX, float sizeY, float sizeZ) {
        org.joml.Matrix4f view = camera.viewMatrix(new org.joml.Matrix4f());
        return 0.5f * (Math.abs(view.m02() * sizeX) + Math.abs(view.m12() * sizeY)
                + Math.abs(view.m22() * sizeZ));
    }

    /**
     * The offset a drag is worth is what lets a viewer move parts with the cursor instead of moving
     * the camera. It has to point the way the cursor goes on screen — right along the picture's right
     * edge, down its bottom edge — and be worth the same world distance a pan of the same drag would
     * be.
     */
    @Test
    void aDragOffsetPointsWhereTheCursorWent() {
        for (float[] pose : new float[][] {{0.0f, 0.0f}, {25.0f, -35.0f}, {70.0f, 130.0f}}) {
            Camera camera = new Camera();
            camera.frame(0.0f, 0.0f, 0.0f, 120.0f);
            camera.rotateBy(pose[0], pose[1]);

            org.joml.Vector3f right = screenRight(camera, 1.0f);
            org.joml.Vector3f up = screenUp(camera);
            float perPixel = camera.worldUnitsPerPixel(700.0f);
            String where = " at pose " + pose[0] + "," + pose[1];

            org.joml.Vector3f sideways = new org.joml.Vector3f();
            camera.planeOffsetBy(30.0f, 0.0f, 700.0f, sideways);
            assertEquals(30.0f * perPixel, sideways.length(), 1e-4f,
                    "a drag is not worth the world the pixel size implies" + where);
            assertEquals(30.0f * perPixel, sideways.dot(right), 1e-4f,
                    "a drag to the right did not follow the picture's right edge" + where);

            org.joml.Vector3f downwards = new org.joml.Vector3f();
            camera.planeOffsetBy(0.0f, 20.0f, 700.0f, downwards);
            assertEquals(-20.0f * perPixel, downwards.dot(up), 1e-4f,
                    "a drag downwards did not follow the picture's bottom edge" + where);
        }
    }

    /** A drag offset is only defined once there is a window to measure pixels in. */
    @Test
    void aDragOffsetWithoutAWindowIsNothing() {
        Camera camera = new Camera();
        camera.frame(1.0f, 2.0f, 3.0f, 10.0f);
        org.joml.Vector3f dest = new org.joml.Vector3f(7.0f, 8.0f, 9.0f);
        camera.planeOffsetBy(40.0f, -20.0f, 0.0f, dest);
        assertEquals(7.0f, dest.x);
        assertEquals(8.0f, dest.y);
        assertEquals(9.0f, dest.z, "a window of no height overwrote the caller's vector");
    }

    /**
     * Moving a part towards the viewer is the one gesture the screen cannot express on its own, so it
     * rides the camera's own view axis. It must point out of the screen, not into it, and be worth the
     * same world a pan of the same length would be.
     */
    @Test
    void towardsTheViewerRidesTheViewAxis() {
        for (float[] pose : new float[][] {{0.0f, 0.0f}, {25.0f, -35.0f}, {70.0f, 130.0f}}) {
            Camera camera = new Camera();
            camera.frame(0.0f, 0.0f, 0.0f, 120.0f);
            camera.rotateBy(pose[0], pose[1]);

            org.joml.Vector3f eye = camera.eye(new org.joml.Vector3f());
            org.joml.Vector3f out = camera.viewDirectionTowardsViewer(new org.joml.Vector3f());
            float fromEye = (eye.x - camera.pivotX()) * out.x + (eye.y - camera.pivotY()) * out.y
                    + (eye.z - camera.pivotZ()) * out.z;
            assertTrue(fromEye > 0.0f,
                    "towards the viewer pointed into the screen at pose " + pose[0] + "," + pose[1]);

            org.joml.Vector3f across = screenRight(camera, 1.0f);
            assertEquals(0.0f, out.dot(across), 1e-5f,
                    "the depth axis was not perpendicular to the picture at pose " + pose[0] + "," + pose[1]);
            assertEquals(0.0f, out.dot(screenUp(camera)), 1e-5f,
                    "the depth axis was not perpendicular to the picture at pose " + pose[0] + "," + pose[1]);
            // The view matrix's third column is the camera's own back axis, which is what "towards the
            // viewer" has to be.
            org.joml.Matrix4f view = camera.viewMatrix(new org.joml.Matrix4f());
            assertEquals(view.m02(), out.x, 1e-5f, "towards the viewer is not the camera's back axis");
            assertEquals(view.m12(), out.y, 1e-5f, "towards the viewer is not the camera's back axis");
            assertEquals(view.m22(), out.z, 1e-5f, "towards the viewer is not the camera's back axis");
        }
    }

    /**
     * A host that stores a camera as an eye, a target and an up vector reads the camera as an offset and
     * writes one back, so the two have to be exact inverses of each other. They are only inverses if the
     * offset's length is the camera's distance: the eye sits on the view axis exactly one distance from
     * the pivot, which is what {@link CameraPose#ofEyeAtUp} turns around again.
     */
    @Test
    void theOffsetFromTheEyeToThePivotIsExactlyTheDistance() {
        for (float[] pose : new float[][] {{25.0f, -35.0f}, {0.0f, 0.0f}, {-40.0f, 120.0f}, {70.0f, 130.0f}}) {
            Camera camera = new Camera();
            camera.frame(2237.0846f, 1048.9082f, 0.0f, 1964.4212f, 1964.4212f, 176.96f, 1376.985f);
            camera.rotateBy(pose[0], pose[1]);
            camera.zoomBy(1.7f);

            org.joml.Vector3f eye = camera.eye(new org.joml.Vector3f());
            float towardsX = camera.pivotX() - eye.x;
            float towardsY = camera.pivotY() - eye.y;
            float towardsZ = camera.pivotZ() - eye.z;
            float length = (float) Math.hypot(Math.hypot(towardsX, towardsY), towardsZ);
            assertEquals(camera.distance(), length, camera.distance() * 1e-4f,
                    "the gap between the eye and the pivot was not the distance at pose " + pose[0] + ","
                            + pose[1]);
            // The host rebuilds the eye as "pivot - offset", so the offset it is handed has to point
            // along the camera's own view axis rather than merely have the right length.
            assertEquals(camera.viewDirectionTowardsViewer(new org.joml.Vector3f()).x(), -towardsX / length,
                    1e-5f, "the offset to the pivot was not along the view axis");
        }
    }

    /**
     * Rebuilding a pose from the eye and target the camera was read at has to leave it exactly where it
     * was, and rebuilding it again has to do the same. A host that re-applies a preset or a saved view
     * on every load runs the round trip over and over, so a rule that only survives one pass is as good
     * as no rule: the second pass is where a distance that is not the camera's own starts compounding.
     */
    @Test
    void aCameraReadAndWrittenBackKeepsItsPoseHoweverOftenTheRoundTripRuns() {
        Camera camera = new Camera();
        camera.frame(2237.0846f, 1048.9082f, 0.0f, 1964.4212f);
        camera.rotateBy(25.658907f, 33.690067f);
        camera.zoomBy(1.7f);
        float distance = camera.distance();
        float pitch = camera.rotationX();
        float yaw = camera.rotationY();

        for (int pass = 0; pass < 3; pass++) {
            org.joml.Vector3f eye = camera.eye(new org.joml.Vector3f());
            camera.setPose(CameraPose.ofEyeAtUp(eye.x, eye.y, eye.z, camera.pivotX(), camera.pivotY(),
                    camera.pivotZ()));
            assertEquals(distance, camera.distance(), distance * 1e-3f,
                    "pass " + pass + " of the round trip moved the camera to " + camera.distance());
            assertEquals(pitch, camera.rotationX(), 1e-3f,
                    "pass " + pass + " of the round trip changed the pitch");
            assertEquals(yaw, camera.rotationY(), 1e-3f,
                    "pass " + pass + " of the round trip changed the yaw");
        }
    }

    /**
     * The reason a host must take the distance from the camera rather than from the offset it was sent.
     * Preset views are usually stored as a direction with some arbitrary length attached, and a host that
     * scales the offset it read by that direction multiplies its own distance on every pass: the eye
     * walks out of the scene and the part shrinks to a dot. Scaling the eye offset scales the distance
     * and leaves the angles alone, which is what makes the hazard worth naming here.
     */
    @Test
    void scalingTheEyeOffsetScalesTheDistanceAndLeavesTheAnglesAlone() {
        Camera camera = new Camera();
        camera.frame(2237.0846f, 1048.9082f, 0.0f, 1964.4212f);
        camera.rotateBy(25.658907f, 33.690067f);
        float distance = camera.distance();
        float pitch = camera.rotationX();
        float yaw = camera.rotationY();

        // The direction out of the screen, from the pivot towards the eye: where the eye already is.
        org.joml.Vector3f towards = camera.viewDirectionTowardsViewer(new org.joml.Vector3f());
        // A preset direction of length 15.5885, which is what a stored view that is not a unit vector
        // hands back.
        float presetLength = 15.5885f;
        float grown = distance * presetLength;
        camera.setPose(CameraPose.ofEyeAtUp(camera.pivotX() + towards.x * grown,
                camera.pivotY() + towards.y * grown, camera.pivotZ() + towards.z * grown,
                camera.pivotX(), camera.pivotY(), camera.pivotZ()));

        assertEquals(pitch, camera.rotationX(), 1e-3f, "a longer offset along the same axis tilted the view");
        assertEquals(yaw, camera.rotationY(), 1e-3f, "a longer offset along the same axis turned the view");
        assertEquals(grown, camera.distance(), grown * 1e-3f, "the offset's length did not become the distance");
    }

    /**
     * The point projection has to be the one the camera's own two matrices describe. Reading the clip
     * matrix's elements in the wrong order turns it into its own transpose: {@code w} then picks up the
     * projection's translation instead of the view depth, and every point in the scene divides down onto
     * the same pixel — a picture in which a box drawn anywhere answers "everything" and one drawn
     * anywhere else answers "nothing". A camera framed on the origin hides that mistake, because the
     * translation column is zero there, so this camera looks at a part a long way from it.
     */
    @Test
    void pointsFarApartProjectToPixelsFarApart() {
        Camera camera = new Camera();
        camera.frame(1869.6222f, -21.873474f, 175.66873f, 3944.9783f, 3944.9783f, 3944.9783f, 1400.0f);
        camera.fitAll(16.0f / 9.0f);

        org.joml.Vector2f mitte = camera.projectPoint(camera.pivotX(), camera.pivotY(), camera.pivotZ(),
                1600, 900, new org.joml.Vector2f());
        assertEquals(800.0f, mitte.x, 1.0f, "the pivot sits in the middle of the picture");
        assertEquals(450.0f, mitte.y, 1.0f, "the pivot sits in the middle of the picture");

        org.joml.Vector3f right = screenRight(camera, 1000.0f);
        org.joml.Vector2f seitlich = camera.projectPoint(camera.pivotX() + right.x,
                camera.pivotY() + right.y, camera.pivotZ() + right.z, 1600, 900, new org.joml.Vector2f());
        assertTrue(Math.abs(seitlich.x - mitte.x) > 100.0f,
                "a point a thousand units to the right lands far from the middle: "
                        + mitte.x + " -> " + seitlich.x);

        org.joml.Vector3f hoch = screenUp(camera).mul(1000.0f);
        org.joml.Vector2f senkrecht = camera.projectPoint(camera.pivotX() + hoch.x,
                camera.pivotY() + hoch.y, camera.pivotZ() + hoch.z, 1600, 900, new org.joml.Vector2f());
        assertTrue(Math.abs(senkrecht.y - mitte.y) > 100.0f,
                "a point a thousand units up lands far from the middle: "
                        + mitte.y + " -> " + senkrecht.y);
    }

    private static float[] pixelOf(Camera camera, float width, float height, float x, float y, float z) {
        Matrix4f clip = camera.projectionMatrix(new Matrix4f(), width / height)
                .mul(camera.viewMatrix(new Matrix4f()));
        org.joml.Vector4f p = clip.transform(new org.joml.Vector4f(x, y, z, 1.0f));
        return new float[] {(p.x / p.w * 0.5f + 0.5f) * width, (1.0f - (p.y / p.w * 0.5f + 0.5f)) * height};
    }
}
