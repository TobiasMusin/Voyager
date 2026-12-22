package io.github.tomusin.voyager.viewer.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

/**
 * Checks the arithmetic of the ground grid: where the plane sits, how far apart the lines are, and
 * how many of them a frame ends up drawing.
 */
class GroundGridTest {

    private static final float EPSILON = 1e-5f;

    /** An ordinary three-quarter view: the way back towards the eye. */
    private static final Vector3f BLICK = new Vector3f(0.3f, 0.6f, 0.75f).normalize();

    @Test
    void theStepIsAPowerOfTwoSizedToTheZoom() {
        // 48 px per cell at 0.2 world units per pixel is 9.6 units; the nearest power of two is 8.
        assertEquals(8.0f, GroundGrid.step(100.0f, 0.2f), EPSILON);
        // Half the zoom halves the raw step, and the power of two follows it.
        assertEquals(4.0f, GroundGrid.step(100.0f, 0.1f), EPSILON);
    }

    @Test
    void theStepOnlyChangesAtPowerOfTwoZoomLevels() {
        // The complaint this answers is a grid that shimmers through a dozen spacings while zooming.
        // Moving the camera a little must leave the step exactly where it was.
        float atDefaultZoom = GroundGrid.step(100.0f, 0.2f);
        for (float zoom = 0.19f; zoom <= 0.21f; zoom += 0.002f) {
            assertEquals(atDefaultZoom, GroundGrid.step(100.0f, zoom), EPSILON,
                    "zoom " + zoom + " changed the grid step");
        }
    }

    @Test
    void aSceneWithoutAMeasurableZoomStillGetsAStep() {
        // Before the first frame is drawn there is no worldUnitsPerPixel at all.
        float step = GroundGrid.step(64.0f, 0.0f);
        assertTrue(step > 0.0f && Float.isFinite(step));
        assertEquals(8.0f, step, EPSILON);
    }

    @Test
    void anAbsurdSceneDoesNotRunTheStepAway() {
        assertTrue(GroundGrid.step(0.0f, 0.0f) > 0.0f);
        assertTrue(GroundGrid.step(Float.MAX_VALUE, Float.MAX_VALUE) <= GroundGrid.MAXIMALER_ABSTAND);
        assertTrue(Float.isFinite(GroundGrid.step(1.0f, Float.MAX_VALUE)));
    }

    @Test
    void thePlaneSitsOnALineBelowThePart() {
        // A part whose bottom is at 3.7 with a step of 4 rests on the line at 0, not at 3.7 and not
        // above itself.
        assertEquals(0.0f, GroundGrid.planeHeight(5.7f, 4.0f, 4.0f), EPSILON);
        assertEquals(-4.0f, GroundGrid.planeHeight(-1.0f, 4.0f, 4.0f), EPSILON);
        // Already on a line: it stays there rather than snapping a whole cell further down.
        assertEquals(8.0f, GroundGrid.planeHeight(10.0f, 4.0f, 4.0f), EPSILON);
    }

    @Test
    void theGridExtendsPastThePartOnEverySide() {
        float step = 4.0f;
        float reach = GroundGrid.halfReach(20.0f, 12.0f, step);
        assertTrue(reach > 10.0f, "the grid must reach past the widest half-footprint");
        assertEquals(10.0f + GroundGrid.RAENDER_ZELLEN * step, reach, EPSILON);
        // An empty scene still gets a floor to look at.
        assertTrue(GroundGrid.halfReach(0.0f, 0.0f, step) > 0.0f);
    }

    @Test
    void theVerticesComeInWholeLinesOfPositionThenColour() {
        float[] vertices = GroundGrid.vertices(0.0f, 0.0f, 0.0f, 10.0f, 4.0f, 20.0f);
        assertTrue(vertices.length > 0);
        assertEquals(0, vertices.length % (2 * GroundGrid.FLOATS_PER_VERTEX),
                "a line needs two vertices");
    }

