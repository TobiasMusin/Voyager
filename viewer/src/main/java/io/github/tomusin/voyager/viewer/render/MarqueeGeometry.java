package io.github.tomusin.voyager.viewer.render;

/**
 * Screen-space geometry for the rubber-band selection rectangle.
 *
 * <p>The rectangle is drawn as flat triangles in device pixels (top-left origin), so it needs
 * neither depth testing nor a camera. A translucent fill makes the enclosed area readable over
 * bright geometry while the opaque border stays legible over dark geometry.
 */
public final class MarqueeGeometry {

    /** Position (2 floats) and rgba colour (4 floats) per vertex. */
    public static final int FLOATS_PER_VERTEX = 6;

    /** Border thickness in device pixels. */
    public static final float RAHMEN_BREITE_PX = 2.0f;

    /** Opacity of the area between the borders. */
    public static final float FUELLUNG_ALPHA = 0.16f;

    /** Blue: the rectangle replaces the selection. */
    public static final float[] FARBE_AUSWAHL = {0.16f, 0.55f, 1.0f, 0.9f};

    /** Orange: the rectangle adds to the selection. */
    public static final float[] FARBE_HINZU = {1.0f, 0.58f, 0.10f, 0.9f};

    private MarqueeGeometry() {
    }

    /**
     * @param x0      left edge in device pixels
     * @param y0      top edge in device pixels
     * @param x1      right edge in device pixels
     * @param y1      bottom edge in device pixels
     * @param additive true to tint the rectangle like a selection-adding gesture
     * @return interleaved position/colour triangles, empty when the rectangle is too small to see
     */
    public static float[] interleaved(float x0, float y0, float x1, float y1, boolean additive) {
        float left = Math.min(x0, x1);
        float right = Math.max(x0, x1);
        float top = Math.min(y0, y1);
        float bottom = Math.max(y0, y1);
        if (right - left < 1.0f || bottom - top < 1.0f) {
            return new float[0];
        }
        float[] farbe = additive ? FARBE_HINZU : FARBE_AUSWAHL;
        float breite = Math.min(RAHMEN_BREITE_PX, Math.min(right - left, bottom - top) * 0.5f);
        float[] daten = new float[5 * 6 * FLOATS_PER_VERTEX];
        int offset = 0;
        offset = writeRect(daten, offset, left, top, right, bottom,
                farbe[0], farbe[1], farbe[2], FUELLUNG_ALPHA);
        offset = writeRect(daten, offset, left, top, right, top + breite,
                farbe[0], farbe[1], farbe[2], farbe[3]);
        offset = writeRect(daten, offset, left, bottom - breite, right, bottom,
                farbe[0], farbe[1], farbe[2], farbe[3]);
        offset = writeRect(daten, offset, left, top + breite, left + breite, bottom - breite,
                farbe[0], farbe[1], farbe[2], farbe[3]);
        offset = writeRect(daten, offset, right - breite, top + breite, right, bottom - breite,
                farbe[0], farbe[1], farbe[2], farbe[3]);
        return daten;
    }

    private static int writeRect(float[] daten, int offset,
            float x0, float y0, float x1, float y1,
            float r, float g, float b, float a) {
        offset = writeVertex(daten, offset, x0, y0, r, g, b, a);
        offset = writeVertex(daten, offset, x1, y0, r, g, b, a);
        offset = writeVertex(daten, offset, x1, y1, r, g, b, a);
        offset = writeVertex(daten, offset, x0, y0, r, g, b, a);
        offset = writeVertex(daten, offset, x1, y1, r, g, b, a);
        return writeVertex(daten, offset, x0, y1, r, g, b, a);
    }

    private static int writeVertex(float[] daten, int offset,
            float x, float y, float r, float g, float b, float a) {
        daten[offset] = x;
        daten[offset + 1] = y;
        daten[offset + 2] = r;
        daten[offset + 3] = g;
        daten[offset + 4] = b;
        daten[offset + 5] = a;
        return offset + FLOATS_PER_VERTEX;
    }
}
