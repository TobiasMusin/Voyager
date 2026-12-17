package io.github.tomusin.voyager.core.plmxml;

import io.github.tomusin.voyager.core.Matrix4x4f;

/**
 * Die Lage einer Instanz, einmal so, wie die Datei sie nennt, und einmal so,
 * wie Voyager sie ablegt.
 *
 * @param element   die Instanz in dem Element, so wie die Datei sie enthält
 * @param parentId  die Kennung der Elterninstanz, oder null für die Wurzel
 * @param instanceId die Kennung dieser Instanz, wie die Datei sie schreibt
 * @param global    die Lage im Weltbezug der Datei
 * @param local     die Lage relativ zum Eltern: {@code Eltern_global⁻¹ × global}
 * @param problem   warum {@code local} nicht aus {@code global} gewonnen werden
 *                  konnte, oder null, wenn die Umrechnung gelungen ist
 */
public record PlmxmlPlacement(
        PlmxmlElement element,
        String parentId,
        String instanceId,
        Matrix4x4f global,
        Matrix4x4f local,
        String problem) {

    /** true, wenn {@code local} benutzt werden kann. */
    public boolean isUsable() {
        return problem == null;
    }
}