    @Test
    void everyGridLineLiesOnThePlane() {
        float plane = -2.0f;
        float[] vertices = GroundGrid.vertices(3.0f, plane, -5.0f, 10.0f, 4.0f, 24.0f);
        // The raster is the floor; the axes stand up out of it separately.
        int linien = vertices.length / (2 * GroundGrid.FLOATS_PER_VERTEX);
        for (int line = 0; line < linien; line++) {
            int at = line * 2 * GroundGrid.FLOATS_PER_VERTEX;
            assertEquals(plane, vertices[at + 1], EPSILON, "line " + line + " left the plane");
            assertEquals(plane, vertices[at + GroundGrid.FLOATS_PER_VERTEX + 1], EPSILON);
        }
    }

    @Test
    void theLinesFallOnWholeMultiplesOfTheStepFromTheOrigin() {
        // The grid is a ruler: it has to agree with the coordinates a CAD author typed, which is why
        // it is anchored to the world origin and not to the middle of the part.
        float step = 4.0f;
        float[] vertices = GroundGrid.vertices(6.0f, 0.0f, 0.0f, 8.0f, step, 30.0f);
        for (int at = 0; at < vertices.length; at += GroundGrid.FLOATS_PER_VERTEX) {
            float x = vertices[at];
            float z = vertices[at + 2];
            assertTrue(onAGridLine(x, step) || onAGridLine(z, step),
                    "vertex (" + x + ", " + z + ") is between two lines");
        }
    }

    private static boolean onAGridLine(float value, float step) {
        return Math.abs(value / step - Math.rint(value / step)) < 1e-3;
    }

    /**
     * The raster leaves the axis positions empty.
     *
     * <p>The grid is drawn with the depth test on, so two lines at the same depth mean one of them is
     * thrown away — and which one wins is the driver's choice. That is how the coloured axes vanished
     * without a trace: the grey line on x=0 and the red axis on x=0 are the same line, and the axis lost.
     * A gap in the raster is the fix that does not depend on draw order.</p>
     */
    @Test
    void theRasterLeavesAGapWhereTheAxesRun() {
        float[] vertices = GroundGrid.vertices(0.0f, 0.0f, 0.0f, 10.0f, 4.0f, 20.0f);
        int linien = vertices.length / (2 * GroundGrid.FLOATS_PER_VERTEX);
        assertTrue(linien > 4, "there was barely a raster to test");
        for (int line = 0; line < linien; line++) {
            int at = line * 2 * GroundGrid.FLOATS_PER_VERTEX;
            int other = at + GroundGrid.FLOATS_PER_VERTEX;
            boolean parallelToZ = Math.abs(vertices[at] - vertices[other]) < EPSILON;
            if (parallelToZ) {
                assertNotEquals(0.0f, vertices[at], EPSILON, "a raster line sits on the z axis");
            } else {
                assertNotEquals(0.0f, vertices[at + 2], EPSILON, "a raster line sits on the x axis");
            }
        }
    }

    /**
     * The three axis bands are the only coloured grid geometry, and each carries its own axis colour.
     *
     * <p>The grid is a ruler, but a ruler with no origin is not much use: the coloured bands say where
     * x=0, z=0 and where up is, and they use the same red/green/blue as the gizmo so one colour means
     * one axis everywhere in the view. The raster stays near-grey so it can never be mistaken for one
     * of them.</p>
     */
    @Test
    void theAxisBandsAreTheOnlyColouredGridGeometry() {
        float[] raster = GroundGrid.vertices(0.0f, 0.0f, 0.0f, 10.0f, 4.0f, 20.0f);
        for (int at = 0; at < raster.length; at += GroundGrid.FLOATS_PER_VERTEX) {
            assertEquals(GroundGrid.RASTER_FARBE[0], raster[at + 3], EPSILON, "a raster line is coloured");
            assertEquals(GroundGrid.RASTER_FARBE[1], raster[at + 4], EPSILON);
            assertEquals(GroundGrid.RASTER_FARBE[2], raster[at + 5], EPSILON);
            assertEquals(GroundGrid.DECKKRAFT_RASTER, raster[at + 6], EPSILON);
        }

        float[] bänder = GroundGrid.axisRibbons(0.0f, 0.0f, 0.0f, 10.0f, 20.0f, 0.1f, BLICK);
        assertEquals(GroundGrid.ACHSEN * 6, bänder.length / GroundGrid.FLOATS_PER_VERTEX,
                "an axis band is two triangles");
        float[][] farben = {GroundGrid.ACHSE_X, GroundGrid.ACHSE_Z, GroundGrid.ACHSE_Y};
        for (int achse = 0; achse < GroundGrid.ACHSEN; achse++) {
            for (int eck = 0; eck < 6; eck++) {
                int at = (achse * 6 + eck) * GroundGrid.FLOATS_PER_VERTEX;
                assertEquals(farben[achse][0], bänder[at + 3], EPSILON, "axis " + achse + " is off-colour");
                assertEquals(farben[achse][1], bänder[at + 4], EPSILON);
                assertEquals(farben[achse][2], bänder[at + 5], EPSILON);
                assertEquals(GroundGrid.DECKKRAFT_ACHSE, bänder[at + 6], EPSILON);
            }
        }
    }

