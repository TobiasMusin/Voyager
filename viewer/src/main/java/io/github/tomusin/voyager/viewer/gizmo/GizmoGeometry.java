package io.github.tomusin.voyager.viewer.gizmo;

import io.github.tomusin.voyager.core.hub.RenderScene.Axis;
import io.github.tomusin.voyager.core.render.gizmo.GizmoHandle;
import io.github.tomusin.voyager.core.render.gizmo.GizmoLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Die Dreiecke eines Gizmos, fertig zum Hochladen auf die Grafikkarte.
 *
 * <p>Ein Achsengriff ist ein Zylinder mit einer Kegelspitze, eine Ebenen-Platte ein doppelt
 * gelegtes Quadrat (damit es von beiden Seiten gleich aussieht) und der gleichmäßige Griff ein
 * Würfel. Die Daten sind verschachtelt gespeichert: je Vertex Position (3), Normale (3) und Farbe
 * (4) — zehn Floats, ein Puffer.</p>
 *
 * <p>Das Gizmo wird ohne Beleuchtung gezeichnet; die Normale dient nur dem dezenten Randglanz im
 * Shader.</p>
 */
public final class GizmoGeometry {

    /** Kanten eines Zylinders oder Kegels. */
    private static final int SEGMENTE = 14;

    /**
     * Durchsichtigkeit eines Griffs, über den der Cursor nicht geht.
     *
     * <p>Ein Gizmo aus sechs gleich lauten Griffen ist schwer zu lesen: man sieht nicht, welcher gerade
     * gemeint ist. Die ruhenden Griffe treten deshalb zurück, und nur der Griff unter dem Cursor tritt
     * heraus — siehe {@link #DECKKRAFT_AKTIV}.</p>
     */
    private static final float DECKKRAFT_RUHIG = 0.62f;

    /** Durchsichtigkeit des Griffs, über den der Cursor geht. */
    private static final float DECKKRAFT_AKTIV = 0.95f;

    /**
     * Anteil Weiß, der in die ruhenden Farben gemischt wird.
     *
     * <p>Zurücktreten heißt nicht abdunkeln: ein blasses Rot liest sich noch als Rot, ein dunkles Rot
     * als Schatten. Gemischt wird zu jedem Kanal derselbe Anteil Weiß, wodurch die Farbe verblasst, statt
     * ihre Wirkung zu verlieren.</p>
     */
    private static final float ABBLASS_ANTAIL = 0.18f;

    /**
     * Halbe Dicke des Schaftes als Anteil an der halben Dicke des Griffes.
     *
     * <p>Der Schaft soll deutlich dünner sein als die Spitze, die auf ihm sitzt — sonst ist der Griff
     * ein Stab ohne Pfeil, und man sieht nicht, wo die greifbare Spitze endet.</p>
     */
    public static final float SCHAFT_ANTAIL = 0.30f;

    /**
     * Ein Schaft wird auf dem Bildschirm nie dünner als diese Breite in Pixeln gezeichnet.
     *
     * <p>Nur damit er nicht verschwindet: dünner als ein Pixel wäre unsichtbar, und ein zu fetter Strich
     * wäre wieder ein Stab statt eines Pfeils. Die greifbare Fläche ist bewusst größer — siehe
     * {@link GizmoHitTest#MINDESTBREITE_PX}. Wer knapp neben einem dünnen Schaft klickt, meint ihn.</p>
     */
    private static final float DICKE_MINDEST_PX = 3.0f;

    /** Anteil der Grifflänge, den die Spitze höchstens einnehmen darf. */
    private static final float SPITZEN_ANTAIL = 0.30f;

    /** Die Spitze ist mindestens so hoch wie das Vielfache dieser Dicke. */
    private static final float SPITZEN_ZU_DICKE = 3.6f;

    /** Halbe Breite der Spitze als Vielfaches der halben Dicke des Griffes. */
    private static final float SPITZEN_BREITE = 2.2f;

    /** Zehner-Schritt: Position, Normale, Farbe. */
    private static final int SCHRITT = 10;

    private GizmoGeometry() {
    }

    /**
     * Ein verschachtelter Vertex-Puffer mit der doppelten Zahl an Floats.
     *
     * @param layout             das anzuzeigende Gizmo
     * @param worldUnitsPerPixel Welt-Einheiten pro Pixel des Bildes, in dem das Gizmo erscheint;
     *                           {@code 0}, wenn das nicht bekannt ist
     * @return die Vertexdaten, leer, wenn das Gizmo keine Griffe hat
     */
    public static float[] interleaved(GizmoLayout layout, float worldUnitsPerPixel) {
        return interleaved(layout, worldUnitsPerPixel, null);
    }

