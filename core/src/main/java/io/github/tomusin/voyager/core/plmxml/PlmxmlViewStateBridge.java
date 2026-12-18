package io.github.tomusin.voyager.core.plmxml;

import java.util.List;

import io.github.tomusin.voyager.core.Light;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.render.CameraPose;
import io.github.tomusin.voyager.core.render.Projection;
import io.github.tomusin.voyager.core.render.RendererHandle;

/**
 * Hin und zurück zwischen einem {@link PlmxmlViewState} und einer laufenden Szene.
 *
 * <p>
 * Der Zustand ist eine Datenseite, Szene und Kamera gehören jemandem. Dieser Helfer verbindet
 * beide, damit ein Wirt nicht raten muss, welche Hälfte was übernimmt: Lampen und Blickrichtung
 * sind Szenenzustand und gehen über {@link RenderScene}, Kamera und Projektion sind
 * Anzustand und gehen über {@link RendererHandle}.
 * </p>
 *
 * <p>
 * Leere Felder werden übergangen. Ein {@link PlmxmlViewState#empty()} ändert deshalb nichts,
 * und ein Zustand aus einer Datei, die nur eine Kamera enthält, lässt Lampen und Ausrichtung so,
 * wie sie sind.
 * </p>
 */
public final class PlmxmlViewStateBridge {

    private PlmxmlViewStateBridge() {
    }

    /**
     * Fragt ab, was gerade zu sehen ist.
     *
     * <p>
     * Die Kennungen kommen von der Szene, weil sie dort gesetzt wurden. {@code hostId} und
     * {@code pathId} sind die des ersten Wurzelknotens; eine Szene mit mehreren Wurzeln hat
     * keine einzelne Kennung, und dann bleiben beide Felder leer.
     * </p>
     *
     * @param scene    die Szene
     * @param renderer der Renderer, dessen Kamera gemeint ist; {@code null} vor dem ersten Bild
     *                 lässt Kamera und Projektion leer
     * @return der Zustand, der sich in eine Datei schreiben lässt
     */
    public static PlmxmlViewState read(RenderScene scene, RendererHandle renderer) {
        return read(scene,
                renderer == null ? null : renderer.cameraPose(),
                renderer == null ? null : renderer.projection());
    }

    /**
     * Fragt ab, was gerade zu sehen ist, mit einer Kamera, die der Aufrufer schon hält.
     *
     * <p>Die Variante für einen Wirt, dessen Kamera nicht (oder noch nicht) auf einem Renderer
     * liegt: eine SWT-Oberfläche merkt sich eine gesetzte Kamera, bis der erste Frame eine Größe
     * hat, auf die sich eine Distanz in Einheiten der Szene beziehen kann.</p>
     *
     * @param scene      die Szene
     * @param pose       die Kamera, oder {@code null} wenn keine bekannt ist
     * @param projection die Projektion, oder {@code null} wenn keine bekannt ist
     * @return der Zustand, der sich in eine Datei schreiben lässt
     */
    public static PlmxmlViewState read(RenderScene scene, CameraPose pose, Projection projection) {
        RenderSceneNode root = onlyRoot(scene);
        return new PlmxmlViewState(
                root == null ? null : root.hostId(),
                root == null ? null : root.pathId(),
                pose,
                projection,
                scene.lights(),
                scene.upAxis(),
                null);
    }

    /**
     * Wendet an, was gespeichert war.
     *
     * <p>
     * Eine Kamera wird über {@link RendererHandle#setCamera} gesetzt, weil das Setzen einer
     * Kamera bedeutet, dass der Wirt sie besitzt; der Renderer schaltet dabei auf
     * {@link io.github.tomusin.voyager.core.render.FramingMode#MANUAL} um. Vor dem ersten Bild
     * gibt es keine Kamera zu setzen, also bleibt sie in dem Fall ungeachtet.
     * </p>
     *
     * @param scene    die Szene
     * @param renderer der Renderer für die Kamera, kann {@code null} sein
     * @param state    der gespeicherte Zustand
     */
    public static void apply(RenderScene scene, RendererHandle renderer, PlmxmlViewState state) {
        if (state == null) {
            return;
        }
        if (state.upAxis() != null) {
            scene.setUpAxis(state.upAxis());
        }
        List<Light> lights = state.lights();
        if (!lights.isEmpty()) {
            scene.setLights(lights);
        }
        RenderSceneNode root = onlyRoot(scene);
        if (root != null) {
            if (state.hostId() != null) {
                scene.setHostId(root, state.hostId());
            }
            if (state.pathId() != null) {
                scene.setPathId(root, state.pathId());
            }
        }
        if (renderer != null && state.pose() != null) {
            renderer.setCamera(state.pose(), state.projection());
        }
    }

    /**
     * @return den Wurzelknoten, wenn die Szene genau eine Wurzel hat, sonst {@code null}
     */
    private static RenderSceneNode onlyRoot(RenderScene scene) {
        return scene.roots().size() == 1 ? scene.roots().get(0) : null;
    }
}
