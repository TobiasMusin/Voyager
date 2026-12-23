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
 * silently produce a blank button. The words painted under the glyphs of the main row have to land
 * under them, not beside them, because that is the only place SWT will put them.
 */
class ViewerIconsTest {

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
    void aCaptionIsPaintedUnderTheGlyph() {
        ImageData ohne = icons.image(Glyph.CAMERA).getImageData();
        ImageData mit = icons.image(Glyph.CAMERA, "Camera").getImageData();
        assertEquals(icons.size(), ohne.height, "ohne Wort ist das Bild so hoch wie der Glyph");
        assertEquals(icons.size() + ViewerIcons.CAPTION_GAP + icons.fontHeight(), mit.height, "Höhe");
        assertTrue(painted(mit) > painted(ohne), "das Wort malt nichts");
        assertTrue(paintedBelow(mit, icons.size()) > 0, "unter dem Glyph ist kein Text");
        assertEquals(paintedBelow(ohne, icons.size()), 0, "ohne Wort ist unten Text");
    }

    @Test
    void aLongCaptionWidensThePicture() {
        ImageData schmal = icons.image(Glyph.EYE, "Eye").getImageData();
        ImageData breit = icons.image(Glyph.EYE, "Discard all").getImageData();
        assertTrue(breit.width > schmal.width, "das Bild wächst nicht mit dem Text");
        assertEquals(breit.height, schmal.height, "die Höhe darf vom Text nicht abhängen");
    }

    @Test
    void aLongCaptionLeavesTheGlyphCentred() {
        ImageData data = icons.image(Glyph.EYE, "Discard all").getImageData();
        assertTrue(data.width > icons.size() + 8, "ohne breiten Text ist Mittigkeit nicht prüfbar");
        double mitte = schwerpunktX(data, icons.size());
        double erwartet = (data.width - 1) / 2.0;
        assertTrue(Math.abs(mitte - erwartet) <= 1.5,
                "der Glyph sitzt bei " + mitte + ", die Bildmitte ist bei " + erwartet);
    }

    @Test
    void theSameGlyphIsHandedOutTwice() {
        assertSame(icons.image(Glyph.CAMERA), icons.image(Glyph.CAMERA));
        assertSame(icons.image(Glyph.EYE, "Eye"), icons.image(Glyph.EYE, "Eye"));
        assertTrue(icons.image(Glyph.CAMERA) != icons.image(Glyph.CAMERA, "Camera"),
                "ein Glyph mit Wort ist ein anderes Bild als ohne");
    }

    /**
     * Die Farbe, die der Nutzer waehlt, sitzt im Bild des Knopfes - nicht in einem extra Kasten
     * daneben. Der Tropfen wird deshalb innen in der gewaehlten Farbe gefuellt und aussen in der
     * Textfarbe umrandet, damit der Knopf genauso aussieht wie seine Nachbarn.
     */
    @Test
    void aColourIsPaintedIntoTheGlyphThatCarriesIt() {
        RGB gewaehlt = new RGB(10, 200, 40);
        ImageData farbig = icons.colourImage(Glyph.DROPLET, "Colour", 0, 0, gewaehlt).getImageData();
        ImageData einfarbig = icons.image(Glyph.DROPLET, "Colour").getImageData();
        assertEquals(einfarbig.width, farbig.width, "ein farbiges Bild ist genauso gross wie ein graues");
        assertEquals(einfarbig.height, farbig.height, "Höhe");
        assertTrue(innenFarbe(farbig, gewaehlt) > 4, "im Tropfen ist keine gewaehlte Farbe");
        assertTrue(innenFarbe(einfarbig, gewaehlt) == 0, "ohne Farbe ist eine Farbe im Bild");
    }

    /** Wie viele Pixel in der Mitte des Glyphs in {@code farbe} gemalt sind. */
    private static int innenFarbe(ImageData data, RGB farbe) {
        int mittig = 0;
        int mitteX = data.width / 2;
        for (int y = data.height / 4; y < data.height / 2; y++) {
            for (int x = mitteX - 3; x <= mitteX + 3; x++) {
                RGB pixel = data.palette.getRGB(data.getPixel(x, y));
                if (Math.abs(pixel.red - farbe.red) <= 2 && Math.abs(pixel.green - farbe.green) <= 2
                        && Math.abs(pixel.blue - farbe.blue) <= 2) {
                    mittig++;
                }
            }
        }
        return mittig;
    }

    @Test
    void disposingFreesEveryImage() {
        Image image = icons.image(Glyph.RESET);
        icons.dispose();
        assertTrue(image.isDisposed(), "das Bild wurde nicht freigegeben");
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

    /**
     * Der waagerechte Schwerpunkt der Farbe in den ersten {@code hoehe} Zeilen - also nur der Glyph,
     * nicht das Wort darunter.
     */
    private static double schwerpunktX(ImageData data, int hoehe) {
        double summe = 0;
        int gewicht = 0;
        for (int y = 0; y < hoehe; y++) {
            for (int x = 0; x < data.width; x++) {
                int a = alpha(data, x, y);
                if (a > 0) {
                    summe += (double) x * a;
                    gewicht += a;
                }
            }
        }
        assertTrue(gewicht > 0, "in den oberen Zeilen ist keine Farbe");
        return summe / gewicht;
    }

    /** Wie viel Farbe unterhalb der {@code hoehe} ersten Zeilen gemalt wird - die Zeile des Wortes. */
    private static int paintedBelow(ImageData data, int hoehe) {
        int getroffen = 0;
        for (int y = hoehe; y < data.height; y++) {
            for (int x = 0; x < data.width; x++) {
                if (alpha(data, x, y) > 0) {
                    getroffen++;
                }
            }
        }
        return getroffen;
    }

    private static int alpha(ImageData data, int x, int y) {
        return data.getAlpha(x, y);
    }
}