    /**
     * Ein verschachtelter Vertex-Puffer, in dem der Griff unter dem Cursor herausgehoben ist.
     *
     * <p>Der hervorgehobene Griff muss nicht derselbe Datensatz sein, den das Layout trägt: das Gizmo
     * wird für jeden Rahmen um die Auswahl neu gebaut, während der Cursor über mehreren Rahmen an
     * derselben Stelle bleibt. Verglichen wird deshalb der Griff, nicht seine Lage — derselbe Typ auf
     * denselben Achsen. Ein hervorgehobener Griff, den dieses Layout nicht zeichnet, hebt nichts hervor;
     * ein anderer Griff als angesprungener Achse wäre eine Lüge über das, was der Cursor trifft.</p>
     *
     * @param layout             das anzuzeigende Gizmo
     * @param worldUnitsPerPixel Welt-Einheiten pro Pixel des Bildes, in dem das Gizmo erscheint;
     *                           {@code 0}, wenn das nicht bekannt ist
     * @param hovered            der Griff, über dem der Cursor steht; {@code null} für keinen
     * @return die Vertexdaten, leer, wenn das Gizmo keine Griffe hat
     */
    public static float[] interleaved(GizmoLayout layout, float worldUnitsPerPixel, GizmoHandle hovered) {
        Objects.requireNonNull(layout, "layout");
        List<Float> out = new ArrayList<>(512);
        float mindestDicke = mindesteZeichenHalbeDicke(worldUnitsPerPixel);
        for (GizmoHandle handle : layout.handles()) {
            float[] farbe = farbe(handle, gleicherGriff(handle, hovered));
            switch (handle.type()) {
                case MOVE_AXIS -> {
                    // Der Schaft wird dünn gezeichnet, die Spitze richtet sich nach ihm: eine Spitze,
                    // die dünner wäre als der Stab, den sie krönt, wäre kein Pfeil mehr.
                    float schaft = Math.max(handle.radius() * SCHAFT_ANTAIL, mindestDicke);
                    float dicke = Math.max(handle.radius(), schaft);
                    float hoehe = spitzenHoehe(handle, dicke);
                    stange(out, handle, farbe, schaft, handle.length() - hoehe);
                    kegel(out, handle, farbe, dicke, hoehe);
                }
                case SCALE_AXIS -> stange(out, handle, farbe,
                        Math.max(handle.radius(), mindestDicke), handle.length());
                case MOVE_PLANE -> platte(out, handle, farbe);
                case SCALE_UNIFORM -> wuerfel(out, handle, farbe);
            }
        }
        float[] daten = new float[out.size()];
        for (int i = 0; i < daten.length; i++) {
            daten[i] = out.get(i);
        }
        return daten;
    }

    /** Die Zahl der Vertexe, die {@link #interleaved(GizmoLayout, float)} erzeugt. */
    public static int vertexCount(GizmoLayout layout, float worldUnitsPerPixel) {
        return interleaved(layout, worldUnitsPerPixel).length / SCHRITT;
    }

    /** Die Zahl der Vertexe, die {@link #interleaved(GizmoLayout, float, GizmoHandle)} erzeugt. */
    public static int vertexCount(GizmoLayout layout, float worldUnitsPerPixel, GizmoHandle hovered) {
        return interleaved(layout, worldUnitsPerPixel, hovered).length / SCHRITT;
    }

    /**
     * Ob ein Griff desselben Griffs wie ein anderer ist — dieselbe Form auf denselben Achsen, gleichgültig
     * wo beide gerade sitzen.
     */
    private static boolean gleicherGriff(GizmoHandle handle, GizmoHandle other) {
        return other != null && handle.type() == other.type() && handle.axis() == other.axis()
                && handle.secondAxis() == other.secondAxis();
    }

