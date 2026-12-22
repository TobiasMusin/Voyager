package io.github.tomusin.voyager.core.render.gizmo;

import io.github.tomusin.voyager.core.BoundingBox;
import io.github.tomusin.voyager.core.hub.RenderScene.Axis;
import io.github.tomusin.voyager.core.hub.RenderScene.InteractionMode;
import java.util.List;
import java.util.Objects;

/**
 * Die Griffe eines Bewegungsgizmos: wo sie sitzen, wie lang sie sind und welche Bewegung sie
 * auslösen.
 *
 * <p>Ein Gizmo gehört zu genau einer Auswahl. Seine Griffe starten alle in der Mitte der Auswahl
 * und zeigen in die Achsen der Szene — die Kamera-Drehung bewegt sie also von selbst mit, ohne dass
 * das Gizmo eine eigene Orientierung kennt.</p>
 *
 * <p>Die Länge ist eine Bildschirmlänge, keine Modellänge: {@link #laenge()} folgt der Kamera, damit
 * ein Griff immer gleich groß auf dem Bildschirm erscheint, egal wie groß die Auswahl ist und wie nah
 * man herangezoomt hat. {@link #laengeFuer(float, int)} rechnet die gewünschte Pixelzahl in
 * Szenemaßeinheiten um.</p>
 *
 * <p>Der Mittelpunkt sitzt in der Mitte der Begrenzung der Auswahl. Das ist absichtlich derselbe
 * Punkt wie der Angelpunkt einer Skala in {@link io.github.tomusin.voyager.core.hub.RenderScene}: ein
 * Griff, der woanders gezeichnet würde als die Auswahl gestreckt wird, lässt sich nicht vorhersagbar
 * ziehen. Die Mitte der Begrenzung liegt außerdem immer innerhalb der Auswahl, während die Ursprünge
 * der Knoten in einer CAD-Datei oft beim Weltursprung der Datei liegen und die Griffe dann weit neben
 * dem Teil erschiene.</p>
 *
 * @param mode    Interaktionsmodus, aus dem das Gizmo gebaut wurde
 * @param centerX x-Koordinate der Griffmitten
 * @param centerY y-Koordinate der Griffmitten
 * @param centerZ z-Koordinate der Griffmitten
 * @param laenge  Länge eines Griffes in Szenemaßeinheiten
 * @param handles die Griffe, in Treffer-Reihenfolge (zuerst die feinen)
 */
