package io.github.tomusin.voyager.viewer.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.render.CameraPose;
import io.github.tomusin.voyager.core.render.FramingMode;
import io.github.tomusin.voyager.core.render.OrbitPose;
import io.github.tomusin.voyager.core.render.Projection;

/**
 * The camera notations are what an embedding host reads and writes, so a notation that does not
 * round-trip loses the view the host saved. The handedness checks below pin the convention the
 * javadoc promises, because a mirrored camera still draws a plausible picture — it just puts the
 * part's left hand on the right, which no test that only checks "is it finite" would catch.
 */
class CameraNotationTest {

    @Test
    void aPoseInSceneUnitsRoundTripsThroughTheCamera() {
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 40.0f, 40.0f, 20.0f, 10.0f);
        camera.setFramingMode(FramingMode.MANUAL);

        CameraPose pose = new CameraPose(7.0f, -3.0f, 11.0f, 65.0f, 18.0f, -122.0f);
        camera.setPose(pose);

        CameraPose back = camera.pose();
        assertEquals(pose.pivotX(), back.pivotX(), 1e-4f);
        assertEquals(pose.pivotY(), back.pivotY(), 1e-4f);
        assertEquals(pose.pivotZ(), back.pivotZ(), 1e-4f);
        assertEquals(pose.distance(), back.distance(), 1e-3f, "the distance did not survive the zoom round trip");
        assertEquals(pose.rotationX(), back.rotationX(), 1e-4f);
        assertEquals(pose.rotationY(), back.rotationY(), 1e-4f);
    }

    @Test
    void anOrbitPoseRoundTripsWithoutKnowingTheSceneUnits() {
        Camera camera = new Camera();
        camera.frame(1.0f, 2.0f, 3.0f, 12.0f);
        camera.rotateBy(15.0f, 200.0f);
        camera.zoomBy(0.4f);

        OrbitPose pose = camera.orbitPose();
        Camera other = new Camera();
        other.frame(1.0f, 2.0f, 3.0f, 12.0f);
        other.setPose(new CameraPose(pose.pivotX(), pose.pivotY(), pose.pivotZ(),
                pose.zoom() * 12.0f, pose.rotationX(), pose.rotationY()));

        assertEquals(pose.rotationX(), other.rotationX(), 1e-4f);
        assertEquals(pose.rotationY(), other.rotationY(), 1e-4f);
        assertEquals(pose.zoom(), other.zoom(), 1e-4f);
        assertEquals(pose.pivotX(), other.pivotX(), 1e-4f);
    }

    /**
     * The whole point of {@link FramingMode#MANUAL}: a host sets a camera, then the scene changes
     * (a node is hidden, an edit lands), and the next draw must not pull the view back to the
     * automatic framing.
     */
    @Test
    void manualFramingKeepsThePivotTheHostSetWhileStillLearningTheSceneSize() {
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 100.0f);
        camera.setFramingMode(FramingMode.MANUAL);
        camera.setPose(new CameraPose(500.0f, 250.0f, -75.0f, 30.0f, 10.0f, 45.0f));

        // A later frame measures a different box: hiding a part moves the centre and shrinks the extent.
        camera.frame(-40.0f, 90.0f, 12.0f, 7.0f, 7.0f, 3.0f, 1.0f);

        assertEquals(500.0f, camera.pivotX(), "manual framing moved the pivot");
        assertEquals(250.0f, camera.pivotY(), "manual framing moved the pivot");
        assertEquals(-75.0f, camera.pivotZ(), "manual framing moved the pivot");
        assertEquals(30.0f, camera.distance(), 1e-3f, "manual framing changed the distance");
        assertEquals(7.0f, camera.extent(), "the camera stopped learning the scene's size");
        assertTrue(camera.nearDistance() > 0.0f && camera.farDistance() > camera.nearDistance(),
                "the depth range has to follow the measured scene, not the stale one");
    }

    @Test
    void autoFramingStillCentresTheCameraOnTheScene() {
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 10.0f);
        camera.frame(4.0f, 5.0f, 6.0f, 10.0f);

        assertEquals(4.0f, camera.pivotX());
        assertEquals(5.0f, camera.pivotY());
        assertEquals(6.0f, camera.pivotZ());
    }

    /**
     * A pose with the eye at or behind the pivot has no view: the near and far planes would cross and
     * the projection would come back degenerate. Rejecting it at the boundary turns a black viewport
     * into an exception that names the number.
     */
    @Test
    void aPoseWithNoDistanceIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new CameraPose(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f));
        assertThrows(IllegalArgumentException.class, () -> new CameraPose(0.0f, 0.0f, 0.0f, -1.0f, 0.0f, 0.0f));
        assertThrows(IllegalArgumentException.class, () -> new CameraPose(0.0f, 0.0f, 0.0f, Float.NaN, 0.0f, 0.0f));
    }

    /**
     * The convention the javadoc promises, checked against a pose built by hand rather than against
     * {@link Camera}'s own maths.
     *
     * <p>At both angles zero, the eye sits on {@code +z} from the pivot looking down {@code -z}, so
     * world {@code +x} lands on the right of the picture and world {@code +y} at the top. A mirrored
     * or flipped camera would still draw a finite, plausible image, so this is the only test that
     * catches a handedness mistake.</p>
     */
    @Test
    void zeroAnglesPutTheEyeOnPlusZWithXRightAndYUp() {
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 10.0f);
        camera.setFramingMode(FramingMode.MANUAL);
        camera.setPose(new CameraPose(0.0f, 0.0f, 0.0f, 20.0f, 0.0f, 0.0f));

        Vector3f eye = camera.eye(new Vector3f());
        assertEquals(0.0f, eye.x, 1e-3f);
        assertEquals(0.0f, eye.y, 1e-3f);
        assertEquals(20.0f, eye.z, 1e-3f, "the eye is not on +z from the pivot");

        Matrix4f clip = camera.projectionMatrix(new Matrix4f(), 1.0f).mul(camera.viewMatrix(new Matrix4f()));
        Vector4f right = clip.transform(new Vector4f(1.0f, 0.0f, 0.0f, 1.0f));
        Vector4f up = clip.transform(new Vector4f(0.0f, 1.0f, 0.0f, 1.0f));
        Vector4f centre = clip.transform(new Vector4f(0.0f, 0.0f, 0.0f, 1.0f));
        assertTrue(right.w > 0.0f && up.w > 0.0f && centre.w > 0.0f, "the points ended up behind the camera");
        assertTrue(right.x / right.w > centre.x / centre.w, "world +x is not on the right of the picture");
        assertTrue(up.y / up.w > centre.y / centre.w, "world +y is not at the top of the picture");
    }

    /**
     * A rotation is a turn of the camera, not of the part: turning the camera 90 degrees about the
     * vertical moves the eye round with it, so it looks in from the other side. Checked against a
     * matrix assembled independently from the same three numbers.
     */
    @Test
    void theViewMatrixIsTheOneItsThreeNumbersDescribe() {
        Camera camera = new Camera();
        camera.frame(2.0f, 3.0f, 4.0f, 10.0f);
        camera.setFramingMode(FramingMode.MANUAL);
        camera.setPose(new CameraPose(2.0f, 3.0f, 4.0f, 10.0f, 30.0f, 90.0f));

        Matrix4f expected = new Matrix4f()
                .identity()
                .translate(0.0f, 0.0f, -10.0f)
                .rotateX((float) Math.toRadians(30.0f))
                .rotateY((float) Math.toRadians(90.0f))
                .translate(-2.0f, -3.0f, -4.0f);
        Matrix4f actual = camera.viewMatrix(new Matrix4f());

        for (int row = 0; row < 4; row++) {
            for (int column = 0; column < 4; column++) {
                assertEquals(expected.get(row, column), actual.get(row, column), 1e-5f,
                        "view element " + row + "," + column + " disagrees with the pose");
            }
        }

        Vector3f eye = camera.eye(new Vector3f());
        Vector3f expectedEye = new Matrix4f(expected).invert().transformPosition(new Vector3f(0.0f, 0.0f, 0.0f));
        assertEquals(expectedEye.x, eye.x, 1e-3f, "the eye is not where the pose says it is");
        assertEquals(expectedEye.y, eye.y, 1e-3f);
        assertEquals(expectedEye.z, eye.z, 1e-3f);
    }

    /**
     * {@link CameraPose}'s own idea of where its eye is has to be the same point the view matrix puts
     * it there. Both are public, and a host can read either: {@link Camera#eye} answers through the
     * matrix, the pose accessors answer through their own trigonometry. If the two disagree on one
     * axis, a view a host reads out of the renderer and writes back in through
     * {@link CameraPose#ofEyeAtUp} comes back mirrored, which looks like a plausible picture of the
     * part's left hand on the right.
     */
    @Test
    void thePoseEyeAccessorsAgreeWithTheViewMatrix() {
        for (float[] angles : new float[][] {{0.0f, 0.0f}, {25.0f, -35.0f}, {-20.0f, 60.0f},
                {90.0f, 0.0f}, {0.0f, 180.0f}, {-70.0f, -170.0f}}) {
            CameraPose pose = new CameraPose(3.0f, -8.0f, 5.0f, 40.0f, angles[0], angles[1]);
            Camera camera = new Camera();
            camera.frame(pose.pivotX(), pose.pivotY(), pose.pivotZ(), 30.0f);
            camera.setFramingMode(FramingMode.MANUAL);
            camera.setPose(pose);

            Vector3f fromMatrix = camera.eye(new Vector3f());
            assertEquals(pose.eyeX(), fromMatrix.x, 1e-3f,
                    "the pose and the view matrix disagree about x at " + angles[0] + "," + angles[1]);
            assertEquals(pose.eyeY(), fromMatrix.y, 1e-3f,
                    "the pose and the view matrix disagree about y at " + angles[0] + "," + angles[1]);
            assertEquals(pose.eyeZ(), fromMatrix.z, 1e-3f,
                    "the pose and the view matrix disagree about z at " + angles[0] + "," + angles[1]);
        }
    }

    /**
     * A host hands over an eye, a target and an up vector; the up is the third thing it cares about,
     * and the turntable has no roll, so the only up the renderer can honour is the one its own angles
     * imply. That up is the second row of the view rotation, and it has to be the direction the eye
     * offset was measured against: world {@code +y} at zero angles.
     */
    @Test
    void theCameraUpIsTheSecondRowOfTheViewRotation() {
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 30.0f);
        camera.setFramingMode(FramingMode.MANUAL);
        camera.setPose(new CameraPose(0.0f, 0.0f, 0.0f, 30.0f, 25.0f, -35.0f));

        Matrix4f view = camera.viewMatrix(new Matrix4f());
        // The view matrix maps world directions onto camera axes, so its rows are the camera's axes
        // in world space: row 1 is the camera's own y axis, which is its up.
        Vector3f up = new Vector3f(view.m01(), view.m11(), view.m21()).normalize();
        Vector3f eye = camera.eye(new Vector3f());

        // The up must be perpendicular to the look direction and must lean towards the side of the
        // world the eye is above, which is what a host comparing an up vector against a preset checks.
        Vector3f towardsEye = eye.sub(new Vector3f(camera.pivotX(), camera.pivotY(), camera.pivotZ()))
                .normalize();
        assertEquals(0.0f, up.dot(towardsEye), 1e-3f, "the camera's up is not perpendicular to its look");
        assertTrue(up.y > 0.0f, "a slight tilt keeps the camera's up close to world +y");
        assertEquals(1.0f, up.length(), 1e-4f);
    }

    /**
     * The pivot is the point that stays put on screen while the camera orbits, so it must project to
     * the middle of the picture whatever the pose. A pivot that drifted would show up as the part
     * sliding sideways during an orbit.
     */
    @Test
    void thePivotAlwaysProjectsToTheCentreOfThePicture() {
        for (float[] pose : new float[][] {{0.0f, 0.0f}, {25.0f, -35.0f}, {-70.0f, 170.0f}, {89.0f, -1.0f}}) {
            Camera camera = new Camera();
            camera.frame(6.0f, -2.0f, 9.0f, 33.0f);
            camera.setFramingMode(FramingMode.MANUAL);
            camera.setPose(new CameraPose(6.0f, -2.0f, 9.0f, 50.0f, pose[0], pose[1]));

            Matrix4f clip = camera.projectionMatrix(new Matrix4f(), 1.6f).mul(camera.viewMatrix(new Matrix4f()));
            Vector4f p = clip.transform(new Vector4f(6.0f, -2.0f, 9.0f, 1.0f));
            assertTrue(p.w > 0.0f, "the pivot fell behind the camera at " + pose[0] + "," + pose[1]);
            assertEquals(0.0f, p.x / p.w, 1e-4f, "the pivot is off centre at " + pose[0] + "," + pose[1]);
            assertEquals(0.0f, p.y / p.w, 1e-4f, "the pivot is off centre at " + pose[0] + "," + pose[1]);
        }
    }

    /**
     * A part matrix from a real scene has to land where the scene says it does. The CoffeeMaker's
     * geometry is placed by its own transform, so the check is that a node's world point survives the
     * camera round trip: the point the scene reports and the point the camera draws must agree.
     */
    @Test
    void aKnownPartMatrixLandsWhereTheCameraSaysItDoes() {
        io.github.tomusin.voyager.core.Matrix4x4f partPlacement = io.github.tomusin.voyager.core.Matrix4x4f
                .translation(120.0f, 0.0f, 0.0f)
                .multiply(io.github.tomusin.voyager.core.Matrix4x4f.rotationZ(90.0f));

        // The part's own +y axis, placed by the transform above: translated, then turned 90 degrees
        // about z, so (0,1,0) becomes (-1,0,0) and lands at (119,0,0).
        float[] placed = place(partPlacement, 0.0f, 1.0f, 0.0f);
        assertEquals(119.0f, placed[0], 1e-4f);
        assertEquals(0.0f, placed[1], 1e-4f);
        assertEquals(0.0f, placed[2], 1e-4f);

        // Framed on that part, the camera must draw the point where the scene puts it. At both angles
        // zero the eye sits on +z, so world +x lands on the right: the point at x=119 belongs to the
        // left of the part's centre at x=120.
        Camera camera = new Camera();
        camera.setFramingMode(FramingMode.MANUAL);
        camera.frame(120.0f, 0.0f, 0.0f, 10.0f);
        camera.setPose(new CameraPose(120.0f, 0.0f, 0.0f, 40.0f, 0.0f, 0.0f));
        Matrix4f clip = camera.projectionMatrix(new Matrix4f(), 1.0f).mul(camera.viewMatrix(new Matrix4f()));

        Vector4f point = clip.transform(new Vector4f(placed[0], placed[1], placed[2], 1.0f));
        Vector4f centre = clip.transform(new Vector4f(120.0f, 0.0f, 0.0f, 1.0f));
        assertTrue(point.w > 0.0f && centre.w > 0.0f);
        assertTrue(point.x / point.w < centre.x / centre.w,
                "the placed point should sit to the left of the part's centre");
        assertEquals(0.0f, point.y / point.w, 1e-4f, "the placed point should stay on the part's height");
    }

    /** Applies a column-major {@code Matrix4x4f} to a point, the way the renderer does. */
    private static float[] place(io.github.tomusin.voyager.core.Matrix4x4f m, float x, float y, float z) {
        float[] s = m.storage();
        return new float[] {
                s[0] * x + s[4] * y + s[8] * z + s[12],
                s[1] * x + s[5] * y + s[9] * z + s[13],
                s[2] * x + s[6] * y + s[10] * z + s[14]};
    }

    /**
     * The roll is the third angle, and it is the one a host naming a camera by an up vector needs. It
     * has to survive the trip in and back out, and it has to be the angle that actually tilts the
     * picture: the camera's up is the second row of the view rotation, so a roll of ninety degrees
     * moves the up onto the camera's own right.
     */
    @Test
    void aRollRoundTripsAndTiltsThePicture() {
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 40.0f);
        camera.setFramingMode(FramingMode.MANUAL);
        camera.setPose(new CameraPose(0.0f, 0.0f, 0.0f, 65.0f, 18.0f, -122.0f, -1.1021f));

        CameraPose back = camera.pose();
        assertEquals(-1.1021f, back.rotationZ(), 1e-4f, "the roll did not survive the round trip");
        assertEquals(-1.1021f, camera.orbitPose().rotationZ(), 1e-4f, "the orbit notation lost the roll");

        Matrix4f view = camera.viewMatrix(new Matrix4f());
        Vector3f up = new Vector3f(view.m01(), view.m11(), view.m21()).normalize();
        Vector3f right = new Vector3f(view.m00(), view.m10(), view.m20()).normalize();

        Camera straight = new Camera();
        straight.frame(0.0f, 0.0f, 0.0f, 40.0f);
        straight.setFramingMode(FramingMode.MANUAL);
        straight.setPose(new CameraPose(0.0f, 0.0f, 0.0f, 65.0f, 18.0f, -122.0f));
        Matrix4f straightView = straight.viewMatrix(new Matrix4f());
        Vector3f straightUp = new Vector3f(straightView.m01(), straightView.m11(), straightView.m21())
                .normalize();
        Vector3f straightRight = new Vector3f(straightView.m00(), straightView.m10(), straightView.m20())
                .normalize();

        // A roll about the viewing axis leaves the line of sight alone and turns the up towards the
        // camera's own right, so the two angles below pin both the direction and the amount.
        assertEquals(0.0f, up.dot(right), 1e-4f, "a rolled camera is no longer square");
        assertEquals(1.0f, up.length(), 1e-4f);
        assertEquals((float) Math.cos(Math.toRadians(-1.1021)), up.dot(straightUp), 1e-4f,
                "the roll tilted the picture by the wrong amount");
        // The rolled up is sin(roll) of the way from the roll-free up towards the roll-free right.
        assertEquals((float) Math.sin(Math.toRadians(-1.1021)), up.dot(straightRight), 1e-4f,
                "the roll tilted the picture the wrong way or about the wrong axis");
    }

    /**
     * Orbiting is a change of where the eye sits; the roll is a change of how the picture is tilted
     * within that view. Dragging the mouse must not quietly undo a roll a host asked for, and it must
     * not be applied about the wrong axis either - the eye has to stay where the two turntable angles
     * put it.
     */
    @Test
    void orbitingLeavesTheRollAlone() {
        Camera camera = new Camera();
        camera.frame(0.0f, 0.0f, 0.0f, 40.0f);
        camera.setFramingMode(FramingMode.MANUAL);
        camera.setPose(new CameraPose(4.0f, 2.0f, -6.0f, 60.0f, 12.0f, 40.0f, -3.5f));

        Vector3f pivot = new Vector3f(camera.pivotX(), camera.pivotY(), camera.pivotZ());
        float before = camera.eye(new Vector3f()).distance(pivot);
        camera.rotateBy(7.0f, 25.0f);

        assertEquals(-3.5f, camera.rotationZ(), 1e-5f, "orbiting changed the roll");
        assertEquals(19.0f, camera.rotationX(), 1e-5f);
        assertEquals(65.0f, camera.rotationY(), 1e-5f);
        assertEquals(60.0f, before, 1e-3f, "the pose did not put the eye where it said");
        assertEquals(before, camera.eye(new Vector3f()).distance(pivot), 1e-3f,
                "the eye did not stay on the same sphere");
    }

    /**
     * The roll belongs to the camera, not to the pose notation, so a camera copied for a hit test has
     * to answer with the same picture. A copy that dropped the roll would report a part under the
     * cursor that is not the part drawn there.
     */
    @Test
    void aCopiedCameraKeepsTheRoll() {
        Camera camera = new Camera();
        camera.frame(1.0f, 2.0f, 3.0f, 12.0f);
        camera.setFramingMode(FramingMode.MANUAL);
        camera.setPose(new CameraPose(1.0f, 2.0f, 3.0f, 30.0f, 5.0f, 9.0f, 2.25f));

        Camera copy = new Camera();
        copy.copyFrom(camera);
        assertEquals(camera.rotationZ(), copy.rotationZ(), 1e-6f);
        assertEquals(camera.viewMatrix(new Matrix4f()).m01(), copy.viewMatrix(new Matrix4f()).m01(), 1e-6f);
    }

    @Test
    void aProjectionCarriesItsOwnKind() {
        Projection perspective = Projection.perspective(60.0f);
        Projection ortho = Projection.orthographic(25.0f);

        if (perspective instanceof Projection.Perspective(float fov)) {
            assertEquals(60.0f, fov);
        } else {
            fail("perspective(60) should be a Perspective");
        }
        if (ortho instanceof Projection.Orthographic(float height)) {
            assertEquals(25.0f, height);
        } else {
            fail("orthographic(25) should be an Orthographic");
        }

        assertThrows(IllegalArgumentException.class, () -> Projection.orthographic(0.0f));
        assertThrows(IllegalArgumentException.class, () -> Projection.perspective(0.0f));
        assertThrows(IllegalArgumentException.class, () -> Projection.perspective(180.0f));
    }

    /** A host that never mentions the camera must get today's behaviour, unchanged. */
    @Test
    void framingDefaultsToAutoAndPerspective() {
        Camera camera = new Camera();
        assertEquals(FramingMode.AUTO, camera.framingMode());
        if (camera.projection() instanceof Projection.Perspective(float fov)) {
            assertEquals(Camera.FIELD_OF_VIEW_DEGREES, fov);
        } else {
            fail("a fresh camera should be perspective");
        }
    }
}
