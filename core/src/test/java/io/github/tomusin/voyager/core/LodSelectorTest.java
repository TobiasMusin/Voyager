package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.LodSelector.LodNode;
import io.github.tomusin.voyager.core.LodSelector.LodSpan;
import io.github.tomusin.voyager.core.LodSelector.Selection;

/**
 * The walk rules of {@link LodSelector}, on a synthetic tree, plus the tier thresholds a
 * {@code RangeLOD} element describes.
 */
class LodSelectorTest {

    /** A minimal scene graph node for the tests. */
    private static final class Node implements LodNode<Node> {
        private final String nodeType;
        private final boolean geometry;
        private final List<Node> children = new ArrayList<>();
        private boolean visible = true;
        private final String name;

        Node(String name, String nodeType, boolean geometry) {
            this.name = name;
            this.nodeType = nodeType;
            this.geometry = geometry;
        }

        Node child(Node child) {
            children.add(child);
            return this;
        }

        Node hidden() {
            visible = false;
            return this;
        }

        @Override
        public String nodeType() {
            return nodeType;
        }

        @Override
        public boolean hasGeometry() {
            return geometry;
        }

        @Override
        public List<Node> children() {
            return children;
        }

        @Override
        public boolean visible() {
            return visible;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    private static final String GROUP = "GROUP_NODE_ELEMENT";
    private static final String RANGE_LOD = LodSelector.RANGE_LOD_NODE;
    private static final String MESH = "TRI_STRIP_SET_SHAPE_NODE_ELEMENT";

    private static List<String> names(List<Node> nodes) {
        return nodes.stream().map(Node::toString).toList();
    }

    /**
     * A span whose LOD0 group is an empty placeholder and whose LOD1 group holds the tessellation -
     * what CATIA exports. The finest selection must still find the LOD1 mesh.
     */
    private static Node placeholderSpan(Node part) {
        Node rangeLod = new Node("span", RANGE_LOD, false);
        rangeLod.child(new Node("lod0", GROUP, false)).child(new Node("lod1", GROUP, false)
                .child(new Node("lod1-mesh", MESH, true)));
        return part.child(rangeLod);
    }

    @Test
    void finestKeepsFirstTierThatHasGeometry() {
        Node part = new Node("part", GROUP, false);
        Node rangeLod = new Node("span", RANGE_LOD, false);
        rangeLod.child(new Node("lod0", GROUP, false).child(new Node("lod0-mesh", MESH, true)));
        rangeLod.child(new Node("lod1", GROUP, false).child(new Node("lod1-mesh", MESH, true)));
        rangeLod.child(new Node("lod2", GROUP, false).child(new Node("lod2-mesh", MESH, true)));
        part.child(rangeLod);

        assertEquals(List.of("lod0-mesh"), names(LodSelector.collect(part, Selection.finest(), n -> true,
                new ArrayList<>())));
        assertEquals(List.of("lod0-mesh", "lod1-mesh", "lod2-mesh"),
                names(LodSelector.collect(part, Selection.all(), n -> true, new ArrayList<>())));
        assertEquals(List.of("lod1-mesh", "lod2-mesh"),
                names(LodSelector.collect(part, Selection.tiers(1, 2), n -> true, new ArrayList<>())));
    }

    @Test
    void finestFallsThroughAnEmptyPlaceholderTier() {
        Node part = placeholderSpan(new Node("part", GROUP, false));

        assertEquals(List.of("lod1-mesh"),
                names(LodSelector.collect(part, Selection.finest(), n -> true, new ArrayList<>())));
    }

    /** Geometry outside a span is one tessellation, not one of several, so it is never dropped. */
    @Test
    void geometryOutsideASpanIsAlwaysKept() {
        Node root = new Node("root", GROUP, true).child(new Node("mesh", MESH, true));

        assertEquals(List.of("root", "mesh"),
                names(LodSelector.collect(root, Selection.finest(), n -> true, new ArrayList<>())));
        assertEquals(List.of("root", "mesh"),
                names(LodSelector.collect(root, Selection.tiers(4), n -> true, new ArrayList<>())));
    }

    /** Only the direct children of a RangeLOD are tiers, so a nested span starts fresh. */
    @Test
    void tierLevelsOnlyAdvanceForDirectGroupChildren() {
        Node part = new Node("part", GROUP, false);
        Node outer = new Node("outer", RANGE_LOD, false);
        Node tierGroup = new Node("lod0", GROUP, false);
        Node inner = new Node("inner", RANGE_LOD, false);
        inner.child(new Node("inner-lod0", GROUP, false).child(new Node("inner-a", MESH, true)));
        inner.child(new Node("inner-lod1", GROUP, false).child(new Node("inner-b", MESH, true)));
        tierGroup.child(inner);
        outer.child(tierGroup);
        outer.child(new Node("lod1", GROUP, false).child(new Node("outer-lod1-mesh", MESH, true)));
        part.child(outer);

        // The inner span is not a tier of the outer one, so its own tiers are considered on their
        // own. Its geometry also fills the outer span's first tier, which is why the outer span's
        // second tier is dropped.
        assertEquals(List.of("inner-a"),
                names(LodSelector.collect(part, Selection.finest(), n -> true, new ArrayList<>())));
        assertEquals(List.of("inner-a", "inner-b", "outer-lod1-mesh"),
                names(LodSelector.collect(part, Selection.all(), n -> true, new ArrayList<>())));
    }

    @Test
    void hiddenNodesTakeTheirSubtreeWithThem() {
        Node part = placeholderSpan(new Node("part", GROUP, false)).hidden();

        assertTrue(LodSelector.collect(part, Selection.all(), n -> true, new ArrayList<>()).isEmpty());
    }

    @Test
    void acceptPredicateFiltersWithoutChangingTheWalk() {
        Node part = new Node("part", GROUP, false);
        Node rangeLod = new Node("span", RANGE_LOD, false);
        rangeLod.child(new Node("lod0", GROUP, false).child(new Node("lod0-mesh", MESH, true)));
        rangeLod.child(new Node("lod1", GROUP, false).child(new Node("lod1-mesh", MESH, true)));
        part.child(rangeLod);

        // Rejecting the LOD0 mesh still counts LOD0 as visited, so the span yields nothing rather
        // than falling through to LOD1.
        assertTrue(LodSelector.collect(part, Selection.finest(), n -> false, new ArrayList<>()).isEmpty());
    }

    /**
     * A display tree has to keep hidden parts, so it asks which tiers to drop rather than what
     * survives a visibility-pruned walk. The answer is a whole tier, and it does not change with
     * visibility.
     */
    @Test
    void discardedTiersAreTheSpanChildrenTheSelectionDrops() {
        Node part = new Node("part", GROUP, false);
        Node rangeLod = new Node("span", RANGE_LOD, false);
        rangeLod.child(new Node("lod0", GROUP, false).child(new Node("lod0-mesh", MESH, true)));
        rangeLod.child(new Node("lod1", GROUP, false).child(new Node("lod1-mesh", MESH, true)));
        rangeLod.child(new Node("lod2", GROUP, false).child(new Node("lod2-mesh", MESH, true)));
        part.child(rangeLod);

        assertEquals(List.of("lod1", "lod2"), names(LodSelector.discardedTiers(part, Selection.finest())));
        assertTrue(LodSelector.discardedTiers(part, Selection.all()).isEmpty());
        assertEquals(List.of("lod0", "lod2"), names(LodSelector.discardedTiers(part, Selection.tiers(1))));
    }

    @Test
    void aPlaceholderTierIsKeptBecauseTheTierAfterItCarriesTheShape() {
        Node part = new Node("part", GROUP, false);
        Node rangeLod = new Node("span", RANGE_LOD, false);
        rangeLod.child(new Node("lod0", GROUP, false));
        rangeLod.child(new Node("lod1", GROUP, false).child(new Node("lod1-mesh", MESH, true)));
        rangeLod.child(new Node("lod2", GROUP, false).child(new Node("lod2-mesh", MESH, true)));
        part.child(rangeLod);

        // LOD0 holds nothing, so it is not the tier that gets thrown away; LOD1 is the finest one
        // with a tessellation, and only LOD2 goes.
        assertEquals(List.of("lod2"), names(LodSelector.discardedTiers(part, Selection.finest())));
        assertEquals(List.of("lod1-mesh"),
                names(LodSelector.collect(part, Selection.finest(), n -> true, new ArrayList<>())));
    }

    @Test
    void hidingAPartDoesNotChangeWhichTiersAreDiscarded() {
        Node shown = new Node("part", GROUP, false);
        Node span = new Node("span", RANGE_LOD, false);
        span.child(new Node("lod0", GROUP, false).child(new Node("lod0-mesh", MESH, true)));
        span.child(new Node("lod1", GROUP, false).child(new Node("lod1-mesh", MESH, true)));
        shown.child(span);

        Node hidden = new Node("part", GROUP, false).hidden();
        Node hiddenSpan = new Node("span", RANGE_LOD, false);
        hiddenSpan.child(new Node("lod0", GROUP, false).child(new Node("lod0-mesh", MESH, true)));
        hiddenSpan.child(new Node("lod1", GROUP, false).child(new Node("lod1-mesh", MESH, true)));
        hidden.child(hiddenSpan);

        assertEquals(names(LodSelector.discardedTiers(shown, Selection.finest())),
                names(LodSelector.discardedTiers(hidden, Selection.finest())));
        assertTrue(LodSelector.collect(hidden, Selection.finest(), n -> true, new ArrayList<>()).isEmpty(),
                "the collect walk still prunes hidden subtrees");
    }

    @Test
    void nothingOutsideASpanIsDiscarded() {
        Node root = new Node("root", GROUP, true).child(new Node("mesh", MESH, true));

        assertTrue(LodSelector.discardedTiers(root, Selection.finest()).isEmpty());
        assertTrue(LodSelector.discardedTiers(root, Selection.tiers(4)).isEmpty());
    }

    @Test
    void selectionParsesTheCommandLineForms() {
        assertEquals(LodPolicy.LOD0_ONLY, Selection.parse("finest").policy());
        assertEquals(LodPolicy.LOD0_ONLY, Selection.parse(null).policy());
        assertEquals(LodPolicy.ALL, Selection.parse("ALL").policy());
        Selection explicit = Selection.parse(" 0, 2 ");
        assertEquals(LodPolicy.EXPLICIT, explicit.policy());
        assertEquals(List.of(0, 2), explicit.tiers().stream().sorted().toList());
    }

    @Test
    void selectionFollowsTheReadOptions() {
        Selection fromDefaults = Selection.from(JtReadOptions.defaults());
        assertEquals(LodPolicy.LOD0_ONLY, fromDefaults.policy());
        assertTrue(fromDefaults.tiers().isEmpty());

        Selection explicit = Selection.from(JtReadOptions.defaults().withLodTiers(0, 1));
        assertEquals(LodPolicy.EXPLICIT, explicit.policy());
        assertEquals(List.of(0, 1), explicit.tiers().stream().sorted().toList());

        assertEquals(LodPolicy.ALL, Selection.from(JtReadOptions.defaults().withLod("all")).policy());
        assertEquals(LodPolicy.LOD0_ONLY, Selection.from(JtReadOptions.defaults().withLod("finest")).policy());
        assertEquals(List.of(1, 2), Selection.from(JtReadOptions.defaults().withLod("1,2")).tiers()
                .stream().sorted().toList());
    }

    @Test
    void outsideASpanEveryTierQualifies() {
        assertTrue(Selection.finest().keeps(false, 3, false));
        assertTrue(Selection.finest().keeps(false, 3, true));
        assertTrue(Selection.all().keeps(true, 9, false));
        assertTrue(Selection.finest().keeps(true, 0, true));
        assertFalse(Selection.finest().keeps(true, 1, false));
        assertTrue(Selection.tiers(2).keeps(true, 2, false));
        assertFalse(Selection.tiers(2).keeps(true, 3, true));
    }

    @Test
    void rangeLimitsBecomeOneTierEach() {
        LodSpan span = LodSpan.of(new float[] {0.5f, 1.0f});
        assertEquals(3, span.tiers().size());
        assertEquals(0, span.tiers().get(0).level());
        assertFalse(span.tiers().get(0).hasRangeLimit());
        assertEquals(0.5f, span.tiers().get(1).rangeLimit());
        assertEquals(1.0f, span.tiers().get(2).rangeLimit());

        // A viewer picks the last tier whose limit the measure reaches: close up LOD0, far away LOD2.
        assertEquals(0, span.tierFor(0.1f));
        assertEquals(1, span.tierFor(0.5f));
        assertEquals(1, span.tierFor(0.9f));
        assertEquals(2, span.tierFor(2.0f));

        assertEquals(1, LodSpan.of(null).tiers().size());
    }
}
