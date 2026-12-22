package io.github.tomusin.voyager.viewer.render;

import org.joml.Vector3f;

/**
 * The vertices of the ground grid a frame can paint under the part.
 *
 * <p>Kept apart from {@link Renderer} because everything here is arithmetic that has nothing to do
 * with a driver: where the plane sits, how far apart the lines are, how many of them fit. That is
 * exactly the part worth testing, and a test that needs an OpenGL context to check a spacing rule
 * would never get written.</p>
 *
 * <h2>Why the lines are where they are</h2>
 *
 * <p>Lines fall on multiples of the step measured from the world origin, not from the middle of the
 * part. A CAD author places features on round numbers of the file's units, so a grid tied to the
 * origin lets the eye read a distance off the picture, and it is what puts the coloured axis lines on
 * grid lines rather than between them. The plane itself is snapped down to a whole step for the same
 * reason: a part resting on a line looks placed rather than floating.</p>
 *
 * <h2>Why the step is a power of two</h2>
 *
 * <p>A step of 1, 2, 4, 8 units keeps the spacing honest and, more practically, keeps the grid stable
 * while the camera zooms: the step only changes at power-of-two zoom levels, so the grid does not
 * shimmer through a dozen spacings on the way in. The step is chosen so a cell is worth about
 * {@link #ZIEL_PX_PRO_ZELLE} pixels on screen, and it is capped by {@link #MAXIMALER_ABSTAND} so a
 * scene with no measured size still gets a grid.</p>
 */
public final class GroundGrid {

    /**
     * Floats per vertex: position, then colour. {@link #vertices} writes them in that order and the
     * vertex attrib pointers in {@link Renderer} read them back the same way.
     */
    public static final int FLOATS_PER_VERTEX = 7;

    /**
     * How wide a grid cell should look before the step doubles.
     *
     * <p>Small enough that the grid still reads as a grid rather than as a few stray lines, large
     * enough that a cell is never a handful of pixels wide and the picture turns into moire.</p>
     */
    static final float ZIEL_PX_PRO_ZELLE = 48.0f;

    /**
     * The widest a cell may ever be, in world units.
     *
     * <p>Guards a scene whose extent is unknown or degenerate: without a cap, a step derived from an
     * extent of zero would be zero and the grid would either vanish or repeat forever.</p>
     */
    static final float MAXIMALER_ABSTAND = 1.0e6f;

    /**
     * How many lines may run in one direction.
     *
     * <p>A bound on the work a frame does rather than on how the grid looks: at the target cell size
     * the count stays near {@code 2 * reach / step}, which is a few dozen. The cap only bites when the
     * camera is pushed absurdly close to the part, and there a grid that stops short is the honest
     * answer.</p>
     */
    static final int MAXIMALE_LINIEN = 96;

    /** Cells of grid beyond the part's footprint on each side. */
    static final int RAENDER_ZELLEN = 4;

    /** The alpha of a plain grid line. Faint: the grid is a reference, the part is the subject. */
    static final float DECKKRAFT_RASTER = 0.34f;

    /** The alpha of an axis line, which has to survive being drawn over the grid. */
    static final float DECKKRAFT_ACHSE = 0.85f;

    /** How many axis bands {@link #axisRibbons} writes, and the only grid geometry that is not grey. */
    static final int ACHSEN = 3;

    /**
     * How thick an axis band should look, in device pixels.
     *
     * <p>Two device pixels: wide enough to read as an axis among one-pixel grey lines, narrow enough
     * that it never looks like a painted bar. It is a width in pixels rather than in world units, so
     * {@link Renderer} converts it with the frame's {@code worldUnitsPerPixel} and the axes stay the
     * same thickness however far the camera is zoomed.</p>
     */
    static final float ACHSEN_BREITE_PX = 2.0f;

    /**
     * How far an axis band should reach from the middle of the picture, as a multiple of the picture's
     * diagonal.
     *
     * <p>One and a half diagonals: the most any point of the picture can be from its middle is half a
     * diagonal, so a band that runs this far out is still going at full strength as it leaves the window
     * and reads as an axis that carries on rather than as a bar with an end. Like the band's width, this
     * is a multiple of the picture's size rather than a number of world units, so {@link Renderer}
     * converts it with the frame's {@code worldUnitsPerPixel} and the axes reach the same distance on
     * screen at every zoom and in a capture of any size.</p>
     */
    static final float ACHSEN_REICHWEITE = 1.5f;

