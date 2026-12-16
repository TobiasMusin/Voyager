package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.codec.BaseNodeDataRecord;
import io.github.tomusin.voyager.core.geometry.GeometryRef;
import io.github.tomusin.voyager.core.geometry.MeshView;

import io.github.tomusin.voyager.segments.LsgNode;
import io.github.tomusin.voyager.segments.MetaDataSegment;
import io.github.tomusin.voyager.segments.PmiDataSegment;

/**
 * The snapshot must describe exactly the same file the reader has always described. The assertions
 * here compare the index-addressed tables against the parse state the reader produced, so the API
 * layer cannot quietly change what a file means.
 */
class JtSnapshotTest {

    private static final Path EXAMPLE =
            Path.of("src", "main", "resources", "example_block_jt10.3.jt").toAbsolutePath();

    @Test
    void snapshotMatchesReader() throws Exception {
        JtReader reader = new JtReader();
        reader.startReading(EXAMPLE);
        Map<Integer, LsgNode> parsed = reader.getNodeMap();

        try (JtSnapshot snapshot = JtFile.open(EXAMPLE)) {
            assertFalse(snapshot.isClosed());
            assertEquals(parsed.size(), snapshot.nodeCount(), "node count");

            long parsedGeometry = parsed.values().stream().filter(LsgNode::hasGeometry).count();
            assertEquals(parsedGeometry, snapshot.geometryCount(), "geometry count");

            // Every object ID the parser saw is addressable and reports the same shape.
            for (LsgNode node : parsed.values()) {
                NodeHandle handle = snapshot.byObjectId(node.objectID);
                assertNotNull(handle, "node " + node.objectID + " missing from snapshot");
                assertEquals(node.objectID, handle.objectId());
                assertEquals(node.nodeName, handle.name());
                assertEquals(node.nodeType, handle.nodeType());
                assertEquals(node.hasGeometry(), handle.hasGeometry());
                assertEquals(node.attributes.size(), handle.attributes().size());
                if (node.hasGeometry()) {
                    assertNotNull(handle.geometry(), "geometry ref for " + node.objectID);
                }
            }

            // Roots and the child/parent wiring agree with the legacy hierarchy.
            assertEquals(reader.getRootNodes().size(), snapshot.roots().size());
            int reachable = 0;
            Set<Integer> reachableIds = new HashSet<>();
            for (NodeHandle root : snapshot.roots()) {
                assertNull(root.parent(), "root " + root.objectId() + " has a parent");
                reachable += assertSubtree(snapshot, root, reachableIds);
            }
            int parsedReachable = 0;
            for (LsgNode root : reader.getRootNodes()) {
                parsedReachable += countParsed(root);
            }
            assertEquals(parsedReachable, reachable, "nodes reachable from the roots");

            // Segment table of contents is exposed verbatim.
            assertEquals(reader.getTOCRecords().size(), snapshot.segments().size());
            assertNotNull(snapshot.fileHeader());
            int legacyMetadata = 0;
            for (MetaDataSegment segment : reader.getMetaDataSegments()) {
                legacyMetadata += segment.getElements().size();
            }
            assertEquals(legacyMetadata, snapshot.metadata().elements().size(), "metadata elements");
            int legacyPmi = 0;
            for (PmiDataSegment segment : reader.getPmiDataSegments()) {
                legacyPmi += segment.getElements().size();
            }
            assertEquals(legacyPmi, snapshot.pmi().elements().size(), "pmi elements");
            assertEquals(reader.getPmiDataSegments().size(), snapshot.pmi().pmiSegments().size(),
                    "pmi segments addressed by the snapshot");
        }
    }

    private static int countParsed(LsgNode node) {
        int total = 1;
        for (LsgNode child : node.children) {
            total += countParsed(child);
        }
        return total;
    }

    /** Walks one subtree, checks child/parent symmetry and acyclicity, and returns the node count. */
    private static int assertSubtree(JtSnapshot snapshot, NodeHandle node, Set<Integer> seen) {
        List<NodeHandle> stack = new ArrayList<>();
        stack.add(node);
        int visited = 0;
        while (!stack.isEmpty()) {
            NodeHandle current = stack.remove(stack.size() - 1);
            assertTrue(seen.add(current.objectId()), "cycle at " + current.objectId());
            visited++;
            for (NodeHandle child : current.children()) {
                assertEquals(current.id(), child.parent().id(), "parent of " + child.objectId());
                stack.add(child);
            }
        }
        return visited;
    }

