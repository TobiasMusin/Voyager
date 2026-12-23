package io.github.tomusin.voyager.swt;

import java.util.LinkedHashMap;
import java.util.Map;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Device;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.PaletteData;
import org.eclipse.swt.graphics.Path;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.RGB;

/**
 * The little pictures on the viewer's buttons.
 *
 * <p><b>Why they are drawn rather than loaded.</b> SWT cannot read an SVG, and the
 * platform's SVG libraries handle CSS but not the parts that transcode a picture, so
 * an {@code .svg} on disk would have to be rasterised by hand and checked in as a
 * binary. Drawing the shapes with {@link GC} costs no asset, no dependency and no
 * decode, and it stays sharp on every display because a glyph is painted at the size
 * it will be shown at, never stretched from 16x16.
 *
 * <p><b>One coordinate system.</b> Every glyph is described in a unit square, 0..1, and
 * scaled by {@link Pen}, so a shape reads the same at 16 px on a 96 dpi monitor and at
 * 24 px on a 150% display. Keep the drawings inside that square and they line up with
 * each other in a row.
 *
 * <p><b>The pictures are owned here.</b> An SWT {@link Image} is a window-system handle,
 * and a control keeps referencing whatever it was handed. So a glyph is made once per
 * panel, cached, and freed when the panel is disposed - never per button, and never
 * while a button is still showing it.
 */
final class ViewerIcons {

    /**
     * Glyphs at 96 dpi; the picture grows with the display's resolution from there.
     *
     * <p>18 rather than the 16 a menu icon would use: the glyph is what a toolbar is read by, and the
     * word under it is only there to remove doubt. Making the picture bigger and the word smaller is
     * what lets a row of buttons carry more controls in the same width.</p>
     */
    private static final int GRUNDGROESSE = 18;

    enum Glyph {
        /** An open eye: what the visibility button does to the selected node. */
        EYE,
        /** A circular arrow: put this node back the way the file had it. */
        RESET,
        /** A circle with a cross: throw the edits away. */
        DISCARD,
        /** Four corner brackets: frame the whole part. */
        FIT_ALL,
        /** Corner brackets around a dot: frame what is selected. */
        FIT_SELECTION,
        /** Two triangles, point to point: turn the model upside down. */
        FLIP,
        /** A trapezoid of converging lines: the ground grid as the camera sees it. */
        GRID,
        /** A gear: the settings that do not earn a button of their own. */
        SETTINGS,
        /** A droplet with a line through it: let the file's own colour show again. */
        COLOUR_RESET,
        /** A shaded ball with a highlight: what a surface is made of, not only what it is coloured. */
        MATERIAL,
        /** A pointer: pick things. */
        CURSOR,
        /** A four-way arrow: shift things. */
        MOVE,
        /** A box with an arrow out of a corner: change size. */
        SCALE,
        /** A dashed rectangle with a pointer in it: select everything under the band. */
        MARQUEE,
        /** Two arrow heads on a line: gather the children back in. */
        COLLAPSE,
        /** A small part with copies flying off it: open an assembly apart. */
        EXPLODE,
        /** A drop of paint: the colour the user chose. */
        DROPLET,
        /** Three stacked bars: every element in the file, not only the ones picked. */
        STACK,
        /** A box above two boxes it joins to: the selection and everything under it. */
        TREE
    }

    /**
     * Which picture is in the cache.
     *
     * @param haerkchen whether a tick is painted in the corner, which is what tells a switched-on tick
     *                  box apart from a mode that happens to be lit
     */
    /**
     * @param farbe the colour painted into a glyph that carries one — the drop of the colour button —
     *              or null to draw the whole glyph in the panel's text colour
     */
    private record Key(Glyph glyph, String caption, int width, int height, boolean aktiv, boolean haerkchen) {

        Key(Glyph glyph, String caption, int width, int height, boolean aktiv) {
            this(glyph, caption, width, height, aktiv, false);
        }
    }

    /** Blank rows between a glyph and the word under it, in pixels. */
    static final int CAPTION_GAP = 3;

    /**
     * The blank border baked around a button's glyph and word.
     *
     * <p>SWT draws a push button's face a fixed margin larger than the picture it was handed, so the
     * picture is the only thing that can make one button wider than another. Painting the border here
     * lets the panel hand every button a picture of exactly the same size, which is what makes a row of
     * them read as a row.</p>
     */
    private static final int RAHMEN = 4;

    /**
     * The colour of a button that is switched on.
     *
     * <p>SWT will not recolour one button in a row on Windows — the face colour belongs to the widget's
     * theme rather than to the control — so the highlight has to be part of the picture. This blue is
     * the one the platform uses for a selected row: it reads as "this one" on a light background and
     * still carries on a dark one.</p>
     */
    private static final RGB AKTIV = new RGB(201, 226, 249);

    /** How round the corner of that highlight is, in pixels. */
    private static final int ECKUNG = 6;

    /**
     * The hue the material ball is filled with when the host has not picked one.
     *
     * <p>A material is a surface with a colour, so a grey ball would hide the very thing the button is
     * for. This soft blue is pale enough that the ink outline, the equator and the glint still stand out
     * against it, and it is the same family as {@link #AKTIV} so a switched-on button does not clash.</p>
     */
    private static final RGB MATERIAL_PASTELL = new RGB(190, 215, 240);

    /**
     * How much smaller the word under a glyph is than the panel's own text, as a share.
     *
     * <p>The caption repeats what the glyph already says, so it does not need the size of a menu item.
     * Dropping it by a sixth takes width off every button — the captions, not the glyphs, are what make
     * a toolbar too wide for one row — while staying comfortably legible.</p>
     */
    private static final float WORT_SKALA = 0.82f;

