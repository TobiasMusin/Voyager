package io.github.tomusin.voyager.viewer.gizmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import io.github.tomusin.voyager.core.BoundingBox;
import io.github.tomusin.voyager.core.hub.RenderScene.Axis;
import io.github.tomusin.voyager.core.hub.RenderScene.InteractionMode;
import io.github.tomusin.voyager.core.render.gizmo.GizmoHandle;
import io.github.tomusin.voyager.core.render.gizmo.GizmoHandleType;
import io.github.tomusin.voyager.core.render.gizmo.GizmoLayout;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

/**
 * Which handle the cursor is over.
 *
 * <p>The hit test is the whole difference between a gizmo you can use and a picture of a gizmo. It is
 * done in screen pixels rather than in the scene, so the questions that matter are the ones a hand
 * asks: is the arrow under the cursor, does the fat plane swallow the thin arrow in front of it, does
 * a handle still answer when the view is turned?</p>
 */
class GizmoHitTestTest {

    private static final int BREITE = 800;
    private static final int HOEHE = 600;
    private static final float EINHEITEN_PRO_PIXEL = 0.05f;

    private static final BoundingBox PART = new BoundingBox(-1.0f, -1.0f, -1.0f, 1.0f, 1.0f, 1.0f);

    /**
     * An orthographic camera looking down −Z at the origin, which puts the scene's X to the right and
     * Y upwards on the screen. The gizmo is at the origin, so its handles land where simple
     * arithmetic says they should.
     */
    private static Matrix4f view() {
        return new Matrix4f().lookAt(0.0f, 0.0f, 10.0f, 0.0f, 0.0f, 0.0f, 0.0f, 1.0f, 0.0f);
    }

    private static Matrix4f projection() {
        return new Matrix4f().ortho(-BREITE * 0.5f * EINHEITEN_PRO_PIXEL, BREITE * 0.5f * EINHEITEN_PRO_PIXEL,
                -HOEHE * 0.5f * EINHEITEN_PRO_PIXEL, HOEHE * 0.5f * EINHEITEN_PRO_PIXEL, -100.0f, 100.0f);
    }

    private static GizmoHandle hit(GizmoLayout layout, float x, float y) {
        return GizmoHitTest.hit(layout, view(), projection(), BREITE, HOEHE, x, y, EINHEITEN_PRO_PIXEL);
    }

    /** Pixels from the middle of the screen, which is where the gizmo sits. */
    private static float mittigX(float worldOffset) {
        return BREITE * 0.5f + worldOffset / EINHEITEN_PRO_PIXEL;
    }

    private static float mittigY(float worldOffset) {
        return HOEHE * 0.5f - worldOffset / EINHEITEN_PRO_PIXEL;
    }

    @Test
    void theArrowAlongXIsGrabbedHalfwayAlongItsLength() {
        GizmoLayout layout = GizmoLayout.forSelection(PART, InteractionMode.TRANSLATE, 4.0f);
        GizmoHandle handle = hit(layout, mittigX(2.0f), mittigY(0.0f));
        assertNotNull(handle, "the cursor is on the X arrow, so the X arrow has to answer");
        assertEquals(GizmoHandleType.MOVE_AXIS, handle.type());
        assertEquals(Axis.X, handle.axis());
    }

    /**
     * A cursor a few pixels beside the thin shaft still grabs the arrow.
     *
     * <p>The shaft is drawn as a thin line now, thinner than the area that grabs it. That is only kind if
     * the grab area stays generous: a user who aims at an arrow and lands three pixels off it means that
     * arrow, and a miss here reads as a gizmo that does not answer.</p>
     */
    @Test
    void aCursorBesideTheThinShaftStillGrabsTheArrow() {
        GizmoLayout layout = GizmoLayout.forSelection(PART, InteractionMode.TRANSLATE, 4.0f);
        for (float pixel : new float[] {1.0f, 2.0f, 3.0f}) {
            GizmoHandle handle = hit(layout, mittigX(2.0f), mittigY(0.0f) + pixel);
            assertNotNull(handle, pixel + " pixels off the X arrow found nothing to grab");
            assertEquals(Axis.X, handle.axis(),
                    pixel + " pixels off the X arrow grabbed " + handle.type() + " " + handle.axis()
                            + " instead");
        }
    }

    @Test
    void theArrowAlongYIsGrabbedHalfwayAlongItsLength() {
        GizmoLayout layout = GizmoLayout.forSelection(PART, InteractionMode.TRANSLATE, 4.0f);
        GizmoHandle handle = hit(layout, mittigX(0.0f), mittigY(2.0f));
        assertNotNull(handle);
        assertEquals(Axis.Y, handle.axis());
    }

