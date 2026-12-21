package io.github.tomusin.voyager.viewer.gizmo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.tomusin.voyager.core.BoundingBox;
import io.github.tomusin.voyager.core.hub.RenderScene.InteractionMode;
import io.github.tomusin.voyager.core.render.gizmo.GizmoHandle;
import io.github.tomusin.voyager.core.render.gizmo.GizmoLayout;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The triangles built for the handles.
 *
 * <p>A vertex buffer is one of the places where a mistake is silent: the wrong stride draws a torn
 * shape rather than failing, a NaN coordinate can blank the whole draw, and an empty buffer for a mode
 * that should show handles looks like a gizmo that never appears. All three are checked here without a
 * GL context.</p>
 */
class GizmoGeometryTest {

    private static final BoundingBox PART = new BoundingBox(-2.0f, -1.0f, 0.0f, 3.0f, 5.0f, 4.0f);

    private static final int FLOATS_PER_VERTEX = 10;

    /**
     * A pixel scale with a handle of this layout comfortably wider than the hit test's floor, so the
     * tests below measure the layout's own sizes rather than the floor.
     */
    private static final float WELT_PRO_PIXEL = 0.01f;

    @Test
    void everyModeThatShowsHandlesProducesTriangles() {
        for (InteractionMode mode : InteractionMode.values()) {
            GizmoLayout layout = GizmoLayout.forSelection(PART, mode, 10.0f);
            int floats = GizmoGeometry.interleaved(layout, WELT_PRO_PIXEL).length;
            if (mode == InteractionMode.SELECT) {
                assertEquals(0, floats, "select mode draws no handles");
            } else {
                assertTrue(floats > 0, mode + " asks for handles but nothing was built for them");
            }
        }
    }

    @Test
    void theBufferHoldsWholeVerticesOfTheStrideTheRendererExpects() {
        for (InteractionMode mode : InteractionMode.values()) {
            float[] daten = GizmoGeometry.interleaved(GizmoLayout.forSelection(PART, mode, 10.0f), WELT_PRO_PIXEL);
            assertEquals(0, daten.length % FLOATS_PER_VERTEX,
                    "a partial vertex at the end of the buffer draws garbage");
            assertEquals(daten.length / FLOATS_PER_VERTEX,
                    GizmoGeometry.vertexCount(GizmoLayout.forSelection(PART, mode, 10.0f), WELT_PRO_PIXEL));
        }
    }

    @Test
    void noCoordinateIsEverNotANumber() {
        float[] daten = GizmoGeometry.interleaved(
                GizmoLayout.forSelection(PART, InteractionMode.TRANSLATE, 10.0f), WELT_PRO_PIXEL);
        for (float wert : daten) {
            assertTrue(!Float.isNaN(wert) && !Float.isInfinite(wert),
                    "one NaN vertex can take the whole draw with it");
        }
    }

    /**
     * The X arrow has to reach as far as the length the layout asked for. If the geometry quietly used
     * a different measure, the handle would sit somewhere the hit test is not looking, and the mouse
     * would grab a handle that is not under the cursor.
     */
    @Test
    void theArrowAlongXReachesTheLengthTheLayoutPromised() {
        GizmoLayout layout = GizmoLayout.forSelection(PART, InteractionMode.TRANSLATE, 10.0f);
        float[] daten = GizmoGeometry.interleaved(layout, WELT_PRO_PIXEL);

        float groessteX = -Float.MAX_VALUE;
        for (int i = 0; i + 2 < daten.length; i += FLOATS_PER_VERTEX) {
            groessteX = Math.max(groessteX, daten[i]);
        }
        // Nothing else in the layout reaches further along X than the tip of its arrow: the planes are
        // offset by a third of the length and half a quarter wide, the other arrows stay near the middle.
        assertEquals(layout.centerX() + layout.laenge(), groessteX, 1e-3f);
    }