    /**
     * How much smaller a group's title is than the word under a glyph, as a share of the panel's text.
     *
     * <p>A title names a cluster of six buttons at a glance; it is read once and then ignored, so it can
     * afford to be the quietest text on the panel.</p>
     */
    private static final float TITEL_SKALA = 0.72f;

    /**
     * The room above a row of buttons that a group's title is written in, in pixels.
     *
     * <p>The title shares the row rather than adding one: the layout reserves this much on top of a row
     * that carries a title and drops the buttons below it, so naming the groups costs the toolbar no
     * height it would not have spent on the gap between rows anyway.</p>
     */
    static final int TITEL_ZUSCHLAG = 4;

    private final Device device;
    private final int size;
    private final Font captionFont;
    private final int fontHeight;
    private final Font titleFont;
    private final int titleFontHeight;
    private final Map<Key, Image> cache = new LinkedHashMap<>();

    ViewerIcons(Device device) {
        this.device = device;
        this.size = scaledSize(device);
        this.captionFont = captionFont(device, WORT_SKALA);
        this.fontHeight = measure(captionFont, "Ag").y;
        this.titleFont = captionFont(device, TITEL_SKALA);
        this.titleFontHeight = measure(titleFont, "Ag").y;
    }

    /**
     * The font the words under the glyphs are painted in: the panel's own font, one step smaller.
     *
     * <p>Derived from the system font rather than named, so it is the same typeface the rest of the
     * dialog uses and it scales with the display the way SWT scales that one.</p>
     */
    private static Font captionFont(Device device, float skala) {
        FontData basis = device.getSystemFont().getFontData()[0];
        // Six rather than seven as the floor: the group titles sit a step below the captions, and a floor
        // of seven would round both to the same size, which leaves a title no louder than the word it is
        // meant to stand above.
        int height = Math.max(6, Math.round(basis.getHeight() * skala));
        return new Font(device, basis.getName(), height, basis.getStyle());
    }

    /**
     * The picture for {@code glyph} on its own, drawn in the colour this panel draws text in, so a
     * glyph and its label always agree - including in a dark theme.
     */
    Image image(Glyph glyph) {
        return cached(new Key(glyph, null, 0, 0, false), () -> paint(glyph, null, 0, 0, false, false, null));
    }

    /**
     * The picture for {@code glyph} with {@code caption} painted under it, sized to fill a button
     * {@code width} by {@code height} pixels.
     *
     * <p>The word is part of the picture because SWT has nowhere else to put it. A {@code Button}
     * draws text beside its image, never below it, and a {@code ToolBar} laid out vertically is one
     * tall column that refuses to wrap into a grid of them. Painting the two together is the only way
     * to get the shape over the word, and it keeps them the same colour and the same font as the rest
     * of the panel for free.</p>
     *
     * <p>The size is part of the request because a button's face is only ever as big as the picture it
     * is given. Asking for the same {@code width} and {@code height} for every button in a group is what
     * makes them line up; the glyph and the word are centred in whatever room they are handed.</p>
     */
    Image image(Glyph glyph, String caption, int width, int height) {
        return cached(new Key(glyph, caption, width, height, false),
                () -> paint(glyph, caption, width, height, false, false, null));
    }

    /**
     * The picture of a glyph that carries a colour of its own — the drop of the colour button, filled
     * with what the user picked.
     *
     * <p>The colour belongs to the picture rather than to a widget next to it, so the button holding it
     * is drawn exactly like every other button here: same face, same border, same caption. A separate
     * swatch control beside the button was what this used to be, and it came out a different shape, a
     * different height and a different width than its neighbours.</p>
     *
     * <p>Unlike the other pictures this one is not kept: the colour changes while the panel is open, and
     * a cache keyed by colour would hold an image for every shade a user tries out. The caller shows the
     * picture it is handed and disposes it before asking for the next one.</p>
     */
    Image colourImage(Glyph glyph, String caption, int width, int height, RGB farbe) {
        return paint(glyph, caption, width, height, false, false, farbe);
    }

    /** The picture at its natural size: no border, just enough room for the glyph and the word. */
    Image image(Glyph glyph, String caption) {
        return image(glyph, caption, 0, 0);
    }

    /**
     * The same picture, with the button's face filled in the colour that says "this one is on".
     *
     * <p>Used for the interaction mode that is currently active. SWT paints a push button's face from
     * the widget theme and offers no way to tint a single button in a row, so the only surface that can
     * carry the highlight is the picture the button is already showing.</p>
     */
    Image activeImage(Glyph glyph, String caption, int width, int height) {
        return cached(new Key(glyph, caption, width, height, true),
                () -> paint(glyph, caption, width, height, true, false, null));
    }

    /**
     * The picture of a switched-on control: the highlighted face, and a tick painted into its corner.
     *
     * <p>A mode is a choice, so the highlight alone says enough — only one of the three can be lit. A
     * tick box is a yes or a no that happens to be drawn with the same shape, and a user who glances
     * back after a minute cannot tell a lit face from a hovered one. The tick answers that without
     * asking them to compare two blues.</p>
     */
    Image onImage(Glyph glyph, String caption, int width, int height) {
        return cached(new Key(glyph, caption, width, height, true, true),
                () -> paint(glyph, caption, width, height, true, true, null));
    }