    /**
     * Die halbe Dicke, die ein Stab mindestens haben soll, damit man ihn sieht.
     *
     * <p>Diese Untergrenze ist eine Zeichen- und keine Greifgrenze: sie hält den Schaft bei etwa
     * {@value #DICKE_MINDEST_PX} Pixeln, damit er auch aus der Entfernung ein Strich bleibt. Die greifbare
     * Fläche ist größer ({@link GizmoHitTest#MINDESTBREITE_PX}) — ein Cursor, der knapp neben einem dünnen
     * Pfeil landet, meint diesen Pfeil. {@code 0} (und damit keine Untergrenze) bei einer unbekannten oder
     * unsinnigen Bildgröße.</p>
     */
    private static float mindesteZeichenHalbeDicke(float worldUnitsPerPixel) {
        return worldUnitsPerPixel > 0.0f ? DICKE_MINDEST_PX * 0.5f * worldUnitsPerPixel : 0.0f;
    }

    /**
     * Die Farbe eines Griffs: kräftig, wenn der Cursor darauf steht, verblasst sonst.
     *
     * <p>Der Shader mischt die Vertexfarbe über das Bild und gibt ihre Durchsichtigkeit weiter, was hier
     * also ohne ihn reicht: ruhende Griffe sind blasser und durchsichtiger, der aktive farbig und fast
     * deckend.</p>
     */
    private static float[] farbe(GizmoHandle handle, boolean aktiv) {
        float[] kern;
        if (handle.axis() == null) {
            kern = new float[] {0.86f, 0.86f, 0.86f};
        } else {
            kern = switch (handle.axis().label()) {
                case "X" -> new float[] {0.95f, 0.26f, 0.26f};
                case "Y" -> new float[] {0.30f, 0.85f, 0.32f};
                default -> new float[] {0.28f, 0.52f, 0.98f};
            };
        }
        if (aktiv) {
            return new float[] {kern[0], kern[1], kern[2], DECKKRAFT_AKTIV};
        }
        return new float[] {
                kern[0] + (1.0f - kern[0]) * ABBLASS_ANTAIL,
                kern[1] + (1.0f - kern[1]) * ABBLASS_ANTAIL,
                kern[2] + (1.0f - kern[2]) * ABBLASS_ANTAIL,
                DECKKRAFT_RUHIG};
    }

    /**
     * Die Höhe der Kegelspitze: ein fester Anteil der Grifflänge, aber hoch genug, damit die Spitze
     * auch an einem kurzen Griff wie eine Pfeilspitze aussieht.
     */
    private static float spitzenHoehe(GizmoHandle handle, float dicke) {
        return Math.min(handle.length() * SPITZEN_ANTAIL, Math.max(dicke * SPITZEN_ZU_DICKE, 1.0e-6f));
    }

    /**
     * Der Schaft: ein Zylinder vom Griffanfang in Griffrichtung.
     *
     * @param laenge wie weit der Schaft reicht; ein Pfeil gibt hier die Länge bis zum Fuß seiner
     *               Spitze an, damit kein Zylinderende durch die Pfeilspitze wächst
     */
    private static void stange(List<Float> out, GizmoHandle handle, float[] farbe, float radius, float laenge) {
        float[] richtung = richtung(handle);
        float[] quer = new float[3];
        float[] quer2 = new float[3];
        quer(richtung, quer, quer2);
        if (laenge <= 0.0f || radius <= 0.0f) {
            return;
        }
        float[] ende = {handle.centerX() + richtung[0] * laenge,
                handle.centerY() + richtung[1] * laenge,
                handle.centerZ() + richtung[2] * laenge};
        for (int s = 0; s < SEGMENTE; s++) {
            float a0 = winkel(s);
            float a1 = winkel(s + 1);
            float[] n0 = {quer[0] * cos(a0) + quer2[0] * sin(a0),
                    quer[1] * cos(a0) + quer2[1] * sin(a0),
                    quer[2] * cos(a0) + quer2[2] * sin(a0)};
            float[] n1 = {quer[0] * cos(a1) + quer2[0] * sin(a1),
                    quer[1] * cos(a1) + quer2[1] * sin(a1),
                    quer[2] * cos(a1) + quer2[2] * sin(a1)};
            float[] p0 = punkt(handle.centerX(), handle.centerY(), handle.centerZ(), n0, radius);
            float[] p1 = punkt(handle.centerX(), handle.centerY(), handle.centerZ(), n1, radius);
            float[] q0 = punkt(ende[0], ende[1], ende[2], n0, radius);
            float[] q1 = punkt(ende[0], ende[1], ende[2], n1, radius);
            dreieck(out, p0, n0, farbe, q0, n0, farbe, q1, n1, farbe);
            dreieck(out, p0, n0, farbe, q1, n1, farbe, p1, n1, farbe);
        }
    }