    /**
     * A move arrow is drawn at least as thick as the hit test lets you grab it.
     *
     * <p>The layout's own thickness is a fraction of the handle length, which is chosen for the handle's
     * <em>length</em> on screen - so an arrow that reads as 64 pixels long is only about 3 pixels wide,
     * while {@link GizmoHitTest} lets a cursor grab 9 pixels around its axis. The user then drags a
     * handle they cannot see. Widening the drawn shaft to the same floor is what makes the grab area and
     * the picture agree.</p>
     */
    @Test
    void aThinArrowIsDrawnAtLeastAsWideAsItIsGrabbable() {
        float laenge = 3.2f; // 64 pixels long on the screen at this scale
        float weltProPixel = 0.05f;
        GizmoLayout full = GizmoLayout.forSelection(PART, InteractionMode.TRANSLATE, laenge);
        GizmoHandle arrow = full.handles().get(0);
        assertTrue(arrow.radius() * GizmoGeometry.SCHAFT_ANTAIL
                        < GizmoHitTest.MINDESTBREITE_PX * 0.5f * weltProPixel,
                "this arrow is meant to be thinner than the grab area, or it proves nothing");

        // One arrow on its own, so the vertices measured below can only be its shaft's.
        GizmoLayout layout = new GizmoLayout(InteractionMode.TRANSLATE, full.centerX(), full.centerY(),
                full.centerZ(), full.laenge(), List.of(arrow));
        float[] daten = GizmoGeometry.interleaved(layout, weltProPixel);

        // The shaft is a cylinder along X, so the vertices at its start stand off the axis by exactly
        // its radius - and the axis is where the hit test measures its 9 pixels of grab width.
        float groessterAbstand = 0.0f;
        for (int i = 0; i + 2 < daten.length; i += FLOATS_PER_VERTEX) {
            if (daten[i] > layout.centerX() + 1e-3f) {
                continue;
            }
            float y = daten[i + 1] - layout.centerY();
            float z = daten[i + 2] - layout.centerZ();
            groessterAbstand = Math.max(groessterAbstand, (float) Math.sqrt(y * y + z * z));
        }
        float halbeGreifbreite = GizmoHitTest.MINDESTBREITE_PX * 0.5f * weltProPixel;
        assertTrue(groessterAbstand + 1e-6f >= halbeGreifbreite,
                "the drawn shaft is " + groessterAbstand + " wide but the cursor grabs "
                        + halbeGreifbreite);
    }

    /**
     * The cone has to cap the arrow: nothing of the shaft may stick out past the head.
     *
     * <p>The shaft used to run all the way to the tip while the cone sat on top of it, so a flat
     * cylinder end poked through the head's base ring and the arrow read as a spike with a collar.
     * Only the cone's apex may reach the tip, and the apex lies on the axis.</p>
     */
    @Test
    void theArrowheadClosesTheArrowInsteadOfCrowningAShaft() {
        GizmoLayout full = GizmoLayout.forSelection(PART, InteractionMode.TRANSLATE, 10.0f);
        GizmoHandle arrow = full.handles().get(0);
        GizmoLayout layout = new GizmoLayout(InteractionMode.TRANSLATE, full.centerX(), full.centerY(),
                full.centerZ(), full.laenge(), List.of(arrow));
        float[] daten = GizmoGeometry.interleaved(layout, WELT_PRO_PIXEL);

        float tip = arrow.tipX();
        float groessterAbstandAmEnde = 0.0f;
        for (int i = 0; i + 2 < daten.length; i += FLOATS_PER_VERTEX) {
            if (daten[i] < tip - 1.0e-4f) {
                continue;
            }
            float y = daten[i + 1] - arrow.centerY();
            float z = daten[i + 2] - arrow.centerZ();
            groessterAbstandAmEnde = Math.max(groessterAbstandAmEnde, (float) Math.sqrt(y * y + z * z));
        }
        assertTrue(groessterAbstandAmEnde < 1.0e-4f,
                "something " + groessterAbstandAmEnde + " wide reaches the tip; the shaft has to stop at "
                        + "the cone's base");
    }

    /**
     * The head must be clearly wider than the shaft it sits on, otherwise the arrow is a rod and the
     * user cannot see where the grabbable head ends.
     */
    @Test
    void theHeadIsClearlyWiderThanTheShaftItCarries() {
        GizmoLayout full = GizmoLayout.forSelection(PART, InteractionMode.TRANSLATE, 10.0f);
        GizmoHandle arrow = full.handles().get(0);
        GizmoLayout layout = new GizmoLayout(InteractionMode.TRANSLATE, full.centerX(), full.centerY(),
                full.centerZ(), full.laenge(), List.of(arrow));
        float[] daten = GizmoGeometry.interleaved(layout, WELT_PRO_PIXEL);

        float halbeGreifbreite = GizmoHitTest.MINDESTBREITE_PX * 0.5f * WELT_PRO_PIXEL;
        float halbeSchaftbreite = Math.max(arrow.radius() * GizmoGeometry.SCHAFT_ANTAIL, halbeGreifbreite);
        float groessterAbstand = 0.0f;
        for (int i = 0; i + 2 < daten.length; i += FLOATS_PER_VERTEX) {
            float y = daten[i + 1] - arrow.centerY();
            float z = daten[i + 2] - arrow.centerZ();
            groessterAbstand = Math.max(groessterAbstand, (float) Math.sqrt(y * y + z * z));
        }
        assertTrue(groessterAbstand > 2.0f * halbeSchaftbreite,
                "the head is " + groessterAbstand + " wide but the shaft is " + halbeSchaftbreite);
    }

