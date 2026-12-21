package io.github.tomusin.voyager.swt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.swt.ViewerIcons.Glyph;

/**
 * Every glyph has to actually paint something, at the size of the display it was asked for, and hand
 * out the same image when asked twice. A glyph whose drawing code forgets a shape would otherwise
 * silently produce a blank button.
 */
class ViewerIconsTest {

    private static final RGB ACHSE_X = new RGB(242, 66, 66);

    private Display display;
    private Shell shell;
    private ViewerIcons icons;

    @BeforeEach
    void openShell() {
        display = new Display();
        shell = new Shell(display);
        icons = new ViewerIcons(display);
    }

    @AfterEach
    void closeShell() {
        icons.dispose();
        shell.dispose();
        display.dispose();
    }

    @Test
    void everyGlyphPaintsPixels() {
        for (Glyph glyph : Glyph.values()) {
            Image image = icons.image(glyph);
            assertNotNull(image, glyph + " hat kein Bild");
            ImageData data = image.getImageData();
            assertEquals(icons.size(), data.width, glyph + " Breite");
            assertEquals(icons.size(), data.height, glyph + " Höhe");
            assertTrue(painted(data) > 0, glyph + " malt nichts");
        }
    }

    @Test
    void aColouredGlyphIsAlsoPainted() {
        assertTrue(painted(icons.image(Glyph.MOVE, ACHSE_X).getImageData()) > 0);
    }

    @Test
    void theDownArrowIsTheUpArrowTurnedAround() {
        ImageData hoch = icons.image(Glyph.ARROW, ACHSE_X).getImageData();
        ImageData runter = icons.imageDown(Glyph.ARROW, ACHSE_X).getImageData();
        assertEquals(painted(hoch), painted(runter), "beide Pfeile müssen gleich viel Farbe haben");
        // Die Spitze ist die breiteste Zeile eines Pfeils: wo sie liegt, zeigt der Pfeil hin.
        assertTrue(breitesteZeile(hoch) < hoch.height / 2, "der Aufwärtspfeil zeigt nicht nach oben");
        assertTrue(breitesteZeile(runter) > runter.height / 2, "der Abwärtspfeil zeigt nicht nach unten");
    }

    @Test
    void theSameGlyphIsHandedOutTwice() {
        assertSame(icons.image(Glyph.CAMERA), icons.image(Glyph.CAMERA));
        assertSame(icons.image(Glyph.MOVE, ACHSE_X), icons.image(Glyph.MOVE, ACHSE_X));
        assertNotNull(icons.image(Glyph.MOVE, new RGB(1, 2, 3)));
    }

    @Test
    void disposingFreesEveryImage() {
        Image image = icons.image(Glyph.RESET);
        icons.dispose();
        assertTrue(image.isDisposed(), "das Bild wurde nicht freigegeben");
    }

    @Test
    void theAxisColoursMatchTheGizmo() {
        assertEquals(new RGB(242, 66, 66), ViewerIcons.achse('X'));
        assertEquals(new RGB(77, 217, 82), ViewerIcons.achse('Y'));
        assertEquals(new RGB(71, 133, 250), ViewerIcons.achse('Z'));
    }

    private static int painted(ImageData data) {
        int getroffen = 0;
        for (int y = 0; y < data.height; y++) {
            for (int x = 0; x < data.width; x++) {
                if (alpha(data, x, y) > 0) {
                    getroffen++;
                }
            }
        }
        return getroffen;
    }

    /** Die Zeile mit dem meisten Farbanteil - bei einem Pfeil die Zeile seiner Spitze. */
    private static int breitesteZeile(ImageData data) {
        int beste = 0;
        int besteZeile = -1;
        for (int y = 0; y < data.height; y++) {
            int getroffen = filledRow(data, y);
            if (getroffen > beste) {
                beste = getroffen;
                besteZeile = y;
            }
        }
        return besteZeile;
    }

    private static int filledRow(ImageData data, int y) {
        int getroffen = 0;
        for (int x = 0; x < data.width; x++) {
            if (alpha(data, x, y) > 0) {
                getroffen++;
            }
        }
        return getroffen;
    }

    private static int alpha(ImageData data, int x, int y) {
        return data.getAlpha(x, y);
    }
}