    /**
     * The pixel size a glyph is painted at: 16 on a 96 dpi display, and proportionally
     * larger everywhere else. SWT grows its fonts the same way, so a row of buttons with
     * a picture beside its word stays in proportion whatever the display is.
     */
    static int scaledSize(Device device) {
        int dpi = Math.max(1, device.getDPI().y);
        return Math.max(GRUNDGROESSE, Math.round(GRUNDGROESSE * dpi / 96f));
    }

    /** How tall a glyph picture is, in pixels. */
    int size() {
        return size;
    }

    /** How tall a line of the panel's font is, in pixels. */
    int fontHeight() {
        return fontHeight;
    }

    /**
     * Frees every picture. Only safe once the controls that were handed them are gone.
     */
    void dispose() {
        for (Image image : cache.values()) {
            if (!image.isDisposed()) {
                image.dispose();
            }
        }
        cache.clear();
        captionFont.dispose();
        titleFont.dispose();
    }

    /**
     * How tall a picture with a word under it is. A rule between two groups of buttons has to be about
     * as tall as the buttons it separates, and the layout cannot be asked what it decided.
     */
    int captionedHeight() {
        return size + CAPTION_GAP + fontHeight;
    }

    /**
     * The height of a captioned button's picture, border included: what to ask every button in the panel
     * for so that they all come out the same height.
     */
    int buttonHeight() {
        return captionedHeight() + 2 * RAHMEN;
    }

    /**
     * How wide a button carrying {@code caption} would come out if it were asked for nothing: the wider
     * of the glyph and the word, plus the border. The panel takes the largest of these across a group and
     * then asks every button for that, which is what makes the row line up.
     */
    int buttonWidth(String caption) {
        return Math.max(size, measure(captionFont, caption).x) + 2 * RAHMEN;
    }

    /**
     * How tall the band above a row is, in which a group's title is written.
     *
     * <p>The title is smaller than a caption, and it shares the row rather than adding one: the layout
     * reserves this much on top of a row that carries a title, and the title label is given exactly this
     * much height. Returning zero when there is nothing to write is what lets a toolbar without titles
     * keep the height it had.</p>
     */
    int titleHeight() {
        return titleFontHeight + TITEL_ZUSCHLAG;
    }

    /** How wide {@code title} is in the small font the group titles are written in. */
    int titleWidth(String title) {
        return measure(titleFont, title).x;
    }

    /**
     * The font the group titles are written in, so a title label and the room reserved for it agree on
     * how tall the text is.
     */
    Font titleFont() {
        return titleFont;
    }

    private Image cached(Key key, Supplier factory) {
        Image found = cache.get(key);
        if (found == null) {
            found = factory.make();
            cache.put(key, found);
        }
        return found;
    }

    private interface Supplier {
        Image make();
    }

    /** A picture whose every pixel is {@code farbe} and whose alpha starts out fully opaque. */
    private ImageData filled(PaletteData palette, int width, int height) {
        ImageData data = new ImageData(width, height, 24, palette);
        data.alphaData = new byte[width * height];
        java.util.Arrays.fill(data.alphaData, (byte) 0xFF);
        return data;
    }

    /** How wide and tall {@code text} is in the font a button would use for it. */
    private static Point measure(Font font, String text) {
        Image dummy = new Image(font.getDevice(), 1, 1);
        GC gc = new GC(dummy);
        try {
            gc.setFont(font);
            return gc.textExtent(text);
        } finally {
            gc.dispose();
            dummy.dispose();
        }
    }