    /** The same axis palette the move handles use, so one colour means one axis everywhere. */
    static final float[] ACHSE_X = {0.95f, 0.26f, 0.26f};
    static final float[] ACHSE_Z = {0.28f, 0.52f, 0.98f};
    static final float[] ACHSE_Y = {0.30f, 0.85f, 0.32f};
    static final float[] RASTER_FARBE = {0.78f, 0.80f, 0.84f};

    private GroundGrid() {
    }

    /**
     * The world units one grid cell should span for a scene of this size seen at this zoom.
     *
     * <p>The raw step is the cell target in world units, {@code pixels Â· worldUnitsPerPixel}, and the
     * answer is the nearest power of two to it. Powers of two are chosen rather than 1/2/5 decades
     * because the grid then changes spacing at a handful of zoom levels and never in between.</p>
     *
     * @param extent             longest side of the enclosing box, in world units
     * @param worldUnitsPerPixel the width of a device pixel for the frame being drawn, or 0 when the
     *                           frame has no measurable size
     * @return a positive step, never above {@link #MAXIMALER_ABSTAND}
     */
    public static float step(float extent, float worldUnitsPerPixel) {
        float basis = worldUnitsPerPixel > 0.0f && Float.isFinite(worldUnitsPerPixel)
                ? ZIEL_PX_PRO_ZELLE * worldUnitsPerPixel
                : Math.max(extent, 1.0f) / 8.0f;
        if (!(basis > 0.0f) || !Float.isFinite(basis)) {
            basis = Math.max(extent, 1.0f) / 8.0f;
        }
        float exponent = (float) Math.round(Math.log((double) basis) / Math.log(2.0));
        // Math.pow of a rounded exponent is exact for the powers of two a float can hold, and the
        // clamp keeps a scene authored in absurd units out of infinity.
        float step = (float) Math.pow(2.0, exponent);
        if (!(step > 0.0f) || !Float.isFinite(step)) {
            step = basis;
        }
        return Math.min(step, MAXIMALER_ABSTAND);
    }

    /**
     * The height of the plane the grid is drawn on: the bottom of the part, snapped down to a whole
     * step so the part sits on a line rather than between two.
     */
    public static float planeHeight(float centerY, float sizeY, float step) {
        double bottom = (double) centerY - sizeY * 0.5;
        if (!(step > 0.0f) || !Float.isFinite(step) || !Double.isFinite(bottom)) {
            return (float) bottom;
        }
        return (float) (Math.floor(bottom / step) * step);
    }

    /**
     * How far the grid reaches from the middle of the scene in x and z.
     *
     * <p>Half the part's footprint plus {@link #RAENDER_ZELLEN} cells, so the grid always extends past
     * the part â€” a grid that ends at the silhouette looks like a decal on the part rather than the
     * floor it stands on. A scene with no geometry still gets a grid a few cells wide.</p>
     */
    public static float halfReach(float sizeX, float sizeZ, float step) {
        float reach = Math.max(sizeX, sizeZ) * 0.5f;
        if (!(reach > 0.0f) || !Float.isFinite(reach)) {
            reach = 0.0f;
        }
        return reach + RAENDER_ZELLEN * Math.max(step, 0.0f);
    }