    /**
     * A renderer and the writer both branch on {@link NodeKind}, so a node whose element the parser
     * knows has to be classified. The names come from the element enum, and the partition constant
     * carries no {@code _ELEMENT} suffix, which is easy to get wrong from the file's own spelling.
     */
    @Test
    void everyElementTheParserKnowsIsClassified() throws Exception {
        try (JtSnapshot snapshot = JtFile.open(EXAMPLE)) {
            NodeHandle partition = null;
            for (NodeHandle node : snapshot.nodes()) {
                assertTrue(node.kind() != NodeKind.UNKNOWN,
                        "unclassified element " + node.nodeType() + " on " + node.objectId());
                if ("PARTITION_NODE".equals(node.nodeType())) {
                    partition = node;
                }
            }
            assertNotNull(partition, "the fixture has no partition node");
            assertEquals(NodeKind.PARTITION, partition.kind());
            assertEquals(NodeKind.PARTITION, snapshot.roots().get(0).kind(),
                    "the partition is the root of the fixture");
        }
    }

    @Test
    void geometryDecodesThroughTheSnapshot() throws Exception {
        try (JtSnapshot snapshot = JtFile.open(EXAMPLE)) {
            int meshes = 0;
            for (NodeHandle node : snapshot.nodes()) {
                MeshView view = node.mesh();
                if (view == null) {
                    continue;
                }
                assertTrue(view.hasPositions(), "mesh on " + node.objectId() + " has no positions");
                assertTrue(view.vertexCount() > 0);
                meshes++;
            }
            assertTrue(meshes > 0, "no mesh decoded through the snapshot");
        }
    }

    /**
     * Bounds come from two places: the box a shape element carries in the file, and the union of
     * everything below a container. Both must hold, and the file's box must agree with the actual
     * vertices, otherwise a renderer cannot cull or frame a node.
     */
    @Test
    void boundsCoverTheGeometryTheyDescribe() throws Exception {
        try (JtSnapshot snapshot = JtFile.open(EXAMPLE)) {
            int shaped = 0;
            for (NodeHandle node : snapshot.nodes()) {
                MeshView view = node.mesh();
                if (view == null) {
                    continue;
                }
                shaped++;
                BoundingBox declared = node.bounds();
                assertTrue(declared.isValid(), "node " + node.objectId() + " has a mesh but no bounds");
                BoundingBox actual = vertexBounds(view);
                // The file box describes the exact B-rep; a tessellated LOD is an approximation of
                // it and its quantised vertices can poke slightly outside. Compare with a tolerance
                // scaled to the box, which still catches a box in the wrong space or on wrong node.
                float tolerance = Math.max(1e-3f, (declared.maxX() - declared.minX()) * 0.01f);
                tolerance = Math.max(tolerance, (declared.maxY() - declared.minY()) * 0.01f);
                tolerance = Math.max(tolerance, (declared.maxZ() - declared.minZ()) * 0.01f);
                assertTrue(declared.minX() <= actual.minX() + tolerance, "minX of " + node.objectId());
                assertTrue(declared.minY() <= actual.minY() + tolerance, "minY of " + node.objectId());
                assertTrue(declared.minZ() <= actual.minZ() + tolerance, "minZ of " + node.objectId());
                assertTrue(declared.maxX() >= actual.maxX() - tolerance, "maxX of " + node.objectId());
                assertTrue(declared.maxY() >= actual.maxY() - tolerance, "maxY of " + node.objectId());
                assertTrue(declared.maxZ() >= actual.maxZ() - tolerance, "maxZ of " + node.objectId());
            }
            assertTrue(shaped > 0, "no mesh in the example file");

            // A container is at least as large as everything it contains.
            for (NodeHandle node : snapshot.nodes()) {
                List<NodeHandle> children = node.children();
                if (children.isEmpty()) {
                    continue;
                }
                BoundingBox union = BoundingBox.EMPTY;
                for (NodeHandle child : children) {
                    union = union.merge(child.bounds());
                }
                if (!union.isValid()) {
                    continue;
                }
                BoundingBox declared = node.bounds();
                assertTrue(declared.isValid(), "container " + node.objectId() + " lost its bounds");
                assertTrue(declared.minX() <= union.minX() && declared.maxX() >= union.maxX(),
                        "x extent of container " + node.objectId());
                assertTrue(declared.minY() <= union.minY() && declared.maxY() >= union.maxY(),
                        "y extent of container " + node.objectId());
                assertTrue(declared.minZ() <= union.minZ() && declared.maxZ() >= union.maxZ(),
                        "z extent of container " + node.objectId());
            }
        }
    }

    private static BoundingBox vertexBounds(MeshView view) {
        BoundingBox box = BoundingBox.EMPTY;
        for (int i = 0; i < view.vertexCount(); i++) {
            box = box.merge(new BoundingBox(view.x(i), view.y(i), view.z(i),
                    view.x(i), view.y(i), view.z(i)));
        }
        return box;
    }