    /**
     * Paints {@code glyph}, and {@code caption} under it when there is one, in the panel's text
     * colour onto a transparent picture.
     *
     * <p>The shapes and the word are first drawn white on black, which turns the grey value of a
     * pixel into exactly the share of that pixel the ink covered - antialiasing included. That
     * coverage becomes the alpha channel of a picture whose colour is the ink everywhere. Marking one
     * colour transparent instead would erase the glyph on a light theme, where the ink is black and
     * so is the untouched background.</p>
     *
     * <p>{@code width} and {@code height} are the room to paint in; a picture is never smaller than the
     * glyph and word need, and anything extra becomes border with the content centred in it. When
     * {@code aktiv} is set, a rounded panel in {@link #AKTIV} is laid under the ink first and the ink is
     * blended over it, so the antialiased edges of a glyph read against the highlight rather than
     * punching holes in it. When {@code haerkchen} is set, a tick is painted in the corner of that
     * panel, which is how a switch says "on" in the same shape as a mode says "chosen".</p>
     */
    private Image paint(Glyph glyph, String caption, int width, int height, boolean aktiv, boolean haerkchen,
            RGB farbe) {
        Point extent = caption == null ? null : measure(captionFont, caption);
        // The colour a glyph is drawn in: what the user picked for the colour button, and a standing
        // pastel for the material ball, whose whole point is that a surface has a hue. A glyph with a
        // colour is outlined in the ink layer so that the colour reaches its inside.
        RGB ton = farbe != null ? farbe : (glyph == Glyph.MATERIAL ? MATERIAL_PASTELL : null);
        int band = extent == null ? 0 : Math.max(fontHeight, extent.y);
        int needed = size + CAPTION_GAP * (caption == null ? 0 : 1) + band;
        int w = Math.max(width, Math.max(size, extent == null ? size : extent.x));
        int h = Math.max(height, needed);
        // The glyph and the word together form one block, centred in the room the button was given.
        int top = (h - needed) / 2;
        // A long word makes the picture wider than the glyph; the glyph stays centred over it.
        int links = (w - size) / 2;
        byte[] ink = layer(w, h, gc -> {
            Pen pen = new Pen(gc, size, device, links, top);
            // A glyph that carries a colour is outlined in the ink layer, so that the colour underneath
            // reaches the inside of the shape instead of being buried under it.
            draw(glyph, pen, ton != null);
            if (haerkchen) {
                // The tick belongs to the face rather than to the glyph, so it is painted in the corner
                // of the picture instead of in the glyph's centred unit square. That keeps it clear of
                // the shape it is qualifying, and puts every tick of the toolbar in the same place.
                Pen mark = new Pen(gc, Math.round(size * 0.62f), device,
                        w - Math.round(size * 0.62f) - RAHMEN - 1, top + 1);
                tick(mark);
            }
            if (caption != null) {
                gc.setFont(captionFont);
                // Transparent, or drawText would fill the whole text extent with the background
                // colour - which is white here, and would print a solid bar instead of a word.
                gc.drawText(caption, (w - extent.x) / 2, top + size + CAPTION_GAP, true);
            }
        });
        // The colour a glyph carries is a layer of its own, painted from the same shapes: the drop of
        // the colour button is filled with what the user picked while its outline stays the ink colour
        // every other glyph is drawn in.
        byte[] farbeEbene = ton == null ? null
                : layer(w, h, gc -> draw(glyph, new Pen(gc, size, device, links, top), false));
        byte[] face = aktiv ? layer(w, h, gc -> {
            int arc = 2 * ECKUNG;
            gc.fillRoundRectangle(1, 1, w - 3, h - 3, arc, arc);
        }) : null;

        PaletteData palette = new PaletteData(0xFF0000, 0xFF00, 0xFF);
        RGB inkRgb = device.getSystemColor(SWT.COLOR_WIDGET_FOREGROUND).getRGB();
        RGB farbeRgb = ton == null ? inkRgb : ton;
        ImageData out = filled(palette, w, h);
        // The three layers are stacked bottom up - the lit face, then the colour of the glyph, then the
        // ink - and each one only covers what the layers above it left free. The pixel is the weighted
        // mean of the layers that reached it, and its alpha is how much of the picture landed there.
        for (int i = 0; i < out.alphaData.length; i++) {
            int deckung = ink[i] & 0xFF;
            int frei = 255 - deckung;
            int farbeDeckung = (farbeEbene == null ? 0 : farbeEbene[i] & 0xFF) * frei / 255;
            frei -= farbeDeckung;
            int flaeche = (face == null ? 0 : face[i] & 0xFF) * frei / 255;
            int kraft = deckung + farbeDeckung + flaeche;
            out.alphaData[i] = (byte) kraft;
            if (kraft == 0) {
                continue;
            }
            out.setPixel(i % w, i / w, palette.getPixel(new RGB(
                    gemischt(deckung, farbeDeckung, flaeche, inkRgb.red, farbeRgb.red, AKTIV.red),
                    gemischt(deckung, farbeDeckung, flaeche, inkRgb.green, farbeRgb.green, AKTIV.green),
                    gemischt(deckung, farbeDeckung, flaeche, inkRgb.blue, farbeRgb.blue, AKTIV.blue))));
        }
        return new Image(device, out);
    }

    /**
     * The weighted mean of the three layers for one channel, kept inside the range SWT's {@link RGB}
     * accepts. Rounding alone can push a value to 256 when the layers are near full coverage, and RGB
     * treats that as an invalid argument rather than as white.
     */
    private static int gemischt(int deckung, int farbeDeckung, int flaeche, int ink, int farbe, int flaecheFarbe) {
        int summe = deckung + farbeDeckung + flaeche;
        long gewicht = (long) deckung * ink + (long) farbeDeckung * farbe + (long) flaeche * flaecheFarbe;
        return Math.min(255, Math.max(0, (int) Math.round(gewicht / (double) summe)));
    }

    /**
     * The shapes of one glyph, at the place the picture put them.
     *
     * @param kontur whether a glyph that is filled by nature is drawn as an outline instead, which is
     *               what lets a second layer of colour show through it
     */
    private static void draw(Glyph glyph, Pen pen, boolean kontur) {
        switch (glyph) {
            case EYE -> eye(pen);
            case RESET -> reset(pen);
            case DISCARD -> discard(pen);
            case FIT_ALL -> brackets(pen, false);
            case FIT_SELECTION -> brackets(pen, true);
            case FLIP -> flip(pen);
            case GRID -> grid(pen);
            case SETTINGS -> settings(pen);
            case COLOUR_RESET -> colourReset(pen, kontur);
            case MATERIAL -> material(pen, kontur);
            case CURSOR -> cursor(pen);
            case MOVE -> move(pen);
            case SCALE -> scale(pen);
            case MARQUEE -> marquee(pen);
            case COLLAPSE -> collapse(pen);
            case EXPLODE -> explode(pen);
            case DROPLET -> droplet(pen, kontur);
            case STACK -> stack(pen);
            case TREE -> tree(pen);
        }
    }

    /** What to paint into a layer's {@link GC}. */
    private interface Layer {
        void paint(GC gc);
    }