    /**
     * The grey raster, interleaved position then colour, ready for one {@code GL_LINES} call.
     *
     * <p>Lines run at multiples of {@code step} from the world origin, which is what aligns them with
     * the authored coordinates and with the axis bands. The two raster lines that would fall exactly on
     * an axis are left out: a line drawn over a line at the same depth loses the depth test, and which
     * one wins is up to the driver. Leaving the gap means the axis is always the thing that is visible.</p>
     *
     * @param centerX middle of the enclosing box in x
     * @param plane   the height from {@link #planeHeight}
     * @param centerZ middle of the enclosing box in z
     * @param sizeY   the box's height, unused here; the vertical axis lives in {@link #axisRibbons}
     * @param step    the cell size from {@link #step}
     * @param reach   the half-width from {@link #halfReach}
     * @return a multiple of {@link #FLOATS_PER_VERTEX} floats; empty for a step or reach that makes
     *         no sense, which paints nothing rather than an infinite grid
     */
    public static float[] vertices(float centerX, float plane, float centerZ, float sizeY, float step,
            float reach) {
        if (!(step > 0.0f) || !Float.isFinite(step) || !Float.isFinite(reach) || reach <= 0.0f
                || !Float.isFinite(centerX) || !Float.isFinite(centerZ) || !Float.isFinite(plane)) {
            return new float[0];
        }
        // Two lines per grid line, two grid directions, and a little slack so the copy at the end
        // never has to grow.
        float[] out = new float[2 * MAXIMALE_LINIEN * 2 * FLOATS_PER_VERTEX];
        int at = 0;

        float minX = centerX - reach;
        float maxX = centerX + reach;
        float minZ = centerZ - reach;
        float maxZ = centerZ + reach;
        int limit = (int) Math.min(MAXIMALE_LINIEN, Math.floor(2.0 * reach / step) + 2.0);

        // Lines parallel to z, placed at whole multiples of the step in x. The line that would fall on
        // x=0 is left out: the z axis already runs there, and two lines at the same depth mean one of
        // them loses the depth test, which is how the axes used to vanish without a trace.
        int firstK = (int) Math.ceil(minX / step - 1e-4);
        for (int i = 0; i < limit; i++) {
            float x = (firstK + i) * step;
            if (x > maxX + 1e-4f) {
                break;
            }
            if (x == 0.0f) {
                continue;
            }
            at = addLine(out, at, x, plane, minZ, x, plane, maxZ, RASTER_FARBE, DECKKRAFT_RASTER);
        }
        // Lines parallel to x, placed at whole multiples of the step in z; the x axis owns z=0.
        int firstL = (int) Math.ceil(minZ / step - 1e-4);
        for (int i = 0; i < limit; i++) {
            float z = (firstL + i) * step;
            if (z > maxZ + 1e-4f) {
                break;
            }
            if (z == 0.0f) {
                continue;
            }
            at = addLine(out, at, minX, plane, z, maxX, plane, z, RASTER_FARBE, DECKKRAFT_RASTER);
        }

        float[] packed = new float[at];
        System.arraycopy(out, 0, packed, 0, at);
        return packed;
    }

    /**
     * The three axis bands, as triangles: two per band, six vertices per band, same interleaved
     * position-then-colour layout as {@link #vertices} so the grid's shader and vertex array serve both.
     *
     * <h2>Why bands and not lines</h2>
     *
     * <p>A wide line is the obvious way to make an axis stand out among one-pixel grey lines, and it is
     * unavailable: modern core-profile drivers refuse a line width above one. This driver answers
     * {@code glLineWidth(2)} with {@code GL_INVALID_OPERATION} and leaves the state at one, even though
     * it advertises an aliased line-width range of 1..10 — so a request-based implementation is not
     * merely thin, it is silently dead and poisons the error state of everything drawn after it. A band
     * made of two triangles is thick because it is geometry, which works on every driver.</p>
     *
     * <h2>Why the bands are camera-facing</h2>
     *
     * <p>They are extruded along {@code seitlich}, the direction that is both perpendicular to the axis
     * and perpendicular to the way the camera looks. That keeps the band {@link #ACHSEN_BREITE_PX} pixels
     * wide in the picture from every angle. Lying flat in the floor instead, the bands would vanish
     * edge-on as soon as the camera dropped to a low view, which is exactly when a floor reference is
     * most wanted.</p>
     *
     * @param centerX  middle of the enclosing box in x
     * @param plane    the height from {@link #planeHeight}
     * @param centerZ  middle of the enclosing box in z
     * @param sizeY    the box's height; the vertical band runs at least this tall, and as far as
     *                 {@code reach} so it too leaves the picture
     * @param reach    how far the bands run, from {@link #axisReach}; the raster's {@link #halfReach}
     *                 is the floor of that, never the other way round
     * @param halfWidth half the band's width in world units, i.e.
     *                  {@code ACHSEN_BREITE_PX / 2 · worldUnitsPerPixel}
     * @param towardsViewer the direction from the picture towards the eye, from
     *                      {@link Camera#viewDirectionTowardsViewer(Vector3f)}
     * @return six vertices per axis band, in the order x, z, y; empty when nothing could be built from
     *         the numbers given
     */
    public static float[] axisRibbons(float centerX, float plane, float centerZ, float sizeY, float reach,
            float halfWidth, Vector3f towardsViewer) {
        if (!Float.isFinite(reach) || reach <= 0.0f || !(halfWidth > 0.0f) || !Float.isFinite(halfWidth)
                || !Float.isFinite(centerX) || !Float.isFinite(centerZ) || !Float.isFinite(plane)
                || towardsViewer == null) {
            return new float[0];
        }
        float minX = centerX - reach;
        float maxX = centerX + reach;
        float minZ = centerZ - reach;
        float maxZ = centerZ + reach;

        float[] out = new float[ACHSEN * 6 * FLOATS_PER_VERTEX];
        int at = 0;
        // The two axes lying in the floor, then the vertical one, in the same order the gizmo and the
        // colours are listed so one colour keeps meaning one axis everywhere in the view.
        at = addRibbon(out, at, minX, plane, 0.0f, maxX, plane, 0.0f, 1.0f, 0.0f, 0.0f,
                towardsViewer, halfWidth, ACHSE_X);
        at = addRibbon(out, at, 0.0f, plane, minZ, 0.0f, plane, maxZ, 0.0f, 0.0f, 1.0f,
                towardsViewer, halfWidth, ACHSE_Z);
        at = addRibbon(out, at, 0.0f, plane, 0.0f, 0.0f,
                plane + Math.max(Math.max(sizeY, 0.0f), reach), 0.0f,
                0.0f, 1.0f, 0.0f, towardsViewer, halfWidth, ACHSE_Y);
        return out;
    }

