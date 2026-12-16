package io.github.tomusin.voyager.core;

/**
 * How a {@link Light} is placed in the scene.
 *
 * <p>Three kinds, because those are the three a CAD file can state and a fixed-function-style shader
 * can evaluate cheaply. <b>Area lights are deliberately absent</b>: they need an importance-sampled
 * or prefiltered integral, which is a different renderer than the one Voyager has, and a viewer that
 * silently drew an area light as a point light would mislead whoever set it up.</p>
 */
public enum LightKind {
    /**
     * Light from infinitely far away: parallel rays, so only a direction matters and moving the light
     * changes nothing. This is what a file means by a "key light" over the whole assembly.
     */
    DIRECTIONAL,
    /** Light from a point, spreading in every direction, weakening with distance. */
    POINT,
    /** Light from a point, spread over a cone, weakening with distance and towards the cone's edge. */
    SPOT;

    /** Whether this kind has a position in the scene at all. */
    public boolean isLocal() {
        return this != DIRECTIONAL;
    }
}
