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
 * <p>Die Länge ist absichtlich von der Bildschirmdarstellung abhängig: {@link #laenge()} wächst mit
 * der Größe der Auswahl, hat aber eine Untergrenze, damit eine kleine Auswahl im Modell trotzdem
 * greifbare Griffe bekommt. {@link #laengeFuer(float, int, BoundingBox)} berechnet sie aus den
 * Welt-Einheiten pro Pixel der Kamera.</p>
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

    /** Anteil der Bildschirmdiagonalen, den ein Griff mindestens bedecken soll. */
    private static final float GEWUENSCHTE_PIXEL = 64.0f;

    /** Anteil an der Auswahl-Diagonalen, den ein Griff mindestens haben soll. */
    private static final float MINDESTANTAIL_DER_AUSWAHL = 0.45f;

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
     * <p>Zwei Grenzen, keine dritte: ein Griff soll etwa {@value #GEWUENSCHTE_PIXEL} Pixel auf dem
     * Bildschirm füllen, und er soll nie kleiner sein als ein erheblicher Teil der Auswahl, damit man
     * ihn sieht, wenn die Auswahl fast den ganzen Ausschnitt ausfüllt. Nach oben wird nicht begrenzt —
     * wer ganz nah an ein kleines Teil heranzoomt, soll weiterhin Griffe in derselben Bildschirmgröße
     * bekommen, sonst ließen sie sich nicht mehr treffen.</p>
     *
     * @param worldUnitsPerPixel Welt-Einheiten pro Pixel der aktuellen Kamera
     * @param viewportHeightPx   Höhe des Bildschirmausschnitts in Pixeln
     * @param bounds             Begrenzung der Auswahl
     * @return eine Länge, die weder zu klein noch ungreifbar ist
     */
    public static float laengeFuer(float worldUnitsPerPixel, int viewportHeightPx, BoundingBox bounds) {
        if (!(worldUnitsPerPixel > 0.0f) || viewportHeightPx <= 0) {
            return 0.0f;
        }
        float gewuenscht = worldUnitsPerPixel * GEWUENSCHTE_PIXEL;
        if (bounds == null || !bounds.isValid()) {
            return gewuenscht;
        }
        return Math.max(gewuenscht, bounds.extent() * MINDESTANTAIL_DER_AUSWAHL);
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