    /**
     * The radius the grey raster fades over, measured from the middle of the scene.
     *
     * <p>The fade is centred on the scene rather than on the camera so the grid looks the same however
     * the part is orbited; a fade centred on the eye would slide across the floor as the camera turns.
     * The radius is the reach, so the outermost ring of cells is where the lines have faded out
     * entirely and there is no edge to see.</p>
     */
    public static float fadeRadius(float reach) {
        return Math.max(reach, 1e-3f);
    }

    /**
     * How far the axis bands run, which is further than the raster they lie on.
     *
     * <p>The raster is a measuring aid and stops a few cells past the part, where a ruler that went on
     * forever would be clutter. The axes are not a ruler but the statement of where the world origin is
     * and which way is up, and a band that ends in mid-picture reads as a bar laid on the floor — which
     * is what a captured hotspot used to show: a red line that stops a hand's width from the part. They
     * are therefore long enough to leave the picture: {@link #ACHSEN_REICHWEITE} times the picture's
     * diagonal in world units, never less than the raster's reach.</p>
     *
     * @param reach              the raster's half-width from {@link #halfReach}
     * @param width              the width of the frame being drawn, in device pixels
     * @param height             the height of the frame being drawn, in device pixels
     * @param worldUnitsPerPixel the width of a device pixel for the frame being drawn
     * @return the reach of the bands, at least {@code reach}
     */
    public static float axisReach(float reach, int width, int height, float worldUnitsPerPixel) {
        float basis = reach > 0.0f && Float.isFinite(reach) ? reach : 0.0f;
        if (!(worldUnitsPerPixel > 0.0f) || !Float.isFinite(worldUnitsPerPixel)
                || width <= 0 || height <= 0) {
            return basis;
        }
        // The most any point of the picture can be from its middle is half the diagonal, so a band that
        // runs 1.5 diagonals out is still going as it leaves the window from wherever the origin sits.
        // The cap keeps a camera pulled absurdly far out from handing the vertex shader coordinates that
        // lose their precision.
        double diagonal = Math.sqrt((double) width * width + (double) height * height);
        float wanted = (float) (ACHSEN_REICHWEITE * diagonal * worldUnitsPerPixel);
        if (!(wanted > 0.0f) || !Float.isFinite(wanted)) {
            wanted = MAXIMALER_ABSTAND;
        }
        return Math.max(basis, Math.min(wanted, MAXIMALER_ABSTAND));
    }

