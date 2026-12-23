package io.github.tomusin.voyager.swt;

import java.util.LinkedHashMap;
import java.util.Map;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Device;
import org.eclipse.swt.graphics.GC;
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

    /** Glyphs at 96 dpi; the picture grows with the display's resolution from there. */
    private static final int GRUNDGROESSE = 16;

    enum Glyph {
        /** An open eye: what the visibility button does to the selected node. */
        EYE,
        /** A circular arrow: put this node back the way the file had it. */
        RESET,
        /** A circle with a cross: throw the edits away. */
        DISCARD,
        /** A camera: the camera-only actions. */
        CAMERA,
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
    private static final int RAHMEN = 6;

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

    private final Device device;
    private final int size;
    private final int fontHeight;
    private final Map<Key, Image> cache = new LinkedHashMap<>();

    ViewerIcons(Device device) {
        this.device = device;
        this.size = scaledSize(device);
        this.fontHeight = measure(device, "Ag").y;
    }

    /**
     * The picture for {@code glyph} on its own, drawn in the colour this panel draws text in, so a
     * glyph and its label always agree - including in a dark theme.
     */
    Image image(Glyph glyph) {
        return cached(new Key(glyph, null, 0, 0, false), () -> paint(glyph, null, 0, 0, false, false));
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
                () -> paint(glyph, caption, width, height, false, false));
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
                () -> paint(glyph, caption, width, height, true, false));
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
                () -> paint(glyph, caption, width, height, true, true));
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
        return Math.max(size, measure(device, caption).x) + 2 * RAHMEN;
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
    private static Point measure(Device device, String text) {
        Image dummy = new Image(device, 1, 1);
        GC gc = new GC(dummy);
        try {
            gc.setFont(device.getSystemFont());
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
    private Image paint(Glyph glyph, String caption, int width, int height, boolean aktiv, boolean haerkchen) {
        Point extent = caption == null ? null : measure(device, caption);
        int band = extent == null ? 0 : Math.max(fontHeight, extent.y);
        int needed = size + CAPTION_GAP * (caption == null ? 0 : 1) + band;
        int w = Math.max(width, Math.max(size, extent == null ? size : extent.x));
        int h = Math.max(height, needed);
        // The glyph and the word together form one block, centred in the room the button was given.
        int top = (h - needed) / 2;
        PaletteData palette = new PaletteData(0xFF0000, 0xFF00, 0xFF);
        Image stencil = new Image(device, new ImageData(w, h, 24, palette));
        GC gc = new GC(stencil);
        try {
            gc.setBackground(device.getSystemColor(SWT.COLOR_BLACK));
            gc.fillRectangle(0, 0, w, h);
            gc.setBackground(device.getSystemColor(SWT.COLOR_WHITE));
            gc.setForeground(device.getSystemColor(SWT.COLOR_WHITE));
            gc.setAntialias(SWT.ON);
            gc.setTextAntialias(SWT.ON);
            gc.setLineWidth(Math.max(1, Math.round(size / 16f)));
            // A long word makes the picture wider than the glyph; the glyph stays centred over it.
            Pen pen = new Pen(gc, size, device, (w - size) / 2, top);
            switch (glyph) {
                case EYE -> eye(pen);
                case RESET -> reset(pen);
                case DISCARD -> discard(pen);
                case CAMERA -> camera(pen);
                case FIT_ALL -> brackets(pen, false);
                case FIT_SELECTION -> brackets(pen, true);
                case FLIP -> flip(pen);
                case GRID -> grid(pen);
                case SETTINGS -> settings(pen);
                case COLOUR_RESET -> colourReset(pen);
                case MATERIAL -> material(pen);
                case CURSOR -> cursor(pen);
                case MOVE -> move(pen);
                case SCALE -> scale(pen);
                case MARQUEE -> marquee(pen);
                case COLLAPSE -> collapse(pen);
                case EXPLODE -> explode(pen);
                case DROPLET -> droplet(pen);
                case STACK -> stack(pen);
                case TREE -> tree(pen);
            }
            if (haerkchen) {
                // The tick belongs to the face rather than to the glyph, so it is painted in the corner
                // of the picture instead of in the glyph's centred unit square. That keeps it clear of
                // the shape it is qualifying, and puts every tick of the toolbar in the same place.
                Pen mark = new Pen(gc, Math.round(size * 0.62f), device,
                        w - Math.round(size * 0.62f) - RAHMEN - 1, top + 1);
                tick(mark);
            }
            if (caption != null) {
                gc.setFont(device.getSystemFont());
                // Transparent, or drawText would fill the whole text extent with the background
                // colour - which is white here, and would print a solid bar instead of a word.
                gc.drawText(caption, (w - extent.x) / 2, top + size + CAPTION_GAP, true);
            }
        } finally {
            gc.dispose();
        }
        try {
            ImageData deck = stencil.getImageData();
            byte[] ink = new byte[w * h];
            for (int i = 0; i < ink.length; i++) {
                ink[i] = (byte) deck.palette.getRGB(deck.getPixel(i % w, i / w)).red;
            }
            byte[] face = aktiv ? faceCoverage(w, h) : null;
            RGB inkRgb = device.getSystemColor(SWT.COLOR_WIDGET_FOREGROUND).getRGB();
            ImageData out = filled(palette, w, h);
            int pixel = palette.getPixel(inkRgb);
            for (int i = 0; i < ink.length; i++) {
                out.setPixel(i % w, i / w, pixel);
            }
            if (face != null) {
                // The highlight is a flat colour, so it is cheaper to blend it into the colour plane
                // than to carry a second layer: ink over face, and the alpha of the two combined.
                // Everything outside the rounded panel starts out clear, unlike a plain glyph.
                out.alphaData = new byte[w * h];
                int facePixel = palette.getPixel(AKTIV);
                for (int i = 0; i < ink.length; i++) {
                    int faceAlpha = face[i] & 0xFF;
                    if (faceAlpha == 0) {
                        continue;
                    }
                    int coverage = ink[i] & 0xFF;
                    if (coverage == 0) {
                        out.setPixel(i % w, i / w, facePixel);
                        out.alphaData[i] = (byte) faceAlpha;
                    } else {
                        int rest = 255 - coverage;
                        RGB mixed = new RGB(
                                Math.round(inkRgb.red + (AKTIV.red - inkRgb.red) * rest / 255.0f),
                                Math.round(inkRgb.green + (AKTIV.green - inkRgb.green) * rest / 255.0f),
                                Math.round(inkRgb.blue + (AKTIV.blue - inkRgb.blue) * rest / 255.0f));
                        out.setPixel(i % w, i / w, palette.getPixel(mixed));
                        out.alphaData[i] = (byte) Math.min(0xFF, coverage + faceAlpha * rest / 255);
                    }
                }
                return new Image(device, out);
            }
            out.alphaData = ink;
            return new Image(device, out);
        } finally {
            stencil.dispose();
        }
    }

    /**
     * The coverage of the highlight: a rounded rectangle over the whole picture, one pixel shy of the
     * edge so it does not sit on top of the border SWT draws around the button.
     */
    private byte[] faceCoverage(int width, int height) {
        PaletteData palette = new PaletteData(0xFF0000, 0xFF00, 0xFF);
        Image stencil = new Image(device, new ImageData(width, height, 24, palette));
        GC gc = new GC(stencil);
        try {
            gc.setBackground(device.getSystemColor(SWT.COLOR_BLACK));
            gc.fillRectangle(0, 0, width, height);
            gc.setBackground(device.getSystemColor(SWT.COLOR_WHITE));
            gc.setAntialias(SWT.ON);
            int arc = 2 * ECKUNG;
            gc.fillRoundRectangle(1, 1, width - 3, height - 3, arc, arc);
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

        /** The point on a circle at {@code grade} degrees, for parking an arrow head. */
        float headX(float cx, float r, double grade) {
            return cx + (float) (r * Math.cos(Math.toRadians(grade)));
        }

        float headY(float cy, float r, double grade) {
            return cy - (float) (r * Math.sin(Math.toRadians(grade)));
        }
    }

    private static void eye(Pen pen) {
        pen.outline(0.06f, 0.5f, 0.3f, 0.18f, 0.7f, 0.18f, 0.94f, 0.5f, 0.7f, 0.82f, 0.3f, 0.82f);
        pen.disc(0.5f, 0.5f, 0.16f);
    }

    /** How far an arrow head sticks out from the stroke it caps, and how wide it is. */
    private static final float KOPF_LAENGE = 0.17f;
    private static final float KOPF_BREITE = 0.105f;

    private static void reset(Pen pen) {
        // One open ring with the gap on the right and an arrow head at the end of the stroke,
        // pointing the way the ring closes again: the counter-clockwise turn that stands for
        // "back the way it was". SWT measures angles from 3 o'clock counter-clockwise, so the
        // stroke runs from 30 to 310 degrees.
        //
        // The head is built from the tangent at the end of the stroke rather than from fixed
        // offsets off that point. Fixed offsets put the triangle wherever the arithmetic happened
        // to leave it, which at sixteen pixels reads as an arrowhead that fell off the ring: the
        // base of the triangle now sits on the last point of the arc and its point aims along the
        // direction the stroke was travelling, so the two are one shape at every size.
        float mittelpunkt = 0.5f;
        float radius = 0.32f;
        int anfang = 30;
        int ende = 310;
        Path bogen = pen.path();
        try {
            bogen.addArc(pen.u * (mittelpunkt - radius), pen.u * (mittelpunkt - radius),
                    pen.u * 2 * radius, pen.u * 2 * radius, anfang, ende - anfang);
            pen.gc.drawPath(bogen);
        } finally {
            bogen.dispose();
        }
        float x = pen.headX(mittelpunkt, radius, ende);
        float y = pen.headY(mittelpunkt, radius, ende);
        // The direction of travel and the outward radius at that point, both unit vectors in screen
        // coordinates, where y grows down and so the sine terms swap sign.
        double rad = Math.toRadians(ende);
        float richtungX = (float) -Math.sin(rad);
        float richtungY = (float) -Math.cos(rad);
        float aussenX = (float) Math.cos(rad);
        float aussenY = (float) -Math.sin(rad);
        pen.filled(x + richtungX * KOPF_LAENGE, y + richtungY * KOPF_LAENGE,
                x + aussenX * KOPF_BREITE, y + aussenY * KOPF_BREITE,
                x - aussenX * KOPF_BREITE, y - aussenY * KOPF_BREITE);
    }

    private static void discard(Pen pen) {
        pen.ring(0.5f, 0.5f, 0.34f);
        pen.line(0.28f, 0.28f, 0.72f, 0.72f);
        pen.line(0.72f, 0.28f, 0.28f, 0.72f);
    }

    private static void camera(Pen pen) {
        pen.rect(0.08f, 0.34f, 0.62f, 0.74f);
        pen.outline(0.62f, 0.44f, 0.92f, 0.3f, 0.92f, 0.78f, 0.62f, 0.64f);
        pen.ring(0.35f, 0.54f, 0.13f);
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

    /** The drop of paint with a line across it: the colour is not the user's to keep. */
    private static void colourReset(Pen pen) {
        droplet(pen);
        pen.line(0.16f, 0.86f, 0.86f, 0.16f);
    }

    /**
     * A ball with a highlight: the surface itself rather than its paint.
     *
     * <p>A sphere and not a cube, because the thing being chosen is how a surface answers the light —
     * the round silhouette is what shows a highlight, and a cube at sixteen pixels shows only flat
     * faces. The equator is an ellipse rather than a full ring so the ball reads as a solid volume, and
     * the small disc up and to the left is the specular highlight, which is what separates a shiny
     * material from a matt one in the first place.</p>
     */
    private static void material(Pen pen) {
        pen.ring(0.5f, 0.52f, 0.36f);
        pen.ellipse(0.5f, 0.62f, 0.36f, 0.13f);
        pen.disc(0.36f, 0.34f, 0.09f);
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
        pen.filled(0.5f, 0.08f, 0.2f, 0.44f, 0.8f, 0.44f);
        pen.filled(0.2f, 0.56f, 0.8f, 0.56f, 0.5f, 0.92f);
    }

    private static void grid(Pen pen) {
        // The floor as the camera sees it: the far edge shorter than the near one, and
        // the lines of the mesh converging towards it. Kept flat on purpose — a tall
        // trapezoid reads as a pyramid at sixteen pixels.
        pen.outline(0.04f, 0.88f, 0.28f, 0.34f, 0.72f, 0.34f, 0.96f, 0.88f);
        pen.line(0.42f, 0.34f, 0.33f, 0.88f);
        pen.line(0.58f, 0.34f, 0.67f, 0.88f);
        pen.line(0.16f, 0.61f, 0.84f, 0.61f);
    }

    private static void cursor(Pen pen) {
        pen.filled(0.2f, 0.08f, 0.2f, 0.78f, 0.4f, 0.6f, 0.56f, 0.9f, 0.68f, 0.84f, 0.52f, 0.55f, 0.78f, 0.55f);
    }

    private static void move(Pen pen) {
        pen.line(0.5f, 0.14f, 0.5f, 0.86f);
        pen.line(0.14f, 0.5f, 0.86f, 0.5f);
        pen.filled(0.5f, 0.06f, 0.32f, 0.3f, 0.68f, 0.3f);
        pen.filled(0.5f, 0.94f, 0.32f, 0.7f, 0.68f, 0.7f);
        pen.filled(0.06f, 0.5f, 0.3f, 0.32f, 0.3f, 0.68f);
        pen.filled(0.94f, 0.5f, 0.7f, 0.32f, 0.7f, 0.68f);
    }

    private static void scale(Pen pen) {
        pen.rect(0.08f, 0.4f, 0.6f, 0.92f);
        pen.line(0.34f, 0.66f, 0.86f, 0.14f);
        pen.filled(0.94f, 0.06f, 0.6f, 0.14f, 0.86f, 0.4f);
    }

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

    private static void droplet(Pen pen) {
        Path path = pen.path();
        try {
            path.addArc(pen.u * 0.2f, pen.u * 0.42f, pen.u * 0.6f, pen.u * 0.6f, 200, 140);
            path.lineTo(pen.u * 0.5f, pen.u * 0.08f);
            path.close();
            pen.gc.fillPath(path);
        } finally {
            path.dispose();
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