    /**
     * An axis band is as wide in the world as it is meant to be on screen.
     *
     * <p>The width is asked for in device pixels, so the geometry has to be built from the frame's
     * world-units-per-pixel; if the two ever drift apart the axes are either a wall or invisible, and
     * they change with the zoom. The offset between the two long edges of the band is the width, and it
     * is measured here for a band running along x seen from an ordinary three-quarter view.</p>
     */
    @Test
    void anAxisBandIsAsWideAsItIsAskedForInPixels() {
        float worldUnitsPerPixel = 0.2f;
        float halfWidth = GroundGrid.ACHSEN_BREITE_PX * 0.5f * worldUnitsPerPixel;
        float[] bänder = GroundGrid.axisRibbons(0.0f, 0.0f, 0.0f, 10.0f, 20.0f, halfWidth, BLICK);

        // First band is the x axis. Corners 0 and 5 are the two ends of one short edge of it, so the
        // distance between them is the band's width; corners 0 and 4 would be a diagonal of the quad.
        int a = 0;
        int b = 5 * GroundGrid.FLOATS_PER_VERTEX;
        float dx = bänder[a] - bänder[b];
        float dy = bänder[a + 1] - bänder[b + 1];
        float dz = bänder[a + 2] - bänder[b + 2];
        double breite = Math.sqrt((double) dx * dx + (double) dy * dy + (double) dz * dz);
        assertEquals(GroundGrid.ACHSEN_BREITE_PX * worldUnitsPerPixel, (float) breite, 1e-4f,
                "the band is not the asked-for number of pixels wide");

        // And the width is measured across the band, not along it: the offset between the two long edges
        // has to be perpendicular to the axis, or the band is a slanted smear.
        float laengs = bänder[GroundGrid.FLOATS_PER_VERTEX] - bänder[0];
        assertEquals(0.0f, laengs * dx, 1e-4f);
    }

    /**
     * Every band keeps its width, however the camera looks.
     *
     * <p>Looking straight down an axis, the camera-facing offset is the cross product of the axis with
     * itself, which is zero: a naive implementation collapses that band to nothing and the axis
     * disappears whenever the camera lines up with it, reappearing the moment the view tilts — which
     * reads as a rendering glitch rather than a bug in the geometry. All three axes are checked against
     * the view direction that makes them degenerate.</p>
     */
    @Test
    void aBandSeenEndOnStillHasWidth() {
        for (Vector3f blick : new Vector3f[] {
                new Vector3f(0.0f, 0.0f, 1.0f),   // the z axis end-on
                new Vector3f(0.0f, 1.0f, 0.0f),   // the y axis end-on
                new Vector3f(1.0f, 0.0f, 0.0f),   // the x axis end-on
        }) {
            float[] bänder = GroundGrid.axisRibbons(0.0f, 0.0f, 0.0f, 10.0f, 20.0f, 0.1f, blick);
            assertEquals(GroundGrid.ACHSEN * 6 * GroundGrid.FLOATS_PER_VERTEX, bänder.length);
            for (int at = 0; at < bänder.length; at += GroundGrid.FLOATS_PER_VERTEX) {
                assertTrue(Float.isFinite(bänder[at]), "a vertex went non-finite at " + at);
            }
            for (int achse = 0; achse < GroundGrid.ACHSEN; achse++) {
                int eck0 = achse * 6 * GroundGrid.FLOATS_PER_VERTEX;
                int eck5 = eck0 + 5 * GroundGrid.FLOATS_PER_VERTEX;
                float dx = bänder[eck0] - bänder[eck5];
                float dy = bänder[eck0 + 1] - bänder[eck5 + 1];
                float dz = bänder[eck0 + 2] - bänder[eck5 + 2];
                double breite = Math.sqrt((double) dx * dx + (double) dy * dy + (double) dz * dz);
                assertEquals(0.2f, (float) breite, 1e-4f,
                        "the band for axis " + achse + " collapsed for view " + blick);
            }
        }
    }

