package io.github.tomusin.voyager.viewer.gizmo;

import io.github.tomusin.voyager.core.hub.RenderScene.Axis;
import io.github.tomusin.voyager.core.render.gizmo.GizmoHandle;
import io.github.tomusin.voyager.core.render.gizmo.GizmoLayout;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * Test, welcher Griff des Gizmos unter einem Pixel liegt.
 *
 * <p>Die Griffe werden in Bildschirmkoordinaten projiziert und dort gegen den Cursor geprüft —
 * Achsen als dicker Strich, Platten als Viereck, der gleichmäßige Griff als Kreis. Das ist billiger
 * und gutmütiger als ein Dreieckstest: ein Griff soll auch dann greifen, wenn man die dünne Spitze
 * knapp verfehlt.</p>
 *
 * <p>Reihenfolge: {@link GizmoLayout#handles()} ist schon so sortiert, dass die feinen Griffe
 * (Achsen) vor den großen (Platten) geprüft werden. Der erste Treffer gewinnt.</p>
 */
public final class GizmoHitTest {

    /**
     * Ein Achsenstab ist auf dem Bildschirm nie dünner als diese Breite in Pixeln.
     *
     * <p>{@link GizmoGeometry} zeichnet denselben Wert als Untergrenze des Schaftes, damit man genau
     * das greift, was man sieht. Der Wert ist klein gehalten: ein Pfeil, dessen Stab so dick wäre wie
     * seine Spitze, ist als Pfeil nicht zu lesen.</p>
     */
    static final float MINDESTBREITE_PX = 7.0f;

    /** Der gleichmäßige Griff wird mit diesem Zuschlag getroffen. */
    private static final float WUERFEL_ZUSCHLAG = 1.35f;

    private GizmoHitTest() {
    }

    /**
     * Der Griff unter {@code x}/{@code y}, oder {@code null}.
     *
     * @param layout           das angezeigte Gizmo
     * @param view             Ansichtsmatrix der Kamera, mit der gezeichnet wurde
     * @param projection       Projektionsmatrix für das Seitenverhältnis des Ausschnitts
     * @param widthPx          Breite des Ausschnitts in Pixeln
     * @param heightPx         Höhe des Ausschnitts in Pixeln
     * @param x                x-Koordinate des Cursors von links
     * @param y                y-Koordinate des Cursors von oben
     * @param worldUnitsPerPixel Welt-Einheiten pro Pixel derselben Kamera
     * @return der getroffene Griff, sonst {@code null}
     */
    public static GizmoHandle hit(
            GizmoLayout layout, Matrix4f view, Matrix4f projection,
            int widthPx, int heightPx, float x, float y, float worldUnitsPerPixel) {
        if (layout == null || layout.handles().isEmpty() || widthPx <= 0 || heightPx <= 0
                || !(worldUnitsPerPixel > 0.0f)) {
            return null;
        }
        for (GizmoHandle handle : layout.handles()) {
            if (hits(handle, view, projection, widthPx, heightPx, x, y, worldUnitsPerPixel)) {
                return handle;
            }
        }
        return null;
    }

    private static boolean hits(
            GizmoHandle handle, Matrix4f view, Matrix4f projection,
            int widthPx, int heightPx, float x, float y, float worldUnitsPerPixel) {
        Vector3f origin = project(view, projection, handle.centerX(), handle.centerY(), handle.centerZ(),
                widthPx, heightPx);
        if (origin == null) {
            return false;
        }
        return switch (handle.type()) {
            case MOVE_AXIS, SCALE_AXIS -> {
                Vector3f tip = project(view, projection, handle.tipX(), handle.tipY(), handle.tipZ(),
                        widthPx, heightPx);
                if (tip == null) {
                    yield false;
                }
                float halbeBreite = Math.max(handle.radius() / worldUnitsPerPixel, MINDESTBREITE_PX * 0.5f);
                yield achseTrifft(origin.x, origin.y, tip.x, tip.y, halbeBreite, x, y);
            }
            case MOVE_PLANE -> platteTrifft(handle, view, projection, widthPx, heightPx, x, y);
            case SCALE_UNIFORM -> {
                float halbeSeite = handle.radius() / worldUnitsPerPixel * WUERFEL_ZUSCHLAG;
                yield Math.abs(x - origin.x) <= halbeSeite && Math.abs(y - origin.y) <= halbeSeite;
            }
        };
    }

    /** Abstand von {@code (px,py)} zum Streckenabschnitt {@code (ax,ai)-(bx,by)} in Pixeln. */
    private static boolean achseTrifft(
            float ax, float ay, float bx, float by, float halbeBreite, float px, float py) {
        float dx = bx - ax;
        float dy = by - ay;
        float laengeQuadrat = dx * dx + dy * dy;
        float t = laengeQuadrat <= 1.0e-6f ? 0.0f
                : Math.max(0.0f, Math.min(1.0f, ((px - ax) * dx + (py - ay) * dy) / laengeQuadrat));
        float nx = ax + t * dx;
        float ny = ay + t * dy;
        float quadat = (px - nx) * (px - nx) + (py - ny) * (py - ny);
        return quadat <= halbeBreite * halbeBreite;
    }

    /** Prüft, ob der Punkt im projizierten Viereck der Platte liegt. */
    private static boolean platteTrifft(
            GizmoHandle handle, Matrix4f view, Matrix4f projection,
            int widthPx, int heightPx, float x, float y) {
        Axis normal = handle.axis();
        Axis second = handle.secondAxis();
        if (normal == null || second == null) {
            return false;
        }
        Axis first = achseKreuz(normal, second);
        float halbeSeite = handle.radius();
        float ox = handle.centerX();
        float oy = handle.centerY();
        float oz = handle.centerZ();
        boolean inside = true;
        float previousX = 0.0f;
        float previousY = 0.0f;
        float firstCornerX = 0.0f;
        float firstCornerY = 0.0f;
        boolean clockwise = false;
        for (int k = 0; k < 4; k++) {
            float s = (k == 0 || k == 3) ? -1.0f : 1.0f;
            float t = (k < 2) ? -1.0f : 1.0f;
            Vector3f corner = project(view, projection,
                    ox + first.x() * halbeSeite * s + second.x() * halbeSeite * t,
                    oy + first.y() * halbeSeite * s + second.y() * halbeSeite * t,
                    oz + first.z() * halbeSeite * s + second.z() * halbeSeite * t,
                    widthPx, heightPx);
            if (corner == null) {
                return false;
            }
            if (k == 0) {
                firstCornerX = corner.x;
                firstCornerY = corner.y;
            } else {
                float edgeX = corner.x - previousX;
                float edgeY = corner.y - previousY;
                float toPointX = x - previousX;
                float toPointY = y - previousY;
                float side = edgeX * toPointY - edgeY * toPointX;
                if (k == 1) {
                    clockwise = side >= 0.0f;
                } else if ((side >= 0.0f) != clockwise) {
                    inside = false;
                }
            }
            previousX = corner.x;
            previousY = corner.y;
        }
        if (!inside) {
            return false;
        }
        // Der Punkt muss auch innerhalb der vierten Kante liegen; die drei obigen Kanten reichen,
        // weil ein konvexes Viereck durch drei Halbebenen schon abgeschlossen ist, sobald die
        // vierte Kante die erste mit dem letzten Eckpunkt verbindet.
        float edgeX = firstCornerX - previousX;
        float edgeY = firstCornerY - previousY;
        float toPointX = x - previousX;
        float toPointY = y - previousY;
        float side = edgeX * toPointY - edgeY * toPointX;
        return (side >= 0.0f) == clockwise;
    }

    /** Die dritte Achse des Koordinatensystems, bestimmt aus zwei verschiedenen Achsen. */
    private static Axis achseKreuz(Axis first, Axis second) {
        for (Axis candidate : new Axis[] {Axis.X, Axis.Y, Axis.Z}) {
            if (candidate != first && candidate != second) {
                return candidate;
            }
        }
        return Axis.Z;
    }

    /**
     * Ein Szenepunkt in Pixelkoordinaten des Ausschnitts, oder {@code null}, wenn er hinter der
     * Kamera liegt.
     */
    private static Vector3f project(
            Matrix4f view, Matrix4f projection, float x, float y, float z, int widthPx, int heightPx) {
        Vector4f clip = new Vector4f(x, y, z, 1.0f);
        view.transform(clip);
        projection.transform(clip);
        if (clip.w == 0.0f) {
            return null;
        }
        float inv = 1.0f / clip.w;
        float ndcX = clip.x * inv;
        float ndcY = clip.y * inv;
        if (clip.z * inv < -1.0f || clip.z * inv > 1.0f) {
            return null;
        }
        return new Vector3f((ndcX * 0.5f + 0.5f) * widthPx, (1.0f - (ndcY * 0.5f + 0.5f)) * heightPx, 0.0f);
    }
}