    /**
     * The radius the axis bands fade over.
     *
     * <p>Their own, not the raster's: a band that fades on the raster's radius would stop being visible
     * long before it left the picture, which is the hard-edged stub the reach above exists to avoid.
     * Fading over the full reach means the band keeps its strength across the picture and thins out only
     * as it runs off the edge, so it reads as an axis that carries on rather than as a bar with an end.</p>
     */
    public static float axisFadeRadius(float axisReach) {
        return Math.max(axisReach, 1e-3f);
    }

    private static int addLine(float[] out, int at, float x0, float y0, float z0, float x1, float y1,
            float z1, float[] rgb, float alpha) {
        at = write(out, at, x0, y0, z0, rgb, alpha);
        return write(out, at, x1, y1, z1, rgb, alpha);
    }

    /**
     * Write one band as two triangles.
     *
     * <p>The side offset is {@code richtung × towardsViewer}, which is perpendicular to both, so the
     * band faces the camera rather than the floor. When the two are parallel — looking straight down the
     * vertical axis, say — the cross product collapses and the band would have no width at all; there a
     * fixed perpendicular does the job, since a band seen end-on is invisible either way and only the
     * width matters as soon as the view tilts.</p>
     */
    private static int addRibbon(float[] out, int at, float x0, float y0, float z0, float x1, float y1,
            float z1, float dirX, float dirY, float dirZ, Vector3f towardsViewer, float halfWidth,
            float[] rgb) {
        float vx = towardsViewer.x;
        float vy = towardsViewer.y;
        float vz = towardsViewer.z;
        float sx = dirY * vz - dirZ * vy;
        float sy = dirZ * vx - dirX * vz;
        float sz = dirX * vy - dirY * vx;
        double laenge = Math.sqrt((double) sx * sx + (double) sy * sy + (double) sz * sz);
        if (!(laenge > 1e-9)) {
            // The view runs along the axis. Cross it with the world axis least aligned with it, which
            // is the shortest way to guarantee a perpendicular that cannot collapse a second time —
            // crossing with "up" would, for the vertical axis itself.
            float hx = 0.0f, hy = 0.0f, hz = 0.0f;
            if (Math.abs(dirX) <= Math.abs(dirY) && Math.abs(dirX) <= Math.abs(dirZ)) {
                hx = 1.0f;
            } else if (Math.abs(dirY) <= Math.abs(dirZ)) {
                hy = 1.0f;
            } else {
                hz = 1.0f;
            }
            sx = dirY * hz - dirZ * hy;
            sy = dirZ * hx - dirX * hz;
            sz = dirX * hy - dirY * hx;
            laenge = Math.sqrt((double) sx * sx + (double) sy * sy + (double) sz * sz);
        }
        if (!(laenge > 1e-9)) {
            return at;
        }
        float ox = (float) (sx / laenge) * halfWidth;
        float oy = (float) (sy / laenge) * halfWidth;
        float oz = (float) (sz / laenge) * halfWidth;

        // Two triangles sharing the long edge. Winding is irrelevant: the grid is drawn with culling
        // left off, and a band two pixels wide on screen cannot show a seam either way.
        at = write(out, at, x0 - ox, y0 - oy, z0 - oz, rgb, DECKKRAFT_ACHSE);
        at = write(out, at, x1 - ox, y1 - oy, z1 - oz, rgb, DECKKRAFT_ACHSE);
        at = write(out, at, x1 + ox, y1 + oy, z1 + oz, rgb, DECKKRAFT_ACHSE);
        at = write(out, at, x0 - ox, y0 - oy, z0 - oz, rgb, DECKKRAFT_ACHSE);
        at = write(out, at, x1 + ox, y1 + oy, z1 + oz, rgb, DECKKRAFT_ACHSE);
        at = write(out, at, x0 + ox, y0 + oy, z0 + oz, rgb, DECKKRAFT_ACHSE);
        return at;
    }

    private static int write(float[] out, int at, float x, float y, float z, float[] rgb, float alpha) {
        out[at] = x;
        out[at + 1] = y;
        out[at + 2] = z;
        out[at + 3] = rgb[0];
        out[at + 4] = rgb[1];
        out[at + 5] = rgb[2];
        out[at + 6] = alpha;
        return at + FLOATS_PER_VERTEX;
    }
}