    @Test
    void anAxisBandNeedsNumbersThatMakeSense() {
        assertEquals(0, GroundGrid.axisRibbons(0.0f, 0.0f, 0.0f, 10.0f, 0.0f, 0.1f, BLICK).length);
        assertEquals(0, GroundGrid.axisRibbons(0.0f, 0.0f, 0.0f, 10.0f, 20.0f, 0.0f, BLICK).length);
        assertEquals(0, GroundGrid.axisRibbons(0.0f, 0.0f, 0.0f, 10.0f, 20.0f, 0.1f, null).length);
        assertEquals(0, GroundGrid.axisRibbons(Float.NaN, 0.0f, 0.0f, 10.0f, 20.0f, 0.1f, BLICK).length);
    }

    @Test
    void aCloseCameraCapsTheWorkInsteadOfTheLook() {
        // A step far smaller than the reach would mean thousands of lines per frame.
        float[] vertices = GroundGrid.vertices(0.0f, 0.0f, 0.0f, 10.0f, 0.001f, 50.0f);
        int lines = vertices.length / (2 * GroundGrid.FLOATS_PER_VERTEX);
        assertTrue(lines <= 2 * GroundGrid.MAXIMALE_LINIEN + 3, "drew " + lines + " lines");
    }

    @Test
    void aStepOrReachThatMakesNoSensePaintsNothing() {
        assertEquals(0, GroundGrid.vertices(0.0f, 0.0f, 0.0f, 10.0f, 0.0f, 20.0f).length);
        assertEquals(0, GroundGrid.vertices(0.0f, 0.0f, 0.0f, 10.0f, -1.0f, 20.0f).length);
        assertEquals(0, GroundGrid.vertices(0.0f, 0.0f, 0.0f, 10.0f, 4.0f, 0.0f).length);
        assertEquals(0, GroundGrid.vertices(Float.NaN, 0.0f, 0.0f, 10.0f, 4.0f, 20.0f).length);
    }

    @Test
    void movingThePartAroundDoesNotMoveTheGridLines() {
        // Same step, same reach, part in a different place: the lines that cross the middle of both
        // views have to be the same lines, or the grid slides under the part while it is dragged.
        float[] a = GroundGrid.vertices(0.0f, 0.0f, 0.0f, 8.0f, 4.0f, 20.0f);
        float[] b = GroundGrid.vertices(0.4f, 0.0f, 0.0f, 8.0f, 4.0f, 20.0f);
        assertTrue(a.length != b.length || sameLines(a, b), "the grid slid with the part");
    }

    private static boolean sameLines(float[] a, float[] b) {
        for (int at = 0; at < Math.min(a.length, b.length); at += GroundGrid.FLOATS_PER_VERTEX) {
            if (Math.abs(a[at] - b[at]) > EPSILON) {
                return false;
            }
        }
        return true;
    }

    @Test
    void theFadeRadiusNeverCollapsesToZero() {
        assertTrue(GroundGrid.fadeRadius(0.0f) > 0.0f);
        assertEquals(20.0f, GroundGrid.fadeRadius(20.0f), EPSILON);
        assertNotEquals(0.0f, GroundGrid.fadeRadius(-5.0f), 0.0f);
    }

