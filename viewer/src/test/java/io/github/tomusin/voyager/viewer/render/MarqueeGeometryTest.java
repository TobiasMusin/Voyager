package io.github.tomusin.voyager.viewer.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The rubber band is drawn from these vertices alone, so the layout is checked here: a wrong stride
 * draws the rectangle in the colour the driver finds at the next offset, and a missing border leaves a
 * band nobody can see against a part of the same shade.
 */
class MarqueeGeometryTest {

    /** Fill plus four border bands, two triangles each. */
    private static final int ERWARTETE_VIELECKE = 5 * 6;

    private static float farbe(float[] daten, int vertex, int komponente) {
        return daten[vertex * MarqueeGeometry.FLOATS_PER_VERTEX + 2 + komponente];
    }

    private static float pixel(float[] daten, int vertex, int achse) {
        return daten[vertex * MarqueeGeometry.FLOATS_PER_VERTEX + achse];
    }

    @Test
    void aRectangleOfAnySizeIsFiveRectanglesOfSixFloats() {
        float[] daten = MarqueeGeometry.interleaved(10.0f, 20.0f, 210.0f, 120.0f, false);
        assertEquals(ERWARTETE_VIELECKE * MarqueeGeometry.FLOATS_PER_VERTEX, daten.length);
        for (int v = 0; v < ERWARTETE_VIELECKE; v++) {
            assertTrue(Float.isFinite(pixel(daten, v, 0)) && Float.isFinite(pixel(daten, v, 1)),
                    "vertex " + v + " holds no usable pixel");
            for (int k = 0; k < 4; k++) {
                float wert = farbe(daten, v, k);
                assertTrue(wert >= 0.0f && wert <= 1.0f, "component " + k + " of vertex " + v);
            }
        }
    }

    @Test
    void theCornersOfTheRectangleAreTheCornersAskedFor() {
        float[] daten = MarqueeGeometry.interleaved(10.0f, 20.0f, 210.0f, 120.0f, false);
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (int v = 0; v < ERWARTETE_VIELECKE; v++) {
            minX = Math.min(minX, pixel(daten, v, 0));
            maxX = Math.max(maxX, pixel(daten, v, 0));
            minY = Math.min(minY, pixel(daten, v, 1));
            maxY = Math.max(maxY, pixel(daten, v, 1));
        }
        assertEquals(10.0f, minX);
        assertEquals(20.0f, minY);
        assertEquals(210.0f, maxX);
        assertEquals(120.0f, maxY);
    }

    @Test
    void theCornersMayBeGivenInTheOtherOrder() {
        float[] vorwaerts = MarqueeGeometry.interleaved(10.0f, 20.0f, 210.0f, 120.0f, true);
        float[] rueckwaerts = MarqueeGeometry.interleaved(210.0f, 120.0f, 10.0f, 20.0f, true);
        assertEquals(vorwaerts.length, rueckwaerts.length);
        for (int i = 0; i < vorwaerts.length; i++) {
            assertEquals(vorwaerts[i], rueckwaerts[i], "float " + i);
        }
    }

    @Test
    void anAdditiveBandIsTintedDifferentlySoAClickCannotBeMistakenForTheOtherOne() {
        float[] normal = MarqueeGeometry.interleaved(0.0f, 0.0f, 50.0f, 50.0f, false);
        float[] hinzu = MarqueeGeometry.interleaved(0.0f, 0.0f, 50.0f, 50.0f, true);
        assertTrue(farbe(normal, 0, 0) < farbe(hinzu, 0, 0),
                "the additive band has to be the warm one");
        assertTrue(farbe(normal, 0, 2) > farbe(hinzu, 0, 2));
    }

    @Test
    void theFillIsSeeThroughWhileTheBorderIsNot() {
        float[] daten = MarqueeGeometry.interleaved(0.0f, 0.0f, 100.0f, 100.0f, false);
        assertEquals(MarqueeGeometry.FUELLUNG_ALPHA, farbe(daten, 0, 3), 1e-6f,
                "the first rectangle is the fill, and it has to let the part show through");
        assertTrue(farbe(daten, 6, 3) > MarqueeGeometry.FUELLUNG_ALPHA,
                "the border has to stay readable over a bright part");
    }

    @Test
    void aRectangleSmallerThanAPixelDrawsNothing() {
        assertEquals(0, MarqueeGeometry.interleaved(10.0f, 10.0f, 10.0f, 10.0f, false).length);
        assertEquals(0, MarqueeGeometry.interleaved(10.0f, 10.0f, 10.5f, 40.0f, false).length);
        assertEquals(0, MarqueeGeometry.interleaved(10.0f, 10.0f, 40.0f, 10.5f, false).length);
    }

    @Test
    void aNarrowRectangleKeepsItsBorderInsideItself() {
        float[] daten = MarqueeGeometry.interleaved(0.0f, 0.0f, 3.0f, 3.0f, false);
        assertEquals(ERWARTETE_VIELECKE * MarqueeGeometry.FLOATS_PER_VERTEX, daten.length);
        // The bands are clamped to half the rectangle, so the top and bottom borders cannot overlap and
        // leave a seam of double-blended colour down the middle. Nothing may escape the rectangle either.
        for (int v = 0; v < ERWARTETE_VIELECKE; v++) {
            assertTrue(pixel(daten, v, 0) >= 0.0f && pixel(daten, v, 0) <= 3.0f, "vertex " + v + " escapes in x");
            assertTrue(pixel(daten, v, 1) >= 0.0f && pixel(daten, v, 1) <= 3.0f, "vertex " + v + " escapes in y");
        }
    }
}