    /**
     * A transform is only useful if a renderer can compose it without walking anything: the local
     * row must be exactly what the file stored, the world row must be the product down the tree,
     * and an instance must point at the shape it instances.
     */
    @Test
    void transformsComposeDownTheTree() throws Exception {
        Path assembly = Path.of("src", "main", "resources", "9.5", "CoffeeMaker.jt").toAbsolutePath();
        JtReader reader = new JtReader();
        reader.startReading(assembly);
        try (JtSnapshot snapshot = JtFile.open(assembly)) {
            int local = 0;
            int instances = 0;
            for (NodeHandle node : snapshot.nodes()) {
                Matrix4x4f own = node.localTransform();
                if (!own.isIdentity()) {
                    local++;
                    // The parse state the reader produced is the only other source of the number,
                    // so the snapshot table cannot quietly reinterpret it.
                    LsgNode parsed = reader.getNodeMap().get(node.objectId());
                    assertNotNull(parsed, "no parsed node for " + node.objectId());
                    assertEquals(parsed.getLocalTransform(), own, "local transform of " + node.objectId());
                }

                Matrix4x4f world = node.worldTransform();
                NodeHandle parent = node.parent();
                if (parent == null) {
                    assertEquals(own, world, "a root's world transform is its own");
                } else if (own.isIdentity()) {
                    assertEquals(parent.worldTransform(), world,
                            "an untransformed node inherits its parent's space");
                } else {
                    assertEquals(parent.worldTransform().multiply(own), world,
                            "world transform of " + node.objectId());
                }

                if (node.isInstance()) {
                    instances++;
                    NodeHandle target = node.instanceTarget();
                    assertNotNull(target, "instance " + node.objectId() + " lost its target");
                    assertTrue(target.objectId() != node.objectId(),
                            "instance " + node.objectId() + " references itself");
                } else {
                    assertNull(node.instanceTarget(), "non-instance " + node.objectId() + " has a target");
                }
            }
            assertTrue(local > 0, "no non-identity transform in the assembly");
            assertTrue(instances > 0, "no instance node in the assembly");
        }
    }

    /**
     * An instance is a reference, not a containment edge: the same shape may be instanced many
     * times, so the child tables keep their one-parent invariant and the reference lives beside them.
     */
    @Test
    void instancesReferenceTheirTargetWithoutJoiningTheGraph() throws Exception {
        Path assembly = Path.of("src", "main", "resources", "9.5", "CoffeeMaker.jt").toAbsolutePath();
        try (JtSnapshot snapshot = JtFile.open(assembly)) {
            Map<Integer, Integer> instancedBy = new java.util.HashMap<>();
            for (NodeHandle node : snapshot.nodes()) {
                if (!node.isInstance()) {
                    continue;
                }
                instancedBy.merge(node.instanceTarget().objectId(), 1, Integer::sum);
                // The instance is not wired in as a child of its target.
                for (NodeHandle child : node.instanceTarget().children()) {
                    assertTrue(child.objectId() != node.objectId(),
                            "instance " + node.objectId() + " wrongly parented to its target");
                }
            }
            assertFalse(instancedBy.isEmpty());
            assertTrue(instancedBy.values().stream().anyMatch(count -> count > 1),
                    "no shape is instanced more than once, so the reference table is untested");
        }
    }

    /**
     * A JT file colours a part through a material attribute on the node, not on the shape the node
     * instances, so the numbers have to survive the parse as numbers. The string in the metadata map
     * is only there for the panel; a viewer cannot mix paint from it.
     */
    @Test
    void aMaterialAttributeBecomesATypedColourOnItsNode() throws Exception {
        Path assembly = Path.of("src", "main", "resources", "9.5", "CoffeeMaker.jt").toAbsolutePath();
        try (JtSnapshot snapshot = JtFile.open(assembly)) {
            NodeHandle blue = null;
            int coloured = 0;
            for (NodeHandle node : snapshot.nodes()) {
                NodeMaterial material = node.material();
                if (material == null) {
                    continue;
                }
                coloured++;
                if (Math.abs(material.blue() - 0.6f) < 1e-6f && material.red() == 0.0f
                        && material.green() == 0.0f) {
                    blue = node;
                }
            }
            assertTrue(coloured > 1, "the fixture carries no material attributes");
            assertNotNull(blue, "the fixture's blue part lost its colour");
            assertEquals(0.3f, blue.material().alpha(), 1e-6f, "the alpha was dropped");
            assertTrue(blue.material().isTransparent(), "an alpha of 0.3 is not translucent");
            assertNull(snapshot.byObjectId(0).material(),
                    "the partition carries no material of its own");
        }
    }