    /** Die Spitze: ein Kegel, dessen Spitze auf dem Griffende sitzt. */
    private static void kegel(List<Float> out, GizmoHandle handle, float[] farbe, float dicke, float hoehe) {
        float[] richtung = richtung(handle);
        float[] quer = new float[3];
        float[] quer2 = new float[3];
        quer(richtung, quer, quer2);
        float radius = dicke * SPITZEN_BREITE;
        if (handle.length() <= 0.0f || radius <= 0.0f) {
            return;
        }
        float[] basis = {handle.tipX() - richtung[0] * hoehe,
                handle.tipY() - richtung[1] * hoehe,
                handle.tipZ() - richtung[2] * hoehe};
        float[] spitze = {handle.tipX(), handle.tipY(), handle.tipZ()};
        for (int s = 0; s < SEGMENTE; s++) {
            float a0 = winkel(s);
            float a1 = winkel(s + 1);
            float[] n0 = {quer[0] * cos(a0) + quer2[0] * sin(a0),
                    quer[1] * cos(a0) + quer2[1] * sin(a0),
                    quer[2] * cos(a0) + quer2[2] * sin(a0)};
            float[] n1 = {quer[0] * cos(a1) + quer2[0] * sin(a1),
                    quer[1] * cos(a1) + quer2[1] * sin(a1),
                    quer[2] * cos(a1) + quer2[2] * sin(a1)};
            float[] c0 = punkt(basis[0], basis[1], basis[2], n0, radius);
            float[] c1 = punkt(basis[0], basis[1], basis[2], n1, radius);
            float[] rand = {(n0[0] + n1[0]) * 0.5f, (n0[1] + n1[1]) * 0.5f, (n0[2] + n1[2]) * 0.5f};
            dreieck(out, spitze, rand, farbe, c0, rand, farbe, c1, rand, farbe);
            dreieck(out, basis, rand, farbe, c1, rand, farbe, c0, rand, farbe);
        }
    }

    /** Eine quadratische Platte, von beiden Seiten mit je eigener Normale. */
    private static void platte(List<Float> out, GizmoHandle handle, float[] farbe) {
        Axis normal = handle.axis();
        Axis erste = handle.planeFirstAxis();
        Axis zweite = handle.planeSecondAxis();
        if (normal == null || erste == null || zweite == null) {
            return;
        }
        float half = handle.radius();
        float ox = handle.centerX();
        float oy = handle.centerY();
        float oz = handle.centerZ();
        float[] ecke00 = ecke(ox, oy, oz, erste, zweite, -half, -half);
        float[] ecke10 = ecke(ox, oy, oz, erste, zweite, half, -half);
        float[] ecke11 = ecke(ox, oy, oz, erste, zweite, half, half);
        float[] ecke01 = ecke(ox, oy, oz, erste, zweite, -half, half);
        float[] n = {normal.x(), normal.y(), normal.z()};
        float[] gegen = {-n[0], -n[1], -n[2]};
        dreieck(out, ecke00, n, farbe, ecke10, n, farbe, ecke11, n, farbe);
        dreieck(out, ecke00, n, farbe, ecke11, n, farbe, ecke01, n, farbe);
        dreieck(out, ecke00, gegen, farbe, ecke11, gegen, farbe, ecke10, gegen, farbe);
        dreieck(out, ecke00, gegen, farbe, ecke01, gegen, farbe, ecke11, gegen, farbe);
    }

    /** Der gleichmäßige Griff: ein Würfel um die Auswahlmitte. */
    private static void wuerfel(List<Float> out, GizmoHandle handle, float[] farbe) {
        float half = handle.radius();
        if (half <= 0.0f) {
            return;
        }
        float cx = handle.centerX();
        float cy = handle.centerY();
        float cz = handle.centerZ();
        float[] hx = {1.0f, 0.0f, 0.0f};
        float[] hy = {0.0f, 1.0f, 0.0f};
        float[] hz = {0.0f, 0.0f, 1.0f};
        for (int achse = 0; achse < 3; achse++) {
            float[] n = achse == 0 ? hx : achse == 1 ? hy : hz;
            float[] u = achse == 0 ? hy : achse == 1 ? hz : hx;
            float[] v = achse == 0 ? hz : achse == 1 ? hx : hy;
            for (int vorzeichen = -1; vorzeichen <= 1; vorzeichen += 2) {
                float[] mitte = {cx + n[0] * half * vorzeichen, cy + n[1] * half * vorzeichen,
                        cz + n[2] * half * vorzeichen};
                float[] flaeche = {n[0] * vorzeichen, n[1] * vorzeichen, n[2] * vorzeichen};
                float[] a = eckeRelativ(mitte, u, v, -half, -half);
                float[] b = eckeRelativ(mitte, u, v, half, -half);
                float[] c = eckeRelativ(mitte, u, v, half, half);
                float[] d = eckeRelativ(mitte, u, v, -half, half);
                dreieck(out, a, flaeche, farbe, b, flaeche, farbe, c, flaeche, farbe);
                dreieck(out, a, flaeche, farbe, c, flaeche, farbe, d, flaeche, farbe);
            }
        }
    }

