package io.github.tomusin.voyager.core.render.gizmo;

import io.github.tomusin.voyager.core.hub.RenderScene;

/**
 * Die Form eines Griffs und die Bewegung, die er auslöst.
 *
 * <p>Welche Typen ein Gizmo hat, entscheidet {@link GizmoLayout} anhand des
 * {@link RenderScene.InteractionMode}-Werts der Szene. Der Typ entscheidet auch über die Farbe:
 * Achsen behalten die Achsenfarbe, gleichmäßige Griffe sind neutral grau.</p>
 */
public enum GizmoHandleType {
    /** Verschieben entlang einer Achse: Pfeil. */
    MOVE_AXIS,

    /** Verschieben in einer Ebene: quadratische Platte. */
    MOVE_PLANE,

    /** Skalieren entlang einer Achse: dicker Stab mit blockiertem Ende. */
    SCALE_AXIS,

    /** Gleichmäßig skalieren: Würfel in der Mitte. */
    SCALE_UNIFORM
}
