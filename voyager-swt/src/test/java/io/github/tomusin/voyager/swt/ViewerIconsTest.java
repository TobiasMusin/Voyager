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
        ImageData ohne = icons.image(Glyph.FIT_ALL).getImageData();
        ImageData mit = icons.image(Glyph.FIT_ALL, "Fit all").getImageData();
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
        assertSame(icons.image(Glyph.FIT_ALL), icons.image(Glyph.FIT_ALL));
        assertSame(icons.image(Glyph.EYE, "Eye"), icons.image(Glyph.EYE, "Eye"));
        assertTrue(icons.image(Glyph.FIT_ALL) != icons.image(Glyph.FIT_ALL, "Fit all"),
                "ein Glyph mit Wort ist ein anderes Bild als ohne");
    }

    /**
     * Die Farbe, die der Nutzer waehlt, sitzt im Bild des Knopfes - nicht in einem extra Kasten
     * daneben. Der Tropfen wird deshalb innen in der gewaehlten Farbe gefuellt und aussen in der
     * Textfarbe umrandet, damit der Knopf genauso aussieht wie seine Nachbarn.
     */
    /**
     * The old reset glyph drew a ring and an arrow head that only touched it at one point, which at
     * this size reads as a triangle that fell off the circle. One piece of ink is the honest check.
     */
    @Test
    void theResetArrowHeadGrowsOutOfTheRing() {
        assertEquals(1, zusammenhaengendeStuecke(icons.image(Glyph.RESET).getImageData()),
                "der Pfeilkopf haengt an der Oeffnung des Rings");
    }

    /**
     * Die eine Aktion, die alles rueckgaengig macht, ist der groesste Knopf ihrer Gruppe: das Kreuz
     * reicht genauso weit wie das Zahnrad neben ihm.
     */
    @Test
    void theDiscardCrossIsAsWideAsTheGearBesideIt() {
        int kreuz = breite(icons.image(Glyph.DISCARD).getImageData());
        int zahnrad = breite(icons.image(Glyph.SETTINGS).getImageData());
        assertTrue(kreuz >= zahnrad * 0.9f, "das Kreuz ist schmaler als das Zahnrad: " + kreuz + " < " + zahnrad);
        assertTrue(kreuz > icons.size() / 2, "das Kreuz fuellt den Knopf nicht aus: " + kreuz);
    }

    /**
     * Der Tropfen sitzt mittig im Bild und laeuft nicht aus dem Rahmen aus. Aus der Ecke geschoben war
     * der Grund, warum der Farbknopf neben seinen Nachbarn schief aussah.
     */
    @Test
    void theDropOfPaintSitsInTheMiddleOfItsPicture() {
        for (Glyph glyph : new Glyph[] { Glyph.DROPLET, Glyph.COLOUR_RESET }) {
            ImageData data = icons.image(glyph).getImageData();
            int[] grenzen = grenzen(data);
            assertTrue(grenzen[0] >= 1, glyph + " klebt am linken Rand");
            assertTrue(Math.abs(grenzen[0] - (data.width - 1 - grenzen[1])) <= 1,
                    glyph + " sitzt nicht mittig: " + grenzen[0] + " und " + (data.width - 1 - grenzen[1]));
            assertTrue(grenzen[2] >= 1, glyph + " klebt am oberen Rand");
            double mitte = schwerpunktX(data, icons.size());
            assertTrue(Math.abs(mitte - (data.width - 1) / 2.0) <= 1.5,
                    glyph + " hat seinen Schwerpunkt bei " + mitte);
        }
    }

    /**
     * Der Materialknopf hat einen eigenen Pastellton - er zeigt die Oberflaeche, nicht nur deren Farbe.
     * Der Ton fuellt die Kugel, die Kontur bleibt Textfarbe.
     */
    @Test
    void theMaterialBallCarriesItsOwnPastelTint() {
        ImageData data = icons.image(Glyph.MATERIAL).getImageData();
        assertTrue(innenFarbe(data, new RGB(190, 215, 240)) > 8, "die Kugel hat keinen Pastellton");
        assertTrue(alpha(data, data.width / 2, (int) (data.height * 0.52f)) > 127, "die Kugel ist hohl");
    }

    /**
     * Die Lider des Auges sind Kurven: eine Viertelinkelhoehe ueber der Mitte ist das Auge noch deutlich
     * breiter als die Haelfte. Gerade Linien - ein Rhombus - haetten dort genau die halbe Breite.
     */
    @Test
    void theEyeIsAnAlmondRatherThanAPolygon() {
        ImageData data = icons.image(Glyph.EYE).getImageData();
        int[] grenzen = grenzen(data);
        int mitte = (grenzen[2] + grenzen[3]) / 2;
        int schulter = mitte - (grenzen[3] - grenzen[2]) / 4;
        int weiteste = spannweite(data, mitte);
        int breitKurzDrueber = spannweite(data, schulter);
        assertTrue(breitKurzDrueber > weiteste * 0.7f,
                "die Lider sind gerade: " + breitKurzDrueber + " gegen " + weiteste);
    }

    /** Wie viele getrennte Stuecke Farbe ein Bild hat. */
    private static int zusammenhaengendeStuecke(ImageData data) {
        boolean[] besucht = new boolean[data.width * data.height];
        java.util.Deque<Integer> rand = new java.util.ArrayDeque<>();
        int stuecke = 0;
        for (int start = 0; start < besucht.length; start++) {
            if (besucht[start] || alpha(data, start % data.width, start / data.width) <= 127) {
                continue;
            }
            stuecke++;
            rand.push(start);
            while (!rand.isEmpty()) {
                int aktuell = rand.pop();
                if (besucht[aktuell]) {
                    continue;
                }
                besucht[aktuell] = true;
                int x = aktuell % data.width;
                int y = aktuell / data.width;
                for (int[] nachbar : new int[][] { { 1, 0 }, { -1, 0 }, { 0, 1 }, { 0, -1 } }) {
                    int nx = x + nachbar[0];
                    int ny = y + nachbar[1];
                    if (nx >= 0 && ny >= 0 && nx < data.width && ny < data.height
                            && !besucht[ny * data.width + nx] && alpha(data, nx, ny) > 127) {
                        rand.push(ny * data.width + nx);
                    }
                }
            }
        }
        return stuecke;
    }

    /** Wie breit der gemalte Teil eines Bildes ist. */
    private static int breite(ImageData data) {
        int[] grenzen = grenzen(data);
        return grenzen[1] - grenzen[0] + 1;
    }

    /** Wie weit die linkeste und die rechteste Farbe einer Zeile auseinanderliegen. */
    private static int spannweite(ImageData data, int y) {
        int links = data.width;
        int rechts = -1;
        for (int x = 0; x < data.width; x++) {
            if (alpha(data, x, y) <= 127) {
                continue;
            }
            links = Math.min(links, x);
            rechts = Math.max(rechts, x);
        }
        return rechts < links ? 0 : rechts - links + 1;
    }

    /** Linkes, rechtes, oberes und unteres Pixel der Kiste um alles Gemalte. */
    private static int[] grenzen(ImageData data) {
        int links = data.width;
        int rechts = -1;
        int oben = data.height;
        int unten = -1;
        for (int y = 0; y < data.height; y++) {
            for (int x = 0; x < data.width; x++) {
                if (alpha(data, x, y) <= 127) {
                    continue;
                }
                links = Math.min(links, x);
                rechts = Math.max(rechts, x);
                oben = Math.min(oben, y);
                unten = Math.max(unten, y);
            }
        }
        return new int[] { links, rechts, oben, unten };
    }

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
