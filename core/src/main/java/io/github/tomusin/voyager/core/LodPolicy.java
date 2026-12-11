package io.github.tomusin.voyager.core;

/**
 * Which level-of-detail tiers a consumer sees.
 *
 * <p>JT stores one {@code Shape LOD<i>n</i>} segment per tier, {@code LOD0} being the finest, and
 * the reader keeps all of them: each mesh carries the tier its segment came from
 * ({@link NodeHandle#lodTier()}). A policy is therefore a <b>selection</b> made when geometry is
 * consumed &mdash; export, render, measure &mdash; not a parsing switch. Skipping the coarser tiers
 * while parsing would delete real geometry, because a coarser tier often sits on its own node and
 * is the only tessellation that node has.
 *
 * <p>The default is {@link #ALL}. {@link #LOD0_ONLY} follows the JT convention of drawing the
 * finest tier a span offers, and falling back to a coarser tier only when the span has nothing
 * finer: some exporters ship a placeholder LOD0 and put the real tessellation in LOD1.
 */
public enum LodPolicy {
    /**
     * The first tier of each LOD span that actually has geometry; coarser tiers are dropped. A span
     * whose LOD0 is a placeholder therefore draws its LOD1 tessellation.
     */
    LOD0_ONLY,
    /** Every tier present in the file. Default. */
    ALL,
    /** The tiers named in {@link JtReadOptions#lodTiers()}, finest first. */
    EXPLICIT
}