    /**
     * How much of one layer landed on each pixel of a {@code width} by {@code height} picture.
     *
     * <p>The shapes are painted white on black and the red channel of the result is kept, which is the
     * only form of coverage SWT's per-pixel alpha can express. Antialiasing comes out of this for free:
     * an edge pixel that is half white becomes a half-covered pixel, so a glyph keeps its soft outline
     * whether it is stacked over the lit face or under a colour.</p>
     */
    private byte[] layer(int width, int height, Layer layer) {
        PaletteData palette = new PaletteData(0xFF0000, 0xFF00, 0xFF);
        Image stencil = new Image(device, new ImageData(width, height, 24, palette));
        GC gc = new GC(stencil);
        try {
            gc.setBackground(device.getSystemColor(SWT.COLOR_BLACK));
            gc.fillRectangle(0, 0, width, height);
            gc.setBackground(device.getSystemColor(SWT.COLOR_WHITE));
            gc.setForeground(device.getSystemColor(SWT.COLOR_WHITE));
            gc.setAntialias(SWT.ON);
            gc.setTextAntialias(SWT.ON);
            // Round caps and joins: a stroke that ends flat leaves a square butt that, at this size,
            // reads as a step in the line, and two strokes meeting at a sharp corner stick out past
            // each other. Rounded ends make the whole set look like one drawing instead of a set of
            // boxes.
            gc.setLineCap(SWT.CAP_ROUND);
            gc.setLineJoin(SWT.JOIN_ROUND);
            gc.setLineWidth(Math.max(1, Math.round(size / 16f)));
            layer.paint(gc);
        } finally {
            gc.dispose();
        }
        try {
            ImageData deck = stencil.getImageData();
            byte[] mask = new byte[width * height];
            for (int i = 0; i < mask.length; i++) {
                mask[i] = (byte) deck.palette.getRGB(deck.getPixel(i % width, i / width)).red;
            }
            return mask;
        } finally {
            stencil.dispose();
        }
    }

    /** A glyph's shapes, described in the unit square and scaled to the picture's pixels. */
    private static final class Pen {
        final GC gc;
        final float u;
        /** Pixels of slack to the glyph's left, so a wide caption can sit centred under it. */
        private final int dx;
        /** Pixels of slack above the glyph, so the block sits centred in a tall button. */
        private final int dy;
        private final Device device;

        Pen(GC gc, int size, Device device, int dx, int dy) {
            this.gc = gc;
            this.u = size;
            this.device = device;
            this.dx = dx;
            this.dy = dy;
        }

        /** A fresh path, which the caller must dispose. */
        Path path() {
            return new Path(device);
        }

        void line(float x1, float y1, float x2, float y2) {
            gc.drawLine(dx + Math.round(x1 * u), dy + Math.round(y1 * u), dx + Math.round(x2 * u),
                    dy + Math.round(y2 * u));
        }

        void disc(float cx, float cy, float r) {
            int d = Math.max(1, Math.round(2 * r * u));
            gc.fillOval(dx + Math.round((cx - r) * u), dy + Math.round((cy - r) * u), d, d);
        }

        void ring(float cx, float cy, float r) {
            int d = Math.max(1, Math.round(2 * r * u));
            gc.drawOval(dx + Math.round((cx - r) * u), dy + Math.round((cy - r) * u), d, d);
        }

        /** An outline that is wider than it is tall, for the line around a ball seen in perspective. */
        void ellipse(float cx, float cy, float rx, float ry) {
            gc.drawOval(dx + Math.round((cx - rx) * u), dy + Math.round((cy - ry) * u),
                    Math.max(1, Math.round(2 * rx * u)), Math.max(1, Math.round(2 * ry * u)));
        }

        void rect(float x1, float y1, float x2, float y2) {
            gc.drawRectangle(dx + Math.round(x1 * u), dy + Math.round(y1 * u),
                    Math.round((x2 - x1) * u), Math.round((y2 - y1) * u));
        }

        /** A rectangle drawn in dots: a boundary that is being suggested rather than drawn. */
        void dottedRect(float x1, float y1, float x2, float y2) {
            int vorher = gc.getLineStyle();
            gc.setLineStyle(SWT.LINE_DASH);
            rect(x1, y1, x2, y2);
            gc.setLineStyle(vorher);
        }

        /**
         * Part of a circle, in the degrees SWT uses: nought at 3 o'clock, growing counter-clockwise,
         * which on the screen means upwards.
         */
        void arc(float cx, float cy, float r, int anfang, int span) {
            Path bogen = path();
            try {
                bogen.addArc(dx + u * (cx - r), dy + u * (cy - r), Math.round(2 * r * u),
                        Math.round(2 * r * u), anfang, span);
                gc.drawPath(bogen);
            } finally {
                bogen.dispose();
            }
        }

        /**
         * The almond two cubic curves make when they share both ends: the outline of an eye. Straight
         * edges meeting at corners give a hexagon, which at this size shows flat spots where the
         * curve should be.
         */
        void lens(float cx, float cy, float halbeBreite, float hoeheOben, float hoeheUnten) {
            Path form = path();
            try {
                float links = dx + u * (cx - halbeBreite);
                float rechts = dx + u * (cx + halbeBreite);
                float mitte = dy + u * cy;
                form.moveTo(links, mitte);
                form.cubicTo(dx + u * (cx - halbeBreite * 0.42f), dy + u * (cy - hoeheOben),
                        dx + u * (cx + halbeBreite * 0.42f), dy + u * (cy - hoeheOben), rechts, mitte);
                form.cubicTo(dx + u * (cx + halbeBreite * 0.42f), dy + u * (cy + hoeheUnten),
                        dx + u * (cx - halbeBreite * 0.42f), dy + u * (cy + hoeheUnten), links, mitte);
                gc.drawPath(form);
            } finally {
                form.dispose();
            }
        }

        void outline(float... points) {
            polygon(points, false);
        }

        void filled(float... points) {
            polygon(points, true);
        }

