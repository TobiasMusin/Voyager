package io.github.tomusin.voyager.core;

/**
 * Which level-of-detail tiers a snapshot exposes.
 *
 * <p>JT stores one ShapeLOD segment per tier, {@code LOD0} being the finest. The
 * shipped reader parses the LOD0 segments only, so every policy currently resolves
 * to that one tier; the option exists so callers can state their intent now and
 * get the remaining tiers when their parsing lands, without an API change.
 */
public enum LodPolicy {
    /** Finest tier only. Default, and all the shipped reader can produce. */
    LOD0_ONLY,
    /** Every tier present in the file. */
    ALL,
    /** The tiers named in {@link JtReadOptions#lodTiers()}, finest first. */
    EXPLICIT
}