public record GizmoLayout(
        InteractionMode mode,
        float centerX,
        float centerY,
        float centerZ,
        float laenge,
        List<GizmoHandle> handles) {

    /** Länge eines Griffes in Pixeln, die er auf dem Bildschirm füllen soll. */
    private static final float GEWUENSCHTE_PIXEL = 64.0f;

    /** Anteil der kürzeren Bildschirmseite, den ein Griff nie überschreiten darf. */
    private static final float MAXANTEIL_DER_SEITE = 0.4f;

    public GizmoLayout {
        Objects.requireNonNull(mode, "mode");
        handles = List.copyOf(handles);
    }

    /**
     * Baut das Gizmo zu einer Auswahl.
     *
     * @param bounds  Begrenzung der Auswahl, schon im Zeichensystem der Szene
     * @param mode    gewünschter Modus
     * @param laenge  Länge der Griffe in Szenemaßeinheiten
     * @return das Gizmo, oder ein Gizmo ohne Griffe, wenn die Begrenzung leer ist
     */
    public static GizmoLayout forSelection(BoundingBox bounds, InteractionMode mode, float laenge) {
        Objects.requireNonNull(bounds, "bounds");
        Objects.requireNonNull(mode, "mode");
        if (!bounds.isValid() || !(laenge > 0.0f)) {
            return new GizmoLayout(mode, 0.0f, 0.0f, 0.0f, 0.0f, List.of());
        }
        float cx = bounds.centerX();
        float cy = bounds.centerY();
        float cz = bounds.centerZ();
        float radius = laenge * 0.055f;
        List<GizmoHandle> handles = switch (mode) {
            case SELECT -> List.of();
            case TRANSLATE -> translateHandles(cx, cy, cz, laenge, radius);
            case SCALE -> scaleHandles(cx, cy, cz, laenge, radius);
        };
        return new GizmoLayout(mode, cx, cy, cz, laenge, handles);
    }

    /**
     * Die Länge, die ein Griff haben soll, damit er auf dem Bildschirm gut zu treffen ist.
     *
     * <p>Ein Griff füllt immer etwa {@value #GEWUENSCHTE_PIXEL} Pixel, unabhängig von der Größe der
     * Auswahl. Eine Untergrenze aus der Auswahl — wie groß das Teil auch ist — war der Fehler, den das
     * ersetzt: sie macht die Griffe um so größer, je größer das Teil ist, und ein großes Teil im
     * selben Ausschnitt bekommt dann Pfeile, die über den ganzen Bildschirm reichen. Nach oben nur durch
     * die Bildschirmseite begrenzt, damit ein Gizmo in einem sehr kleinen Ausschnitt nicht die halbe
     * Ansicht zerkratzt.</p>
     *
     * @param worldUnitsPerPixel Welt-Einheiten pro Pixel der aktuellen Kamera
     * @param viewportHeightPx   Höhe des Bildschirmausschnitts in Pixeln
     * @return die Länge in Szenemaßeinheiten, oder {@code 0}, wenn es keinen Ausschnitt gibt
     */
    public static float laengeFuer(float worldUnitsPerPixel, int viewportHeightPx) {
        if (!(worldUnitsPerPixel > 0.0f) || viewportHeightPx <= 0) {
            return 0.0f;
        }
        float pixel = Math.min(GEWUENSCHTE_PIXEL, viewportHeightPx * MAXANTEIL_DER_SEITE);
        return worldUnitsPerPixel * pixel;
    }

    private static List<GizmoHandle> translateHandles(float cx, float cy, float cz, float laenge, float radius) {
        float plattenAbstand = laenge * 0.34f;
        float halbeSeite = laenge * 0.26f;
        return List.of(
                axisHandle(GizmoHandleType.MOVE_AXIS, Axis.X, null, cx, cy, cz, laenge, radius),
                axisHandle(GizmoHandleType.MOVE_AXIS, Axis.Y, null, cx, cy, cz, laenge, radius),
                axisHandle(GizmoHandleType.MOVE_AXIS, Axis.Z, null, cx, cy, cz, laenge, radius),
                planeHandle(Axis.Z, Axis.X, Axis.Y, cx, cy, cz, plattenAbstand, halbeSeite),
                planeHandle(Axis.X, Axis.Y, Axis.Z, cx, cy, cz, plattenAbstand, halbeSeite),
                planeHandle(Axis.Y, Axis.Z, Axis.X, cx, cy, cz, plattenAbstand, halbeSeite));
    }

    private static List<GizmoHandle> scaleHandles(float cx, float cy, float cz, float laenge, float radius) {
        float dicke = laenge * 0.11f;
        // Der Würfel zuerst: alle drei Stäbe beginnen in derselben Mitte, also wäre er ohne diese
        // Reihenfolge nie zu treffen, obwohl man ihn sieht.
        return List.of(
                new GizmoHandle(GizmoHandleType.SCALE_UNIFORM, null, null,
                        cx, cy, cz, cx, cy, cz, laenge * 0.13f),
                axisHandle(GizmoHandleType.SCALE_AXIS, Axis.X, null, cx, cy, cz, laenge, dicke),
                axisHandle(GizmoHandleType.SCALE_AXIS, Axis.Y, null, cx, cy, cz, laenge, dicke),
                axisHandle(GizmoHandleType.SCALE_AXIS, Axis.Z, null, cx, cy, cz, laenge, dicke));
    }

    private static GizmoHandle axisHandle(
            GizmoHandleType type, Axis axis, Axis second, float cx, float cy, float cz, float laenge,
            float radius) {
        return new GizmoHandle(type, axis, second,
                cx, cy, cz,
                cx + axis.x() * laenge, cy + axis.y() * laenge, cz + axis.z() * laenge,
                radius);
    }

    /**
     * Eine quadratische Platte, die in der Ebene der beiden gegebenen Achsen liegt und um
     * {@code abstand} entlang der dritten Achse von der Mitte gerückt ist.
     */
    private static GizmoHandle planeHandle(
            Axis normal, Axis first, Axis second, float cx, float cy, float cz, float abstand,
            float halbeSeite) {
        float ox = cx + normal.x() * abstand;
        float oy = cy + normal.y() * abstand;
        float oz = cz + normal.z() * abstand;
        return new GizmoHandle(GizmoHandleType.MOVE_PLANE, normal, second,
                ox, oy, oz,
                ox + first.x() * halbeSeite + second.x() * halbeSeite,
                oy + first.y() * halbeSeite + second.y() * halbeSeite,
                oz + first.z() * halbeSeite + second.z() * halbeSeite,
                halbeSeite);
    }
}
