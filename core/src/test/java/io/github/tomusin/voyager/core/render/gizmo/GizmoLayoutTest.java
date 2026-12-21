package io.github.tomusin.voyager.core.render.gizmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.tomusin.voyager.core.BoundingBox;
import io.github.tomusin.voyager.core.hub.RenderScene.Axis;
import io.github.tomusin.voyager.core.hub.RenderScene.InteractionMode;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The shape of the handles a viewer is asked to draw.
 *
 * <p>A gizmo is judged by the hand, not by the eye: a handle that is too small to hit, one that grows
 * past the part it belongs to, or an arrow that points along the wrong axis all read as a broken tool
 * while the code behind them looks perfectly reasonable. The numbers below are the ones the mouse
 * actually depends on.</p>
 */
class GizmoLayoutTest {

    private static final BoundingBox PART = new BoundingBox(-2.0f, -1.0f, 0.0f, 3.0f, 5.0f, 4.0f);

    @Test
    void selectModeAsksForNoHandlesAndAnEmptySelectionHasNone() {
        assertTrue(GizmoLayout.forSelection(PART, InteractionMode.SELECT, 10.0f).handles().isEmpty(),
                "in select mode the mouse picks parts, it does not grab handles");
        assertTrue(GizmoLayout.forSelection(BoundingBox.EMPTY, InteractionMode.TRANSLATE, 10.0f)
                        .handles().isEmpty(),
                "nothing is selected, so there is nowhere to put a gizmo");
    }

    @Test
    void aZeroLengthGizmoIsRefusedRatherThanDrawnAsAPoint() {
        GizmoLayout layout = GizmoLayout.forSelection(PART, InteractionMode.TRANSLATE, 0.0f);
        assertTrue(layout.handles().isEmpty());
        assertEquals(0.0f, layout.laenge());
    }

    @Test
    void translateModeGivesThreeArrowsAndThreePlanes() {
        GizmoLayout layout = GizmoLayout.forSelection(PART, InteractionMode.TRANSLATE, 10.0f);
        assertEquals(6, layout.handles().size());

        for (GizmoHandle arrow : layout.handles().subList(0, 3)) {
            assertEquals(layout.centerX(), arrow.centerX(), 1e-5f);
            assertEquals(layout.centerY(), arrow.centerY(), 1e-5f);
            assertEquals(layout.centerZ(), arrow.centerZ(), 1e-5f);
        }

        assertEquals(List.of(Axis.X, Axis.Y, Axis.Z),
                layout.handles().subList(0, 3).stream().map(GizmoHandle::axis).toList());
        for (GizmoHandle arrow : layout.handles().subList(0, 3)) {
            assertEquals(GizmoHandleType.MOVE_AXIS, arrow.type());
            assertEquals(10.0f, arrow.length(), 1e-4f, "an arrow is as long as the layout says");
            assertTrue(arrow.radius() > 0.0f && arrow.radius() < arrow.length() * 0.2f,
                    "an arrow thinner than it is long is what makes the three of them tellable apart");
        }

        // A plane is pushed away from the middle along its own normal, so it does not hide behind the
        // three arrows crossing the same point.
        for (GizmoHandle plane : layout.handles().subList(3, 6)) {
            assertEquals(GizmoHandleType.MOVE_PLANE, plane.type());
            float abstandX = plane.centerX() - layout.centerX();
            float abstandY = plane.centerY() - layout.centerY();
            float abstandZ = plane.centerZ() - layout.centerZ();
            assertEquals(plane.axis().x() * 3.4f, abstandX, 1e-4f);
            assertEquals(plane.axis().y() * 3.4f, abstandY, 1e-4f);
            assertEquals(plane.axis().z() * 3.4f, abstandZ, 1e-4f);
        }
    }

