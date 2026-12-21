package io.github.tomusin.voyager.core.plmxml;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.Matrix4x4f;

/**
 * The number lists at the file boundary. The order the file writes is the order the
 * matrices are kept in, so a mistake here puts every part in the wrong place without
 * anything looking obviously broken.
 */
class PlmxmlTransformsTest {

    /** A translation in the file's order: the offsets are the last four numbers. */
    @Test
    void theFilesOrderIsTheStorageOrder() {
        String numbers = "1 0 0 0  0 1 0 0  0 0 1 0  7 8 9 1";
        Matrix4x4f m = PlmxmlTransforms.matrix(numbers);
        assertEquals(Matrix4x4f.translation(7, 8, 9), m);
    }

    /**
     * The numbers a real structure file uses for a shift. Read the other way round, the
     * offsets land in the bottom row and the shift becomes a projection, which is how a handle
     * ends up floating next to the part it belongs to.
     */
    @Test
    void aShiftFromARealFileStaysAShift() {
        Matrix4x4f m = PlmxmlTransforms.matrix(
                "1.0 0.0 0.0 0.0 0.0 1.0 0.0 0.0 0.0 0.0 1.0 0.0"
                        + " 3.3657294536655353 0.2908979999998242 0.24419792938232418 1.0");
        assertEquals(3.3657294f, m.m03(), 1e-6f);
        assertEquals(0.290898f, m.m13(), 1e-6f);
        assertEquals(0.2441979f, m.m23(), 1e-6f);
        // The bottom row of a placement is 0 0 0 1, never the offsets.
        assertEquals(0.0f, m.m30());
        assertEquals(0.0f, m.m31());
        assertEquals(0.0f, m.m32());
        assertEquals(1.0f, m.m33());
    }

    /** A rotation is where the order shows up: the sign flips in the other half. */
    @Test
    void aRotationTurnsTheWayTheFileMeansIt() {
        // Column order for a +90 degree turn about z: x goes to y.
        Matrix4x4f turned = PlmxmlTransforms.matrix("0 1 0 0  -1 0 0 0  0 0 1 0  0 0 0 1");
        assertEquals(Matrix4x4f.rotationZ(90.0f), turned);

        // Reading the same numbers transposed would have turned the part the other way
        // round, which is the difference this codec exists to prevent.
        assertNotEquals(Matrix4x4f.rotationZ(-90.0f), turned);
    }

    /** The attribute spelling: commas, and a trailing comma the schema wants. */
    @Test
    void attributeSpellingHasATrailingComma() {
        String text = PlmxmlTransforms.matrixText(Matrix4x4f.translation(1.5f, -2.0f, 3.0f));
        assertTrue(text.endsWith(","), text);
        // Die Zahl vor dem letzten Komma mitzählen: "split" wirft das leere Stück
        // hinter dem Komma weg.
        assertEquals(16, text.split(",").length, text);
        assertEquals(Matrix4x4f.translation(1.5f, -2.0f, 3.0f), PlmxmlTransforms.matrix(text));
    }

    /** The element-text spelling: spaces, no trailing comma. */
    @Test
    void elementSpellingHasNoTrailingComma() {
        String text = PlmxmlTransforms.matrixTextSpaced(Matrix4x4f.translation(1.5f, -2.0f, 3.0f));
        assertTrue(!text.endsWith(","), text);
        assertEquals(16, text.split("\\s+").length, text);
        assertEquals(Matrix4x4f.translation(1.5f, -2.0f, 3.0f), PlmxmlTransforms.matrix(text));
    }

    /**
     * Files disagree about separators. A split that only handles one of them
     * stops at the first comma and reports sixteen missing numbers.
     */
    @Test
    void separatorsAreTolerant() {
        Matrix4x4f expected = Matrix4x4f.translation(1, 2, 3);
        String commas = "1,0,0,0,0,1,0,0,0,0,1,0,1,2,3,1,";
        String mixed = " 1, 0, 0, 0\n\t0,1,0,0 0 0 1 0 1 2 3 1 , ";
        assertEquals(expected, PlmxmlTransforms.matrix(commas));
        assertEquals(expected, PlmxmlTransforms.matrix(mixed));
    }

    /** A half-read placement would put the part somewhere plausible and quietly wrong. */
    @Test
    void wrongCountOrGarbageIsRefused() {
        PlmxmlParseException shortText = assertThrows(PlmxmlParseException.class,
                () -> PlmxmlTransforms.matrix("1 0 0 0 1 0 0 0 1"));
        assertTrue(shortText.getMessage().contains("16 Zahlen"), shortText.getMessage());
        assertTrue(shortText.getMessage().contains("9"), shortText.getMessage());

        PlmxmlParseException garbage = assertThrows(PlmxmlParseException.class,
                () -> PlmxmlTransforms.matrix("1 0 0 x 0 1 0 0 0 0 1 0 0 0 0 1"));
        assertTrue(garbage.getMessage().contains("x"), garbage.getMessage());

        assertThrows(PlmxmlParseException.class, () -> PlmxmlTransforms.matrix(""));
        assertThrows(PlmxmlParseException.class, () -> PlmxmlTransforms.matrix(null));
    }

    /** A vector may carry more components than asked for; too few is an error. */
    @Test
    void vectorsIgnoreExtraComponents() {
        assertEquals(3, PlmxmlTransforms.vector("1 2 3 4", 3).length);
        assertEquals(2.0f, PlmxmlTransforms.vector("1,2,3,4", 3)[1]);
        assertThrows(PlmxmlParseException.class, () -> PlmxmlTransforms.vector("1 2", 3));
    }

    /**
     * The numbers written back have to read back as the same float, and a plain
     * decimal is what the readers in this ecosystem expect.
     */
    @Test
    void numbersRoundTripWithoutExponents() {
        for (float value : new float[] { 1.0f, -0.0f, 0.1f, 1.0000000000000002f, 1.0e-6f, 1.0e8f,
                Float.MAX_VALUE, 1.0e-10f }) {
            String text = PlmxmlTransforms.real(value);
            assertEquals(value, Float.parseFloat(text), 0.0f, text);
            assertTrue(!text.contains("E"), text);
        }
    }

    /**
     * A number too small for ten decimal places keeps the exponent rather than
     * becoming zero: the value matters more than the spelling.
     */
    @Test
    void aNumberThatCannotBeWrittenPlainlyKeepsItsExponent() {
        String text = PlmxmlTransforms.real(-Float.MIN_VALUE);
        assertEquals(-Float.MIN_VALUE, Float.parseFloat(text), 0.0f, text);
        assertTrue(text.contains("E"), text);
    }

    /** A matrix written and read again is the same matrix, entry for entry. */
    @Test
    void matrixTextRoundTripsExactly() {
        Matrix4x4f placement = Matrix4x4f.translation(0.5f, -0.25f, 125.0f)
                .multiply(Matrix4x4f.rotationX(37.5f));
        assertEquals(placement, PlmxmlTransforms.matrix(PlmxmlTransforms.matrixText(placement)));
        assertEquals(placement, PlmxmlTransforms.matrix(PlmxmlTransforms.matrixTextSpaced(placement)));
    }
}