        private void polygon(float[] points, boolean fill) {
            Path path = path();
            try {
                path.moveTo(dx + points[0] * u, dy + points[1] * u);
                for (int i = 2; i + 1 < points.length; i += 2) {
                    path.lineTo(dx + points[i] * u, dy + points[i + 1] * u);
                }
                path.close();
                if (fill) {
                    gc.fillPath(path);
                } else {
                    gc.drawPath(path);
                }
            } finally {
                path.dispose();
            }
        }

        /**
         * An arrow head straddling the end of a stroke: its point reaches {@link #KOPF_SPITZE} past the
         * spot it is given, its base sits {@code KOPF_LAENGE} back along the direction of travel, and it
         * is twice {@code KOPF_BREITE} across. Because the base is behind the given point rather than at
         * it, the head overlaps the stroke and cannot read as a triangle that fell off the line.
         *
         * @param richtungX the direction the stroke is travelling in screen coordinates, as a unit vector
         * @param richtungY ditto
         */
        void head(float x, float y, float richtungX, float richtungY) {
            float querX = -richtungY;
            float querY = richtungX;
            filled(x + richtungX * KOPF_SPITZE, y + richtungY * KOPF_SPITZE,
                    x - richtungX * KOPF_LAENGE + querX * KOPF_BREITE,
                    y - richtungY * KOPF_LAENGE + querY * KOPF_BREITE,
                    x - richtungX * KOPF_LAENGE - querX * KOPF_BREITE,
                    y - richtungY * KOPF_LAENGE - querY * KOPF_BREITE);
        }

        /** The pixel column a point of the unit square lands on, for drawing a {@link Path} by hand. */
        float px(float x) {
            return dx + x * u;
        }

        float py(float y) {
            return dy + y * u;
        }

        /** The point on a circle at {@code grade} degrees, for parking an arrow head. */
        float headX(float cx, float r, double grade) {
            return cx + (float) (r * Math.cos(Math.toRadians(grade)));
        }

        float headY(float cy, float r, double grade) {
            return cy - (float) (r * Math.sin(Math.toRadians(grade)));
        }
    }

    /**
     * The eye: two curves that meet at the corners rather than a polygon, with the pupil filling the
     * middle. The lids are drawn as cubics because a straight-sided almond has visible flat spots at
     * this size, which is exactly what makes a glyph look cut out rather than drawn.
     */
    private static void eye(Pen pen) {
        // The lids reach three quarters of the way to their control points, so 0.42 of lift is what
        // leaves an almond about as tall against its neighbours as it is wide across.
        pen.lens(0.5f, 0.5f, 0.44f, 0.42f, 0.42f);
        pen.disc(0.5f, 0.5f, 0.16f);
    }

    /** How far an arrow head reaches back along its stroke, how wide it is, and how far past the
     *  end of the stroke its point sticks out. The head straddles the end of the stroke rather than
     *  standing at the end of it: a head that only touches the line at one point reads, at this size,
     *  as a triangle that fell off the ring. */
    private static final float KOPF_LAENGE = 0.13f;
    private static final float KOPF_BREITE = 0.15f;
    private static final float KOPF_SPITZE = 0.05f;

    private static void reset(Pen pen) {
        // One open ring with the gap on the right and an arrow head at the end of the stroke,
        // pointing the way the ring closes again: the counter-clockwise turn that stands for
        // "back the way it was". SWT measures angles from 3 o'clock counter-clockwise, so the
        // stroke runs from 30 to 310 degrees and travels towards the lower right at its end.
        float mittelpunkt = 0.5f;
        float radius = 0.36f;
        int ende = 310;
        pen.arc(mittelpunkt, mittelpunkt, radius, 30, ende - 30);
        double rad = Math.toRadians(ende);
        pen.head(pen.headX(mittelpunkt, radius, ende), pen.headY(mittelpunkt, radius, ende),
                (float) -Math.sin(rad), (float) -Math.cos(rad));
    }

    /**
     * A crossed-out ring, drawn as large as the ring of the gear beside it: the one action on the row
     * that undoes everything deserves to be the biggest thing in its group rather than the smallest.
     */
    private static void discard(Pen pen) {
        pen.ring(0.5f, 0.5f, 0.4f);
        pen.line(0.29f, 0.29f, 0.71f, 0.71f);
        pen.line(0.71f, 0.29f, 0.29f, 0.71f);
    }

    /**
     * A gear: a ring, a hub, and eight teeth. The teeth are short strokes rather than wedges, which
     * stay separate shapes at sixteen pixels where cut teeth would blur into one blob.
     */
    private static void settings(Pen pen) {
        pen.ring(0.5f, 0.5f, 0.26f);
        pen.ring(0.5f, 0.5f, 0.1f);
        for (int i = 0; i < 8; i++) {
            double grade = i * 45.0;
            pen.line(pen.headX(0.5f, 0.26f, grade), pen.headY(0.5f, 0.26f, grade),
                    pen.headX(0.5f, 0.42f, grade), pen.headY(0.5f, 0.42f, grade));
        }
    }

    /**
     * The drop of paint with a line across it: the colour is not the user's to keep.
     *
     * <p>The drop is always an outline here. Filled, the line across it would be ink on ink and vanish,
     * which is what made this button look like a second, identical colour button.</p>
     */
    private static void colourReset(Pen pen, boolean kontur) {
        droplet(pen, true);
        pen.line(0.16f, 0.86f, 0.86f, 0.16f);
    }

