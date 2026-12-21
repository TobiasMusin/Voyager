package io.github.tomusin.voyager.viewer.render;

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
     * <p>The raw step is the cell target in world units, {@code pixels · worldUnitsPerPixel}, and the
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
     * the part — a grid that ends at the silhouette looks like a decal on the part rather than the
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
     * The grid's vertices, interleaved position then colour, ready for one {@code GL_LINES} call.
     *
     * <p>Lines run at multiples of {@code step} from the world origin, which is what aligns them with
     * the authored coordinates and with the axis lines. The axis lines are written last so they land
     * on top of the grid wherever they coincide.</p>
     *
     * @param centerX middle of the enclosing box in x
     * @param plane   the height from {@link #planeHeight}
     * @param centerZ middle of the enclosing box in z
     * @param sizeY   the box's height, which sets how tall the vertical axis line is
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
        // Two lines per grid line, two grid directions, three axis lines, and a little slack so the
        // growth branch below never runs in practice.
        float[] out = new float[(2 * MAXIMALE_LINIEN + 3) * 2 * FLOATS_PER_VERTEX];
        int at = 0;

        float minX = centerX - reach;
        float maxX = centerX + reach;
        float minZ = centerZ - reach;
        float maxZ = centerZ + reach;
        int limit = (int) Math.min(MAXIMALE_LINIEN, Math.floor(2.0 * reach / step) + 2.0);

        // Lines parallel to z, placed at whole multiples of the step in x.
        int firstK = (int) Math.ceil(minX / step - 1e-4);
        for (int i = 0; i < limit; i++) {
            float x = (firstK + i) * step;
            if (x > maxX + 1e-4f) {
                break;
            }
            at = addLine(out, at, x, plane, minZ, x, plane, maxZ, RASTER_FARBE, DECKKRAFT_RASTER);
        }
        // Lines parallel to x, placed at whole multiples of the step in z.
        int firstL = (int) Math.ceil(minZ / step - 1e-4);
        for (int i = 0; i < limit; i++) {
            float z = (firstL + i) * step;
            if (z > maxZ + 1e-4f) {
                break;
            }
            at = addLine(out, at, minX, plane, z, maxX, plane, z, RASTER_FARBE, DECKKRAFT_RASTER);
        }

        // The two axes lying in the plane, then the vertical one. Written last so they read over the
        // grid, and long enough to span the grid so they are not mistaken for a cell edge.
        at = addLine(out, at, minX, plane, 0.0f, maxX, plane, 0.0f, ACHSE_X, DECKKRAFT_ACHSE);
        at = addLine(out, at, 0.0f, plane, minZ, 0.0f, plane, maxZ, ACHSE_Z, DECKKRAFT_ACHSE);
        at = addLine(out, at, 0.0f, plane, 0.0f, 0.0f, plane + Math.max(sizeY, 0.0f), 0.0f, ACHSE_Y,
                DECKKRAFT_ACHSE);

        float[] packed = new float[at];
        System.arraycopy(out, 0, packed, 0, at);
        return packed;
    }

    /**
     * The radius the grid fades over, measured from the middle of the scene.
     *
     * <p>The fade is centred on the scene rather than on the camera so the grid looks the same however
     * the part is orbited; a fade centred on the eye would slide across the floor as the camera turns.
     * The radius is the reach, so the outermost ring of cells is where the lines have faded out
     * entirely and there is no edge to see.</p>
     */
    public static float fadeRadius(float reach) {
        return Math.max(reach, 1e-3f);
    }

    private static int addLine(float[] out, int at, float x0, float y0, float z0, float x1, float y1,
            float z1, float[] rgb, float alpha) {
        at = write(out, at, x0, y0, z0, rgb, alpha);
        return write(out, at, x1, y1, z1, rgb, alpha);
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
