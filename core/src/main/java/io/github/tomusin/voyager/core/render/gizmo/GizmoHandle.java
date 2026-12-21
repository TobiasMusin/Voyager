package io.github.tomusin.voyager.core.render.gizmo;

import io.github.tomusin.voyager.core.hub.RenderScene.Axis;

/**
 * Ein einzelner Griff des Bewegungsgizmos, in Szenekoordinaten.
 *
 * <p>{@code centerX..centerZ} ist der Punkt, an dem der Griff beginnt — bei allen Griffen eines
 * Gizmos derselbe (die Mitte der Auswahl). {@code tipX..tipZ} ist sein Ende: bei einem Pfeil die
 * Pfeilspitze, bei einer Platte die Ecke in Achsenrichtung, bei einem Würfel der Mittelpunkt.
 * {@code radius} ist die halbe Dicke, gemessen senkrecht zur Griffrichtung; sie bestimmt, wie
 * leicht der Griff zu treffen ist.</p>
 *
 * <p>Die Koordinaten liegen im Zeichensystem der Szene — demselben System, in dem
 * {@link io.github.tomusin.voyager.core.hub.RenderScene#selectionBounds()} gemessen wird. Die
 * Ausrichtung der Szene ist dort schon enthalten; sie darf nicht noch einmal angewendet
 * werden.</p>
 *
 * @param type       Form und Bewegung des Griffs
 * @param axis       Achse, auf der der Griff liegt; {@code null} beim gleichmäßigen Griff
 * @param secondAxis zweite Achse einer Ebenen-Platte; {@code null}, außer bei
 *                   {@link GizmoHandleType#MOVE_PLANE}
 * @param centerX    x-Koordinate des Griffbeginns
 * @param centerY    y-Koordinate des Griffbeginns
 * @param centerZ    z-Koordinate des Griffbeginns
 * @param tipX       x-Koordinate des Griffendes
 * @param tipY       y-Koordinate des Griffendes
 * @param tipZ       z-Koordinate des Griffendes
 * @param radius     halbe Dicke des Griffs in Szenemaßeinheiten
 */
public record GizmoHandle(
        GizmoHandleType type,
        Axis axis,
        Axis secondAxis,
        float centerX,
        float centerY,
        float centerZ,
        float tipX,
        float tipY,
        float tipZ,
        float radius) {

    /** Länge des Griffs von Anfang bis Ende. */
    public float length() {
        return (float) Math.sqrt(square(tipX - centerX) + square(tipY - centerY) + square(tipZ - centerZ));
    }

    /**
     * Die erste Achse der Ebene, in der eine Platte liegt — {@code null} bei jedem anderen Griff.
     *
     * <p>Eine Platte wird mit ihrer Normalen und einer ihrer beiden Ebenenachsen beschrieben; die
     * andere ist die Achse, die weder die eine noch die andere ist. Wer die Platte zeichnen oder
     * entlang ihr schieben will, braucht beide.</p>
     */
    public Axis planeFirstAxis() {
        return type == GizmoHandleType.MOVE_PLANE ? dritte(axis, secondAxis) : null;
    }

    /** Die zweite Achse der Ebene, in der eine Platte liegt — {@code null} bei jedem anderen Griff. */
    public Axis planeSecondAxis() {
        return type == GizmoHandleType.MOVE_PLANE ? secondAxis : null;
    }

    private static Axis dritte(Axis erste, Axis zweite) {
        for (Axis kandidat : Axis.values()) {
            if (kandidat != erste && kandidat != zweite) {
                return kandidat;
            }
        }
        return Axis.Z;
    }

    private static float square(float wert) {
        return wert * wert;
    }
}