    /**
     * The handle the cursor is on is drawn brighter and more solid than the ones it is not on.
     *
     * <p>Without that difference the gizmo gives no answer to "which axis would this drag move", and the
     * user has to guess by trying. The two levels have to be far enough apart to read at a glance, which
     * is what the margin below pins.</p>
     */
    @Test
    void theHandleUnderTheCursorIsPaintedMoreSolidlyThanTheOthers() {
        GizmoLayout full = GizmoLayout.forSelection(PART, InteractionMode.TRANSLATE, 10.0f);
        GizmoHandle arrow = full.handles().get(0);
        GizmoLayout layout = new GizmoLayout(InteractionMode.TRANSLATE, full.centerX(), full.centerY(),
                full.centerZ(), full.laenge(), List.of(arrow));

        float[] idle = GizmoGeometry.interleaved(layout, WELT_PRO_PIXEL, null);
        float[] hovered = GizmoGeometry.interleaved(layout, WELT_PRO_PIXEL, arrow);
        assertTrue(idle.length > 0 && hovered.length > 0, "nothing was built for this handle");
        assertEquals(idle.length, hovered.length, "hovering a handle changed its shape");

        float idleAlpha = idle[ALPHA];
        float hoveredAlpha = hovered[ALPHA];
        assertTrue(hoveredAlpha > idleAlpha + 0.2f,
                "hovered alpha " + hoveredAlpha + " is barely above idle alpha " + idleAlpha);
        assertTrue(hoveredAlpha <= 1.0f && idleAlpha > 0.0f, "an alpha outside what blending can use");
    }

    /**
     * Idle handles are pastel: paler than the hovered one, so the lit handle is the loudest thing in the
     * gizmo rather than one of a dozen equally shouting arrows.
     *
     * <p>Pastel means pushed towards white, so every channel of the idle colour sits at or above the
     * hovered one while the strongest channel gains least - the colour washes out instead of darkening.</p>
     */
    @Test
    void anIdleHandleIsWashedOutComparedToTheLitOne() {
        GizmoLayout full = GizmoLayout.forSelection(PART, InteractionMode.TRANSLATE, 10.0f);
        GizmoHandle xArrow = full.handles().get(0);
        GizmoLayout layout = new GizmoLayout(InteractionMode.TRANSLATE, full.centerX(), full.centerY(),
                full.centerZ(), full.laenge(), List.of(xArrow));

        float[] idle = GizmoGeometry.interleaved(layout, WELT_PRO_PIXEL, null);
        float[] hovered = GizmoGeometry.interleaved(layout, WELT_PRO_PIXEL, xArrow);
        // The X arrow is the red one, so its red channel is the strongest of the three.
        assertTrue(idle[RGB] >= hovered[RGB] && idle[RGB + 1] > hovered[RGB + 1]
                        && idle[RGB + 2] > hovered[RGB + 2],
                "idle rgb " + idle[RGB] + "," + idle[RGB + 1] + "," + idle[RGB + 2]
                        + " is not a paler version of " + hovered[RGB] + "," + hovered[RGB + 1] + ","
                        + hovered[RGB + 2]);
        assertTrue(idle[RGB] - hovered[RGB] < idle[RGB + 1] - hovered[RGB + 1],
                "the strongest channel gained most, so the idle colour is washed out the wrong way");
    }

    /**
     * A hovered handle that is not drawn changes nothing.
     *
     * <p>The cursor's handle is remembered across frames while the gizmo is rebuilt around the selection,
     * so it can describe a grip the current mode no longer offers. Highlighting nothing is the honest
     * answer; highlighting a different grip would light an axis the cursor is nowhere near.</p>
     */
    @Test
    void aHoveredGripThatIsNotDrawnLightsNothingUp() {
        GizmoLayout full = GizmoLayout.forSelection(PART, InteractionMode.TRANSLATE, 10.0f);
        GizmoHandle xArrow = full.handles().get(0);
        GizmoHandle yArrow = full.handles().get(1);
        GizmoLayout layout = new GizmoLayout(InteractionMode.TRANSLATE, full.centerX(), full.centerY(),
                full.centerZ(), full.laenge(), List.of(xArrow));

        float[] idle = GizmoGeometry.interleaved(layout, WELT_PRO_PIXEL, null);
        float[] other = GizmoGeometry.interleaved(layout, WELT_PRO_PIXEL, yArrow);
        for (int i = 0; i < idle.length; i++) {
            assertEquals(idle[i], other[i], 1.0e-6f,
                    "a handle that is not drawn lit up a handle that is");
        }
    }

    /** Offset of the alpha channel inside one vertex. */
    private static final int ALPHA = 9;

    /** Offset of the red channel inside one vertex; green and blue follow. */
    private static final int RGB = 6;

    @Test
    void everyVertexCarriesAUsableNormalAndAVisibleColour() {
        float[] daten = GizmoGeometry.interleaved(
                GizmoLayout.forSelection(PART, InteractionMode.SCALE, 10.0f), WELT_PRO_PIXEL);
        for (int i = 0; i < daten.length; i += FLOATS_PER_VERTEX) {
            float nx = daten[i + 3];
            float ny = daten[i + 4];
            float nz = daten[i + 5];
            float laenge = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
            // The cone's side normals are the average of two ring normals, so a hair under one; a
            // normal far from a unit vector would make the shading wrong or the face vanish.
            assertTrue(laenge > 0.9f && laenge <= 1.001f, "a normal that is not a unit vector: " + laenge);
            assertTrue(daten[i + 9] > 0.0f && daten[i + 9] <= 1.0f, "a handle nobody can see");
        }
    }
}