    /**
     * A ball with a highlight: the surface itself rather than its paint.
     *
     * <p>A sphere and not a cube, because the thing being chosen is how a surface answers the light —
     * the round silhouette is what shows a highlight, and a cube at sixteen pixels shows only flat
     * faces. The equator is an ellipse rather than a full ring so the ball reads as a solid volume, and
     * the short arc up and to the left is the specular highlight, which is what separates a shiny
     * material from a matt one in the first place. The ball is filled with a standing pastel, so the
     * glyph says "a surface has a colour" even before one has been picked.</p>
     */
    private static void material(Pen pen, boolean kontur) {
        if (!kontur) {
            // The colour layer of this glyph is the ball itself: filled, so the pastel underneath the
            // outline reaches the inside of the sphere instead of being hidden by it.
            pen.disc(0.5f, 0.52f, 0.36f);
            return;
        }
        pen.ring(0.5f, 0.52f, 0.36f);
        pen.ellipse(0.5f, 0.62f, 0.36f, 0.13f);
        // A short arc along the upper left rather than a filled dot: the mark a drawing uses for the
        // place the light lands, and it stays legible when the ball is a dozen pixels across.
        pen.arc(0.4f, 0.4f, 0.19f, 115, 60);
    }

    private static void brackets(Pen pen, boolean centre) {
        float a = 0.1f, b = 0.9f, arm = 0.24f;
        pen.line(a, a, a + arm, a);
        pen.line(a, a, a, a + arm);
        pen.line(b - arm, a, b, a);
        pen.line(b, a, b, a + arm);
        pen.line(a, b - arm, a, b);
        pen.line(a, b, a + arm, b);
        pen.line(b - arm, b, b, b);
        pen.line(b, b - arm, b, b);
        if (centre) {
            pen.disc(0.5f, 0.5f, 0.17f);
        }
    }

    private static void flip(Pen pen) {
        pen.filled(0.5f, 0.08f, 0.13f, 0.44f, 0.87f, 0.44f);
        pen.filled(0.13f, 0.56f, 0.87f, 0.56f, 0.5f, 0.92f);
    }

    private static void grid(Pen pen) {
        // The floor as the camera sees it: the far edge shorter than the near one, and
        // the lines of the mesh converging towards it. Kept flat on purpose — a tall
        // trapezoid reads as a pyramid at sixteen pixels.
        pen.outline(0.04f, 0.84f, 0.28f, 0.24f, 0.72f, 0.24f, 0.96f, 0.84f);
        pen.line(0.42f, 0.24f, 0.33f, 0.84f);
        pen.line(0.58f, 0.24f, 0.67f, 0.84f);
        pen.line(0.16f, 0.54f, 0.84f, 0.54f);
    }

    private static void cursor(Pen pen) {
        pen.filled(0.15f, 0.08f, 0.15f, 0.78f, 0.38f, 0.6f, 0.55f, 0.9f, 0.68f, 0.84f, 0.51f, 0.55f, 0.79f, 0.55f);
    }

    private static void move(Pen pen) {
        pen.line(0.5f, 0.14f, 0.5f, 0.86f);
        pen.line(0.14f, 0.5f, 0.86f, 0.5f);
        pen.filled(0.5f, 0.06f, 0.32f, 0.3f, 0.68f, 0.3f);
        pen.filled(0.5f, 0.94f, 0.32f, 0.7f, 0.68f, 0.7f);
        pen.filled(0.06f, 0.5f, 0.3f, 0.32f, 0.3f, 0.68f);
        pen.filled(0.94f, 0.5f, 0.7f, 0.32f, 0.7f, 0.68f);
    }

    /**
     * Scaling: a small solid box in the lower left corner and a dashed box that fills the whole
     * icon, sharing that corner. The arrow runs from the outer corner of one to the outer corner of
     * the other, so the two boxes are the before and after of the same edit and the arrow is the
     * growth itself. The dashed box is drawn in dashes because it is a boundary being suggested
     * rather than an object in the scene.
     */
    private static void scale(Pen pen) {
        pen.dottedRect(RAND, RAND, GRENZE, GRENZE);
        pen.rect(KLEIN_X1, KLEIN_Y1, KLEIN_X2, GRENZE);
        pen.line(KLEIN_X2, KLEIN_Y1, PFEIL_X, PFEIL_Y);
        pen.head(PFEIL_X, PFEIL_Y, KOPF_SCHRAEG, -KOPF_SCHRAEG);
    }

    /** The dashed box of the scale glyph spans the icon, and the solid box shares its corner. */
    private static final float RAND = 0.04f, GRENZE = 0.96f;
    private static final float KLEIN_X1 = RAND, KLEIN_Y1 = 0.56f, KLEIN_X2 = 0.44f;
    private static final float PFEIL_X = 0.88f, PFEIL_Y = 0.12f;

    /** The unit vector of a 45 degree diagonal, which is the only direction the scale arrow uses. */
    private static final float KOPF_SCHRAEG = 0.7071f;

    /**
     * The rubber band: a rectangle whose edges are dashes rather than lines, with the pointer
     * that dragged it sitting inside. Nothing is filled, so the band reads as an area on the
     * screen rather than as another solid object.
     */
    private static void marquee(Pen pen) {
        float a = 0.08f, b = 0.9f;
        dash(pen, a, a, b, a);
        dash(pen, a, b, b, b);
        dash(pen, a, a, a, b);
        dash(pen, b, a, b, b);
        pen.filled(0.264f, 0.25f, 0.264f, 0.684f, 0.388f, 0.572f, 0.487f, 0.758f, 0.562f, 0.721f,
                0.462f, 0.541f, 0.624f, 0.541f);
    }