    /**
     * The axes run out of the picture rather than ending beside the part.
     *
     * <p>The raster is a ruler and stops a few cells past the part; a coloured band that stops there
     * reads as a bar painted on the floor, and in a picture exported for a report it reads as a stray
     * red line that begins and ends in mid-air. So the reach is measured in the picture's own size and
     * grows with the zoom, while the ruler's reach only ever sets the floor.</p>
     */
    @Test
    void theAxisBandsReachPastTheRasterTheyLieOn() {
        // A 1200x900 view at 0.02 world units per pixel is 24 units wide; 1.5 diagonals is 45 units.
        float reach = GroundGrid.axisReach(20.0f, 1200, 900, 0.02f);
        assertEquals(45.0f, reach, 0.01f, "the bands do not run a diagonal and a half out");
        assertTrue(reach > 20.0f, "the bands stop with the ruler");

        // Zooming in shrinks the world per pixel, so the bands shorten in world units and stay put on
        // screen. Zooming out does the opposite.
        assertTrue(GroundGrid.axisReach(20.0f, 1200, 900, 0.001f) < reach,
                "the bands grew on screen when the camera moved in");
        assertTrue(GroundGrid.axisReach(20.0f, 1200, 900, 0.4f) > reach,
                "the bands shrank on screen when the camera moved out");
    }

    /**
     * A frame with no measurable size, or a reach that makes no sense, must not invent a length.
     *
     * <p>A capture asked for before the first draw has no viewport and no world-units-per-pixel; the
     * bands then fall back to the ruler's reach, which is what the view used to draw, rather than to
     * zero (no axes at all) or to infinity (coordinates the shader cannot hold).</p>
     */
    @Test
    void anUnmeasurableFrameKeepsTheRasterReachForTheAxes() {
        assertEquals(20.0f, GroundGrid.axisReach(20.0f, 0, 0, 0.02f), EPSILON);
        assertEquals(20.0f, GroundGrid.axisReach(20.0f, 1200, 900, 0.0f), EPSILON);
        assertEquals(20.0f, GroundGrid.axisReach(20.0f, 1200, 900, Float.NaN), EPSILON);
        assertTrue(GroundGrid.axisReach(-1.0f, 1200, 900, 0.02f) > 0.0f);
        // A camera pulled absurdly far out must not hand the shader coordinates that lose precision.
        assertTrue(GroundGrid.axisReach(20.0f, 4096, 4096, 1.0e6f) <= GroundGrid.MAXIMALER_ABSTAND);
    }

    /**
     * The bands fade over their own reach, not the ruler's.
     *
     * <p>The fade is what makes the grid's outer edge invisible, and it is measured from the middle of
     * the scene. Reusing the ruler's radius for the bands would fade them out long before they left the
     * picture, which is the same hard-edged stub in softer clothing.</p>
     */
    @Test
    void theAxisBandsFadeOverTheirOwnReach() {
        float reach = GroundGrid.axisReach(20.0f, 1200, 900, 0.02f);
        assertEquals(reach, GroundGrid.axisFadeRadius(reach), EPSILON);
        assertTrue(GroundGrid.axisFadeRadius(reach) > GroundGrid.fadeRadius(20.0f));
        assertTrue(GroundGrid.axisFadeRadius(0.0f) > 0.0f, "the fade collapsed to nothing");
    }

    /**
     * The vertical axis is a band like the other two, so it too has to leave the picture.
     *
     * <p>Its length used to be the part's height, which put a green bar standing on the floor with a
     * visible top end. It now runs at least as far as the bands lying in the floor.</p>
     */
    @Test
    void theVerticalBandRunsAsFarAsTheOnesInTheFloor() {
        float[] bänder = GroundGrid.axisRibbons(0.0f, 0.0f, 0.0f, 4.0f, 45.0f, 0.1f, BLICK);
        int yAchse = 2 * 6 * GroundGrid.FLOATS_PER_VERTEX;
        float höchster = 0.0f;
        for (int eck = 0; eck < 6; eck++) {
            höchster = Math.max(höchster, bänder[yAchse + eck * GroundGrid.FLOATS_PER_VERTEX + 1]);
        }
        assertTrue(höchster >= 45.0f - EPSILON, "the vertical band stopped at " + höchster);
    }
}