    private static float[] ecke(float ox, float oy, float oz, Axis erste, Axis zweite, float s, float t) {
        return new float[] {
                ox + erste.x() * s + zweite.x() * t,
                oy + erste.y() * s + zweite.y() * t,
                oz + erste.z() * s + zweite.z() * t};
    }

    private static float[] eckeRelativ(float[] mitte, float[] u, float[] v, float s, float t) {
        return new float[] {
                mitte[0] + u[0] * s + v[0] * t,
                mitte[1] + u[1] * s + v[1] * t,
                mitte[2] + u[2] * s + v[2] * t};
    }

    /** Die Einheitsrichtung des Griffs; (0,0,1) bei einem Griff ohne Länge. */
    private static float[] richtung(GizmoHandle handle) {
        float dx = handle.tipX() - handle.centerX();
        float dy = handle.tipY() - handle.centerY();
        float dz = handle.tipZ() - handle.centerZ();
        float laenge = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (laenge <= 1.0e-9f) {
            return new float[] {0.0f, 0.0f, 1.0f};
        }
        return new float[] {dx / laenge, dy / laenge, dz / laenge};
    }

    /** Zwei Einheitsvektoren senkrecht zu {@code richtung}. */
    private static void quer(float[] richtung, float[] out1, float[] out2) {
        float[] hilfs = Math.abs(richtung[1]) < 0.9f
                ? new float[] {0.0f, 1.0f, 0.0f}
                : new float[] {1.0f, 0.0f, 0.0f};
        kreuz(richtung, hilfs, out1);
        laengeNormale(out1);
        kreuz(richtung, out1, out2);
        laengeNormale(out2);
    }

    private static void kreuz(float[] a, float[] b, float[] out) {
        out[0] = a[1] * b[2] - a[2] * b[1];
        out[1] = a[2] * b[0] - a[0] * b[2];
        out[2] = a[0] * b[1] - a[1] * b[0];
    }

    private static void laengeNormale(float[] v) {
        float laenge = (float) Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
        if (laenge > 1.0e-9f) {
            v[0] /= laenge;
            v[1] /= laenge;
            v[2] /= laenge;
        }
    }

    private static float[] punkt(float x, float y, float z, float[] richtung, float radius) {
        return new float[] {x + richtung[0] * radius, y + richtung[1] * radius, z + richtung[2] * radius};
    }

    private static float winkel(int index) {
        return (float) (index * 2.0 * Math.PI / SEGMENTE);
    }

    private static float cos(float winkel) {
        return (float) Math.cos(winkel);
    }

    private static float sin(float winkel) {
        return (float) Math.sin(winkel);
    }

    private static void dreieck(
            List<Float> out,
            float ax, float ay, float az, float[] na, float[] farbeA,
            float bx, float by, float bz, float[] nb, float[] farbeB,
            float cx, float cy, float cz, float[] nc, float[] farbeC) {
        vertex(out, ax, ay, az, na, farbeA);
        vertex(out, bx, by, bz, nb, farbeB);
        vertex(out, cx, cy, cz, nc, farbeC);
    }

    private static void dreieck(
            List<Float> out,
            float[] a, float[] na, float[] farbeA,
            float[] b, float[] nb, float[] farbeB,
            float[] c, float[] nc, float[] farbeC) {
        dreieck(out, a[0], a[1], a[2], na, farbeA, b[0], b[1], b[2], nb, farbeB, c[0], c[1], c[2], nc,
                farbeC);
    }

    private static void vertex(List<Float> out, float x, float y, float z, float[] normal, float[] farbe) {
        out.add(x);
        out.add(y);
        out.add(z);
        out.add(normal[0]);
        out.add(normal[1]);
        out.add(normal[2]);
        out.add(farbe[0]);
        out.add(farbe[1]);
        out.add(farbe[2]);
        out.add(farbe[3]);
    }
}