    @Test
    void aPlaneKnowsBothAxesOfItsOwnPlane() {
        GizmoLayout layout = GizmoLayout.forSelection(PART, InteractionMode.TRANSLATE, 10.0f);
        for (GizmoHandle plane : layout.handles().subList(3, 6)) {
            assertEquals(GizmoHandleType.MOVE_PLANE, plane.type());
            Axis first = plane.planeFirstAxis();
            Axis second = plane.planeSecondAxis();
            assertTrue(first != null && second != null && first != second,
                    "dragging a plane needs the two directions it lies in, not just its normal");
            assertTrue(first != plane.axis() && second != plane.axis(),
                    "a plane never slides along its own normal");
        }
        GizmoHandle arrow = layout.handles().get(0);
        assertNull(arrow.planeFirstAxis(), "only a plane has plane axes");
        assertNull(arrow.planeSecondAxis());
    }

    @Test
    void scaleModeGivesOneCentreCubeAndThreeStaves() {
        GizmoLayout layout = GizmoLayout.forSelection(PART, InteractionMode.SCALE, 10.0f);
        assertEquals(4, layout.handles().size());

        GizmoHandle cube = layout.handles().get(0);
        assertEquals(GizmoHandleType.SCALE_UNIFORM, cube.type());
        assertNull(cube.axis(), "the cube stretches along whichever way the cursor pulls it");
        assertEquals(0.0f, cube.length(), "a cube sits where it is, it does not point anywhere");
        assertTrue(cube.radius() > 0.0f);

        assertEquals(List.of(Axis.X, Axis.Y, Axis.Z),
                layout.handles().subList(1, 4).stream().map(GizmoHandle::axis).toList());
        for (GizmoHandle stave : layout.handles().subList(1, 4)) {
            assertEquals(GizmoHandleType.SCALE_AXIS, stave.type());
            assertEquals(10.0f, stave.length(), 1e-4f);
        }
    }

    @Test
    void theHandlesAreOrderedSoTheFineOnesAreTestedFirst() {
        GizmoLayout layout = GizmoLayout.forSelection(PART, InteractionMode.TRANSLATE, 10.0f);
        for (GizmoHandle handle : layout.handles().subList(0, 3)) {
            assertTrue(handle.type() == GizmoHandleType.MOVE_AXIS);
        }
        for (GizmoHandle handle : layout.handles().subList(3, 6)) {
            assertTrue(handle.type() == GizmoHandleType.MOVE_PLANE);
        }
    }

    @Test
    void aHandleWantsAboutSixtyFourPixelsOnScreen() {
        // 0.25 world units per pixel, a window 400 px tall: 64 px is 16 units.
        assertEquals(16.0f, GizmoLayout.laengeFuer(0.25f, 400, PART), 1e-4f);
    }

    @Test
    void aHandleNeverShrinksBelowHalfTheSelectionItBelongsTo() {
        BoundingBox tiny = new BoundingBox(-0.5f, -0.5f, -0.5f, 0.5f, 0.5f, 0.5f);
        // Zoomed far out, 64 px would be less than a tenth of the part; the part wins.
        float laenge = GizmoLayout.laengeFuer(0.001f, 400, tiny);
        assertEquals(tiny.extent() * 0.45f, laenge, 1e-4f);
    }

    @Test
    void zoomedRightInOnASmallPartTheHandlesKeepTheirPixelSize() {
        // No ceiling on purpose: a part that fills the screen is exactly the case where the handles
        // have to stay the size of a fingertip, or they could not be grabbed at all.
        float laenge = GizmoLayout.laengeFuer(100.0f, 400, PART);
        assertEquals(6400.0f, laenge, 1e-3f);
        assertTrue(laenge > PART.extent(), "bigger than the part, and still the right size on screen");
    }

    @Test
    void withoutAWindowThereIsNoLengthToAskFor() {
        assertEquals(0.0f, GizmoLayout.laengeFuer(0.0f, 400, PART));
        assertEquals(0.0f, GizmoLayout.laengeFuer(0.25f, 0, PART));
        assertEquals(0.0f, GizmoLayout.laengeFuer(Float.NaN, 400, PART));
    }

    @Test
    void withNothingSelectedTheHandleStillFillsTheWantedPixels() {
        // A host that switches to move mode before selecting anything still gets usable handles once
        // it does select, rather than a gizmo sized from an empty box.
        assertEquals(16.0f, GizmoLayout.laengeFuer(0.25f, 400, BoundingBox.EMPTY), 1e-4f);
    }
}