    @Test
    void pastTheTipThereIsNothingToGrab() {
        GizmoLayout layout = GizmoLayout.forSelection(PART, InteractionMode.TRANSLATE, 4.0f);
        assertNull(hit(layout, mittigX(9.0f), mittigY(0.0f)),
                "the arrow ends at four units; a handle that reaches past its own tip would swallow the part");
    }

    @Test
    void aThinArrowStillAnswersWhenTheViewIsTurnedSoItPointsAtTheEye() {
        // Looking along X, the X arrow is a dot. A hit test that measured it as a line segment of zero
        // length would leave the user clicking at a handle they can see and missing it.
        GizmoLayout layout = GizmoLayout.forSelection(PART, InteractionMode.TRANSLATE, 4.0f);
        Matrix4f turned = new Matrix4f().lookAt(10.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 1.0f, 0.0f);
        GizmoHandle handle = GizmoHitTest.hit(layout, turned, projection(), BREITE, HOEHE,
                BREITE * 0.5f, HOEHE * 0.5f, EINHEITEN_PRO_PIXEL);
        assertNotNull(handle, "a minimum on-screen width is what keeps a foreshortened handle grabbable");
    }

    @Test
    void theFineArrowWinsOverThePlaneInFrontOfIt() {
        GizmoLayout layout = GizmoLayout.forSelection(PART, InteractionMode.TRANSLATE, 4.0f);
        // The XY plane (normal Z) sits in front of the origin here, and the X arrow crosses it.
        GizmoHandle handle = hit(layout, mittigX(1.6f), mittigY(0.0f));
        assertNotNull(handle);
        assertEquals(GizmoHandleType.MOVE_AXIS, handle.type(),
                "the arrows are listed first on purpose: the plane is the bigger, lazier target");
    }

    @Test
    void thePlaneIsGrabbedWhereNoArrowPasses() {
        GizmoLayout layout = GizmoLayout.forSelection(PART, InteractionMode.TRANSLATE, 4.0f);
        // The XY plane is offset along Z and spans X and Y; a point off both axes is on the plane alone.
        GizmoHandle handle = hit(layout, mittigX(0.9f), mittigY(0.9f));
        assertNotNull(handle, "the plane should answer where it is the only thing under the cursor");
        assertEquals(GizmoHandleType.MOVE_PLANE, handle.type());
        assertEquals(Axis.Z, handle.axis());
    }

    @Test
    void theCentreCubeOfAScaleGizmoIsGrabbedAtTheMiddle() {
        GizmoLayout layout = GizmoLayout.forSelection(PART, InteractionMode.SCALE, 4.0f);
        GizmoHandle handle = hit(layout, BREITE * 0.5f, HOEHE * 0.5f);
        assertNotNull(handle);
        assertEquals(GizmoHandleType.SCALE_UNIFORM, handle.type());
    }

    @Test
    void selectModeNeverGrabsAnything() {
        GizmoLayout layout = GizmoLayout.forSelection(PART, InteractionMode.SELECT, 4.0f);
        assertNull(hit(layout, BREITE * 0.5f, HOEHE * 0.5f));
    }

    @Test
    void withoutAWindowOrAScaleThereIsNoHitToReport() {
        GizmoLayout layout = GizmoLayout.forSelection(PART, InteractionMode.TRANSLATE, 4.0f);
        assertNull(GizmoHitTest.hit(layout, view(), projection(), 0, 0, 1.0f, 1.0f, EINHEITEN_PRO_PIXEL));
        assertNull(GizmoHitTest.hit(layout, view(), projection(), BREITE, HOEHE, 1.0f, 1.0f, 0.0f));
        assertNull(GizmoHitTest.hit(null, view(), projection(), BREITE, HOEHE, 1.0f, 1.0f,
                EINHEITEN_PRO_PIXEL));
    }

    /**
     * The handle the hit test returns has to be one of the layout's own, because the renderer compares
     * the returned handle against {@link GizmoLayout#handles()} before it drags anything.
     */
    @Test
    void theHandleReturnedIsOneOfTheHandlesOnScreen() {
        GizmoLayout layout = GizmoLayout.forSelection(PART, InteractionMode.TRANSLATE, 4.0f);
        GizmoHandle handle = hit(layout, mittigX(2.0f), mittigY(0.0f));
        assertSame(layout.handles().get(0), handle);
    }
}
