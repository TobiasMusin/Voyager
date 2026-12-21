package io.github.tomusin.voyager.viewer.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Checks the arithmetic of the ground grid: where the plane sits, how far apart the lines are, and
 * how many of them a frame ends up drawing.
 */
class GroundGridTest {

    private static final float EPSILON = 1e-5f;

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
        // Every vertex of the raster and of the two flat axes shares the plane height; only the
        // vertical axis, written last, may leave it.
        int flatLines = vertices.length / (2 * GroundGrid.FLOATS_PER_VERTEX) - 1;
        for (int line = 0; line < flatLines; line++) {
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

    @Test
    void theAxisLinesComeLastSoTheyReadOverTheRaster() {
        float[] vertices = GroundGrid.vertices(0.0f, 0.0f, 0.0f, 10.0f, 4.0f, 20.0f);
        int last = vertices.length - GroundGrid.FLOATS_PER_VERTEX;
        // The vertical axis is the only vertex above the plane, and it is the very last one written.
        assertTrue(vertices[last + 1] > 0.0f, "the last vertex should be the top of the y axis");
        assertEquals(0.0f, vertices[last], EPSILON);
        assertEquals(0.0f, vertices[last + 2], EPSILON);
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
}