    /** One edge of the band as three short strokes with a gap between each pair. */
    private static void dash(Pen pen, float x1, float y1, float x2, float y2) {
        for (int i = 0; i < 3; i++) {
            float from = i / 3.0f + 0.07f;
            float to = (i + 1) / 3.0f - 0.07f;
            pen.line(x1 + (x2 - x1) * from, y1 + (y2 - y1) * from, x1 + (x2 - x1) * to, y1 + (y2 - y1) * to);
        }
    }

    private static void collapse(Pen pen) {
        pen.line(0.5f, 0.3f, 0.5f, 0.7f);
        pen.filled(0.5f, 0.08f, 0.32f, 0.32f, 0.68f, 0.32f);
        pen.filled(0.5f, 0.92f, 0.32f, 0.68f, 0.68f, 0.68f);
        pen.line(0.1f, 0.5f, 0.9f, 0.5f);
    }

    /**
     * A block with two smaller blocks flown off it along the diagonal: an assembly opened apart.
     *
     * <p>The pair sits opposite the {@link #collapse(Pen)} arrows, which close a spread back up, so the
     * two buttons next to each other read as one question asked both ways.</p>
     */
    private static void explode(Pen pen) {
        pen.filled(0.38f, 0.38f, 0.62f, 0.38f, 0.62f, 0.62f, 0.38f, 0.62f);
        pen.filled(0.70f, 0.06f, 0.92f, 0.06f, 0.92f, 0.28f, 0.70f, 0.28f);
        pen.filled(0.08f, 0.72f, 0.30f, 0.72f, 0.30f, 0.94f, 0.08f, 0.94f);
        pen.line(0.60f, 0.40f, 0.74f, 0.26f);
        pen.line(0.40f, 0.60f, 0.26f, 0.74f);
    }

    /**
     * A drop of paint.
     *
     * @param kontur whether the drop is only outlined. Filled, it is a solid shape, and a solid shape
     *               cannot carry a colour: the ink would cover the colour completely. Outlined, the
     *               colour layer underneath reaches the inside of the drop and the button shows what
     *               the user picked.
     */
    private static void droplet(Pen pen, boolean kontur) {
        Path form = pen.path();
        try {
            // Cubic curves throughout: two for the shoulders and two quarter circles for the belly.
            // The shape used to be one arc with two straight lines to a point, and its arc box ran to
            // y = 1.02: the drop sat low in the button and its own picture clipped the bottom off it.
            // SWT's Path has no arcTo, so the round bottom is built from the usual approximation of a
            // quarter circle - controls one kappa-radius out along the tangents.
            float r = 0.31f;
            float k = r * 0.5523f;
            float bauch = 0.58f;
            float spitze = 0.11f;
            float schulter = bauch - 0.09f;
            form.moveTo(pen.px(0.5f), pen.py(spitze));
            form.cubicTo(pen.px(0.5f + 0.76f * r), pen.py(spitze + 0.68f * (schulter - spitze)),
                    pen.px(0.5f + r), pen.py(schulter), pen.px(0.5f + r), pen.py(bauch));
            form.cubicTo(pen.px(0.5f + r), pen.py(bauch + k), pen.px(0.5f + k), pen.py(bauch + r),
                    pen.px(0.5f), pen.py(bauch + r));
            form.cubicTo(pen.px(0.5f - k), pen.py(bauch + r), pen.px(0.5f - r), pen.py(bauch + k),
                    pen.px(0.5f - r), pen.py(bauch));
            form.cubicTo(pen.px(0.5f - r), pen.py(schulter), pen.px(0.5f - 0.76f * r),
                    pen.py(spitze + 0.68f * (schulter - spitze)), pen.px(0.5f), pen.py(spitze));
            form.close();
            if (kontur) {
                pen.gc.drawPath(form);
            } else {
                pen.gc.fillPath(form);
            }
        } finally {
            form.dispose();
        }
    }

    /** A tick, drawn with the same stroke weight as the glyphs it qualifies. */
    private static void tick(Pen pen) {
        pen.gc.setLineWidth(Math.max(2, Math.round(pen.u / 5f)));
        pen.line(0.16f, 0.52f, 0.4f, 0.78f);
        pen.line(0.4f, 0.78f, 0.86f, 0.18f);
    }

    /**
     * Three stacked bars, widest at the bottom: the whole file rather than the handful of elements
     * picked out of it.
     */
    private static void stack(Pen pen) {
        pen.filled(0.08f, 0.72f, 0.92f, 0.72f, 0.92f, 0.92f, 0.08f, 0.92f);
        pen.filled(0.16f, 0.44f, 0.84f, 0.44f, 0.84f, 0.62f, 0.16f, 0.62f);
        pen.filled(0.26f, 0.16f, 0.74f, 0.16f, 0.74f, 0.34f, 0.26f, 0.34f);
    }

    /**
     * One box joined to the two below it: the selection together with everything hanging under it,
     * which is what a subtree is in a CAD file.
     */
    private static void tree(Pen pen) {
        pen.rect(0.34f, 0.04f, 0.66f, 0.3f);
        pen.rect(0.06f, 0.68f, 0.38f, 0.94f);
        pen.rect(0.62f, 0.68f, 0.94f, 0.94f);
        pen.line(0.5f, 0.3f, 0.5f, 0.5f);
        pen.line(0.22f, 0.5f, 0.78f, 0.5f);
        pen.line(0.22f, 0.5f, 0.22f, 0.68f);
        pen.line(0.78f, 0.5f, 0.78f, 0.68f);
    }
}
