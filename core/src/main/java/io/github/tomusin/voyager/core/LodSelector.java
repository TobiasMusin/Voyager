package io.github.tomusin.voyager.core;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The one place that decides which level-of-detail tiers a consumer sees.
 *
 * <p>JT stores one {@code Shape LOD<i>n</i>} segment per tier and the reader keeps all of them:
 * every mesh carries the tier its segment came from, see
 * {@link io.github.tomusin.voyager.core.geometry.GeometryRef#lodTier()}. A policy is therefore a
 * <b>selection</b> made when geometry is consumed &mdash; export, render, measure &mdash; never a
 * switch for parsing. Skipping the coarser tiers while parsing would delete real geometry, because
 * a coarser tier hangs on a node of its own and is frequently the only tessellation that node has.
 *
 * <p>A {@code RangeLOD} node opens a span: its direct children are the span's tiers listed
 * finest-first, each a Group holding that tier's tessellation. {@link #collect} walks that
 * structure, so a span whose LOD0 is an empty placeholder still yields the LOD1 tessellation
 * instead of nothing.
 */
public final class LodSelector {

    /** The node type that opens an LOD span. */
    public static final String RANGE_LOD_NODE = "RANGE_LOD_NODE_ELEMENT";
    /** A span's direct children are Groups, one per tier. */
    public static final String TIER_GROUP_NODE = "GROUP_NODE_ELEMENT";

    private LodSelector() {
    }

    /**
     * The minimal view of the scene graph a selection needs. {@code N} is the node type itself, so
     * a walk stays in the caller's own type instead of widening to the interface.
     */
    public interface LodNode<N extends LodNode<N>> {
        String nodeType();

        boolean hasGeometry();

        List<N> children();

        /** Whether the node belongs in the result at all; a hidden node takes its subtree with it. */
        boolean visible();
    }

    /** Which tiers of a span to keep. */
    public record Selection(LodPolicy policy, List<Integer> tiers) {

        /** Keep every tier of every span. */
        public static Selection all() {
            return new Selection(LodPolicy.ALL, List.of());
        }

        /** Keep the first tier of each span that actually has geometry. The default for viewers. */
        public static Selection finest() {
            return new Selection(LodPolicy.LOD0_ONLY, List.of());
        }

        /** Keep the named tier levels of each span. */
        public static Selection tiers(int... lodTiers) {
            Set<Integer> levels = new HashSet<>();
            for (int tier : lodTiers) {
                levels.add(tier);
            }
            return new Selection(LodPolicy.EXPLICIT, List.copyOf(levels));
        }

        /**
         * Parses the command-line form: {@code all}, {@code finest} (the default), or a comma
         * separated list of tier levels such as {@code 0,1}.
         */
        public static Selection parse(String spec) {
            if (spec == null || spec.isBlank() || spec.equalsIgnoreCase("finest")) {
                return finest();
            }
            if (spec.equalsIgnoreCase("all")) {
                return all();
            }
            Set<Integer> levels = new HashSet<>();
            for (String part : spec.split(",")) {
                if (!part.isEmpty()) {
                    levels.add(Integer.parseInt(part.trim()));
                }
            }
            return new Selection(LodPolicy.EXPLICIT, List.copyOf(levels));
        }

        /** The selection a set of read options implies. */
        public static Selection from(JtReadOptions options) {
            LodPolicy policy = options.lod();
            return policy == LodPolicy.EXPLICIT
                    ? new Selection(policy, options.lodTiers())
                    : new Selection(policy, List.of());
        }

        /**
         * Does a node at tier {@code level} inside a span qualify? Outside a span nothing is one of
         * several tessellations of the same shape, so its geometry is always kept.
         *
         * @param keep whether an earlier tier of this span already produced geometry, which is what
         *             makes a tier the finest available one
         */
        boolean keeps(boolean inside, int level, boolean keep) {
            if (!inside) {
                return true;
            }
            return switch (policy) {
                case ALL -> true;
                case LOD0_ONLY -> keep;
                case EXPLICIT -> tiers.contains(level);
            };
        }
    }

    /**
     * Geometry-bearing nodes under {@code root} that {@code selection} keeps, in depth-first order.
     * {@code accept} lets a caller drop nodes for its own reasons without the selector having to
     * know about them.
     */
    public static <T extends LodNode<T>> List<T> collect(T root, Selection selection, Predicate<T> accept,
            List<T> out) {
        walk(root, Walk.root(), selection, accept, out, new int[1], null);
        return out;
    }

    /**
     * The children of {@code root}'s spans whose tier {@code selection} discards.
     *
     * <p>A consumer that builds a tree of its own &mdash; a display tree that has to keep hidden parts
     * so the user can show them again &mdash; cannot use {@link #collect}, because that prunes hidden
     * subtrees and hands back what survives rather than what was thrown away. This asks the opposite
     * question and ignores visibility entirely: a discarded tessellation stays discarded whether or
     * not the part happens to be hidden.</p>
     *
     * <p>The answer is a whole tier, not just the meshes inside it, so a tier that reaches its
     * tessellation through an instance link goes away too.</p>
     */
    public static <T extends LodNode<T>> List<T> discardedTiers(T root, Selection selection) {
        List<AlwaysVisible<T>> discarded = new ArrayList<>();
        walk(new AlwaysVisible<>(root), Walk.root(), selection, node -> true, new ArrayList<>(), new int[1],
                discarded);
        List<T> out = new ArrayList<>(discarded.size());
        for (AlwaysVisible<T> tier : discarded) {
            out.add(tier.node());
        }
        return out;
    }

    /**
     * @param keptCounter one-element counter of kept nodes, so a span can tell whether a tier had
     *                    anything to draw. Once one does, the rest of the span is dropped under
     *                    {@link LodPolicy#LOD0_ONLY}; a Group child advances the tier level. Only a
     *                    span's direct children count as tiers.
     * @param discarded   optional sink for span children the selection rejects, or null
     */
    private static <T extends LodNode<T>> void walk(T node, Walk walk, Selection selection, Predicate<T> accept,
            List<T> out, int[] keptCounter, List<T> discarded) {
        if (!node.visible()) {
            return;
        }
        if (node.hasGeometry() && selection.keeps(walk.inside(), walk.level(), walk.keep())
                && accept.test(node)) {
            out.add(node);
            keptCounter[0]++;
        }
        Walk childWalk = RANGE_LOD_NODE.equals(node.nodeType())
                ? new Walk(true, 0, true, true)
                : walk;
        for (T child : node.children()) {
            int before = keptCounter[0];
            // A span's direct children are its tiers, so they are the only nodes a selection can
            // throw away; everything under a rejected tier goes with it.
            if (discarded != null && childWalk.tiers()
                    && !selection.keeps(childWalk.inside(), childWalk.level(), childWalk.keep())) {
                discarded.add(child);
            }
            walk(child, childWalk.intoTier(), selection, accept, out, keptCounter, discarded);
            if (!childWalk.tiers()) {
                continue;
            }
            if (keptCounter[0] > before) {
                childWalk = new Walk(childWalk.inside(), childWalk.level(), childWalk.tiers(), false);
            }
            if (TIER_GROUP_NODE.equals(child.nodeType())) {
                childWalk = new Walk(childWalk.inside(), childWalk.level() + 1, childWalk.tiers(),
                        childWalk.keep());
            }
        }
    }

    /**
     * A node that always answers {@code visible()}, so a tier decision can be made for a whole
     * subtree regardless of what the user hid.
     */
    private record AlwaysVisible<T extends LodNode<T>>(T node) implements LodNode<AlwaysVisible<T>> {

        @Override
        public String nodeType() {
            return node.nodeType();
        }

        @Override
        public boolean hasGeometry() {
            return node.hasGeometry();
        }

        @Override
        public List<AlwaysVisible<T>> children() {
            List<AlwaysVisible<T>> out = new ArrayList<>();
            for (T child : node.children()) {
                out.add(new AlwaysVisible<>(child));
            }
            return out;
        }

        @Override
        public boolean visible() {
            return true;
        }
    }

    /**
     * Where a node sits in the tier stack of a span. {@code keep} is the walk's mutable flag: the
     * first tier of a span that yields geometry leaves it set for that tier and clears it for the
     * ones after it.
     */
    private record Walk(boolean inside, int level, boolean tiers, boolean keep) {

        static Walk root() {
            return new Walk(false, 0, false, true);
        }

        /** The walk handed to a child: tier counting stops once we descend into a tier. */
        Walk intoTier() {
            return new Walk(inside, level, false, keep);
        }
    }

    /**
     * The tiers of a span, finest first, as the file's own range limits describe them. A
     * {@code RangeLOD} node stores one threshold per tier; the value is a measure the viewer
     * compares against the projected size of the shape, and JT leaves the interpretation to it, so
     * the limits are returned unchanged.
     */
    public record LodSpan(List<LodTier> tiers) {

        /** One tier of a span: its level, its threshold, and whether the file gave it a limit. */
        public record LodTier(int level, float rangeLimit, boolean hasRangeLimit) {
        }

        /**
         * Tiers from the range limits of a {@code RangeLOD} element: {@code limits[i]} is the
         * threshold of tier {@code i + 1}, and tier 0 is always the finest with no limit of its own.
         */
        public static LodSpan of(float[] limits) {
            List<LodTier> tiers = new ArrayList<>((limits == null ? 0 : limits.length) + 1);
            tiers.add(new LodTier(0, 0.0f, false));
            if (limits != null) {
                for (int i = 0; i < limits.length; i++) {
                    tiers.add(new LodTier(i + 1, limits[i], true));
                }
            }
            return new LodSpan(List.copyOf(tiers));
        }

        /** The tier whose limit admits {@code measure}: the last tier whose limit it exceeds. */
        public int tierFor(float measure) {
            int tier = 0;
            for (LodTier candidate : tiers) {
                if (candidate.hasRangeLimit() && measure >= candidate.rangeLimit()) {
                    tier = candidate.level();
                }
            }
            return tier;
        }
    }
}
