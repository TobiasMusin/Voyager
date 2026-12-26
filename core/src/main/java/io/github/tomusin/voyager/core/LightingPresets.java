package io.github.tomusin.voyager.core;

import java.util.List;

/**
 * Named lighting rigs, for a host that wants to pick a look rather than assemble lamps by hand.
 *
 * <p>A host that supplies its own lamps never needs this type; the scene simply draws what it is
 * given. The presets exist so that the two rigs worth having are written down once, with the ambient
 * floor that belongs to each, instead of being re-invented per viewer.</p>
 */
public final class LightingPresets {
    /**
     * The rig every viewer has always had: no lights at all, which the renderer answers with its own
     * fixed key and fill.
     *
     * <p>Supplying this changes nothing on screen, because it is what an empty scene already means.
     * It is here so that a host can ask for the built-in look by name instead of relying on the
     * absence of lights being significant. The built-in key comes from above and to one side, the fill
     * from the opposite side, and the ambient floor is fixed at 0.14 of the base colour; the scene's
     * global ambient is not part of that calculation.</p>
     */
    public static List<Light> studio() {
        return List.of();
    }

    /**
     * One key light over a low ambient floor: the plainest rig that still reads as three-dimensional,
     * and the shape most modelling tools default to.
     *
     * <p>Unlike {@link #studio()} this does change the picture, and it pairs with
     * {@link #neutralAmbient()}.</p>
     */
    public static List<Light> neutral() {
        return List.of(Light.directional(-0.35f, 0.90f, 0.26f, 1.0f, 1.0f, 1.0f));
    }

    /**
     * The ambient floor that keeps the shadowed side of {@link #neutral()} readable. Lower values make
     * the unlit side go black, higher ones flatten the shading away.
     */
    public static float neutralAmbient() {
        return 0.2f;
    }

    private LightingPresets() {
    }
}