    /**
     * The file hides a node by setting bit 0 of its node flags, and the format says the flag applies
     * to the node <em>and its children</em>. The snapshot resolves that at freeze time, so a handle
     * must report the inherited state without walking up to the root.
     */
    @Test
    void ignoreFlagHidesTheWholeSubtree() {
        SnapshotBuilder builder = new SnapshotBuilder();
        int root = builder.addNode(1, NodeKind.ASSEMBLY, "root", "GROUP_NODE_ELEMENT", "g1",
                null, null);
        int hidden = builder.addNode(2, NodeKind.PART, "hidden", "PART_NODE_ELEMENT", "g2",
                null, null);
        int buried = builder.addNode(3, NodeKind.SHAPE, "buried", "TRI_STRIP_SET_SHAPE_NODE_ELEMENT",
                "g3", null, null);
        int sibling = builder.addNode(4, NodeKind.PART, "sibling", "PART_NODE_ELEMENT", "g4",
                null, null);
        builder.setNodeFlags(hidden, BaseNodeDataRecord.IGNORE_FLAG);
        // linkChildren takes object IDs, not node indices.
        builder.linkChildren(root, new int[] {2, 4});
        builder.linkChildren(hidden, new int[] {3});
        builder.setRoots(new int[] {1});

        try (JtSnapshot snapshot = builder.build(Path.of("synthetic-visibility.jt"), null,
                JtReadOptions.defaults())) {
            assertTrue(snapshot.byObjectId(1).visible(), "an untouched root");
            assertFalse(snapshot.byObjectId(2).visible(), "the node carrying the flag");
            assertFalse(snapshot.byObjectId(3).visible(), "a descendant of the flagged node");
            assertTrue(snapshot.byObjectId(4).visible(), "a sibling outside the flagged branch");
        }
    }

    /**
     * Only bit 0 is defined; the rest of the word is reserved and must not be read as visibility, so
     * a file that sets a reserved bit still renders.
     */
    @Test
    void reservedNodeFlagBitsDoNotAffectVisibility() {
        SnapshotBuilder builder = new SnapshotBuilder();
        int root = builder.addNode(1, NodeKind.ASSEMBLY, "root", "GROUP_NODE_ELEMENT", "g1",
                null, null);
        builder.setNodeFlags(root, 0xFFFF_FFFFL & ~BaseNodeDataRecord.IGNORE_FLAG);
        builder.setRoots(new int[] {1});

        try (JtSnapshot snapshot = builder.build(Path.of("synthetic-flags.jt"), null,
                JtReadOptions.defaults())) {
            assertTrue(snapshot.byObjectId(1).visible(), "reserved bits read as hidden");
        }
    }

    /**
     * A shape segment is the durable identity of a mesh, so the table of contents has to lead back to
     * the node that renders it. The table is keyed case-insensitively, so a query in the case the
     * table of contents happens to print must find the same node.
     */
    @Test
    void aShapeSegmentLeadsBackToTheNodeThatRendersIt() throws Exception {
        try (JtSnapshot snapshot = JtFile.open(EXAMPLE)) {
            int linked = 0;
            for (NodeHandle node : snapshot.nodes()) {
                GeometryRef geometry = node.geometry();
                if (geometry == null || geometry.guid() == null) {
                    continue;
                }
                String guid = geometry.guid();
                NodeHandle found = snapshot.nodeForSegment(guid);
                assertNotNull(found, "no node found for shape segment " + guid);
                assertEquals(node.objectId(), found.objectId());
                assertEquals(node.objectId(),
                        snapshot.nodeForSegment(guid.toUpperCase()).objectId(),
                        "the segment lookup is not case-insensitive");
                linked++;
            }
            assertTrue(linked > 0, "the fixture carries no shape segment with a GUID");
        }
    }

    @Test
    void closingFreesTheSnapshot() throws Exception {
        JtSnapshot snapshot = JtFile.open(EXAMPLE);
        int nodeCount = snapshot.nodeCount();
        snapshot.close();
        assertTrue(snapshot.isClosed());
        assertEquals(nodeCount, snapshot.nodeCount(), "tables stay readable for diagnostics");
        assertThrowsAfterClose(snapshot);
    }

    private static void assertThrowsAfterClose(JtSnapshot snapshot) {
        try {
            snapshot.rawSegment(snapshot.segments().get(0));
            throw new AssertionError("expected IllegalStateException after close");
        } catch (IllegalStateException expected) {
            // expected: the mapping belongs to the arena that close() freed
        }
    }
}
