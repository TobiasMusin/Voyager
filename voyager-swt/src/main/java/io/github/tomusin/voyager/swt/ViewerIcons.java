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
        /** A camera on a stand: the view stays put while a part is moved. */
        CAMERA_HOLD,
        /** A pointer: pick things. */
        CURSOR,
        /** A four-way arrow: shift things. */
        MOVE,
        /** A box with an arrow out of a corner: change size. */
        SCALE,
        /** Two arrow heads on a line: gather the children back in. */
        COLLAPSE,
        /** A drop of paint: the colour the user chose. */
        DROPLET
    }

    private record Key(Glyph glyph, String caption) {
    }

    /** Blank rows between a glyph and the word under it, in pixels. */
    static final int CAPTION_GAP = 3;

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
        return cached(new Key(glyph, null), () -> paint(glyph, null));
    }

    /**
     * The picture for {@code glyph} with {@code caption} painted under it.
     *
     * <p>The word is part of the picture because SWT has nowhere else to put it. A {@code Button}
     * draws text beside its image, never below it, and a {@code ToolBar} laid out vertically is one
     * tall column that refuses to wrap into a grid of them. Painting the two together is the only way
     * to get the shape over the word, and it keeps them the same colour and the same font as the rest
     * of the panel for free.</p>
     */
    Image image(Glyph glyph, String caption) {
        return cached(new Key(glyph, caption), () -> paint(glyph, caption));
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
     */
    private Image paint(Glyph glyph, String caption) {
        Point extent = caption == null ? null : measure(device, caption);
        int width = extent == null ? size : Math.max(size, extent.x);
        int band = extent == null ? 0 : Math.max(fontHeight, extent.y);
        int height = size + CAPTION_GAP * (caption == null ? 0 : 1) + band;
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
            gc.setLineWidth(Math.max(1, Math.round(size / 16f)));
            // A long word makes the picture wider than the glyph; the glyph stays centred over it.
            Pen pen = new Pen(gc, size, device, (width - size) / 2);
            switch (glyph) {
                case EYE -> eye(pen);
                case RESET -> reset(pen);
                case DISCARD -> discard(pen);
                case CAMERA -> camera(pen);
                case FIT_ALL -> brackets(pen, false);
                case FIT_SELECTION -> brackets(pen, true);
                case FLIP -> flip(pen);
                case GRID -> grid(pen);
                case CAMERA_HOLD -> cameraHold(pen);
                case CURSOR -> cursor(pen);
                case MOVE -> move(pen);
                case SCALE -> scale(pen);
                case COLLAPSE -> collapse(pen);
                case DROPLET -> droplet(pen);
            }
            if (caption != null) {
                gc.setFont(device.getSystemFont());
                // Transparent, or drawText would fill the whole text extent with the background
                // colour - which is white here, and would print a solid bar instead of a word.
                gc.drawText(caption, (width - extent.x) / 2, size + CAPTION_GAP, true);
            }
        } finally {
            gc.dispose();
        }
        try {
            ImageData deck = stencil.getImageData();
            RGB ink = device.getSystemColor(SWT.COLOR_WIDGET_FOREGROUND).getRGB();
            byte[] alpha = new byte[width * height];
            for (int i = 0; i < alpha.length; i++) {
                alpha[i] = (byte) deck.palette.getRGB(deck.getPixel(i % width, i / width)).red;
            }
            ImageData out = filled(palette, width, height);
            int pixel = palette.getPixel(ink);
            for (int i = 0; i < alpha.length; i++) {
                out.setPixel(i % width, i / width, pixel);
            }
            out.alphaData = alpha;
            return new Image(device, out);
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
        private final Device device;

        Pen(GC gc, int size, Device device, int dx) {
            this.gc = gc;
            this.u = size;
            this.device = device;
            this.dx = dx;
        }

        /** A fresh path, which the caller must dispose. */
        Path path() {
            return new Path(device);
        }

        void line(float x1, float y1, float x2, float y2) {
            gc.drawLine(dx + Math.round(x1 * u), Math.round(y1 * u), dx + Math.round(x2 * u),
                    Math.round(y2 * u));
        }

        void disc(float cx, float cy, float r) {
            int d = Math.max(1, Math.round(2 * r * u));
            gc.fillOval(dx + Math.round((cx - r) * u), Math.round((cy - r) * u), d, d);
        }

        void ring(float cx, float cy, float r) {
            int d = Math.max(1, Math.round(2 * r * u));
            gc.drawOval(dx + Math.round((cx - r) * u), Math.round((cy - r) * u), d, d);
        }

        void rect(float x1, float y1, float x2, float y2) {
            gc.drawRectangle(dx + Math.round(x1 * u), Math.round(y1 * u), Math.round((x2 - x1) * u),
                    Math.round((y2 - y1) * u));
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
                path.moveTo(dx + points[0] * u, points[1] * u);
                for (int i = 2; i + 1 < points.length; i += 2) {
                    path.lineTo(dx + points[i] * u, points[i + 1] * u);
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

    private static void reset(Pen pen) {
        // SWT measures angles from 3 o'clock counter-clockwise with y pointing down, so
        // 60..330 leaves the gap at the top right, where the head of the arrow sits.
        Path arc = pen.path();
        try {
            arc.addArc(pen.u * 0.14f, pen.u * 0.2f, pen.u * 0.64f, pen.u * 0.64f, 60, 270);
            pen.gc.drawPath(arc);
        } finally {
            arc.dispose();
        }
        float x = pen.headX(0.46f, 0.32f, 60);
        float y = pen.headY(0.52f, 0.32f, 60);
        pen.filled(x - 0.04f, y - 0.2f, x + 0.18f, y - 0.04f, x - 0.07f, y + 0.08f);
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
     * A camera on a tripod. The stand is the whole point: the viewer is bolted down and
     * the part slides underneath it. The body is the {@link Glyph#CAMERA} glyph shrunk
     * into the top two thirds so the legs have room.
     */
    private static void cameraHold(Pen pen) {
        pen.rect(0.10f, 0.22f, 0.60f, 0.56f);
        pen.outline(0.60f, 0.30f, 0.88f, 0.18f, 0.88f, 0.58f, 0.60f, 0.46f);
        pen.ring(0.35f, 0.39f, 0.11f);
        pen.line(0.35f, 0.56f, 0.35f, 0.66f);
        pen.line(0.35f, 0.66f, 0.16f, 0.92f);
        pen.line(0.35f, 0.66f, 0.54f, 0.92f);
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

    private static void collapse(Pen pen) {
        pen.line(0.5f, 0.3f, 0.5f, 0.7f);
        pen.filled(0.5f, 0.08f, 0.32f, 0.32f, 0.68f, 0.32f);
        pen.filled(0.5f, 0.92f, 0.32f, 0.68f, 0.68f, 0.68f);
        pen.line(0.1f, 0.5f, 0.9f, 0.5f);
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
}
