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

import io.github.tomusin.voyager.core.geometry.MeshView;
import io.github.tomusin.voyager.datastructures.TreeNode;
import io.github.tomusin.voyager.readers.JTReader;
import io.github.tomusin.voyager.segments.MetaDataSegment;

/**
 * The snapshot must describe exactly the same file the reader has always described. Every
 * assertion here compares the new index-addressed form against the legacy {@link TreeNode} walk,
 * so the API layer cannot quietly change what a file means.
 */
class JtSnapshotTest {

    private static final Path EXAMPLE =
            Path.of("src", "main", "resources", "example_block_jt10.3.jt").toAbsolutePath();

    @Test
    void snapshotMatchesReader() throws Exception {
        JTReader reader = new JTReader();
        reader.startReading(EXAMPLE);
        Map<Integer, TreeNode> legacy = reader.getTreeNodeMap();

        try (JtSnapshot snapshot = JtFile.open(EXAMPLE)) {
            assertFalse(snapshot.isClosed());
            assertEquals(legacy.size(), snapshot.nodeCount(), "node count");

            long legacyGeometry = legacy.values().stream().filter(TreeNode::hasGeometry).count();
            assertEquals(legacyGeometry, snapshot.geometryCount(), "geometry count");

            // Every legacy object ID is addressable and reports the same shape.
            for (TreeNode node : legacy.values()) {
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
            for (NodeId rootId : snapshot.roots()) {
                NodeHandle root = snapshot.node(rootId);
                assertNull(root.parent(), "root " + root.objectId() + " has a parent");
                reachable += assertSubtree(snapshot, root, reachableIds);
            }
            int legacyReachable = 0;
            for (TreeNode root : reader.getRootNodes()) {
                legacyReachable += countLegacy(root);
            }
            assertEquals(legacyReachable, reachable, "nodes reachable from the roots");

            // Segment table of contents is exposed verbatim.
            assertEquals(reader.getTOCRecords().size(), snapshot.segments().size());
            assertNotNull(snapshot.fileHeader());
            int legacyMetadata = 0;
            for (MetaDataSegment segment : reader.getMetaDataSegments()) {
                legacyMetadata += segment.getElements().size();
            }
            assertEquals(legacyMetadata, snapshot.metadata().elements().size(), "metadata elements");
            assertTrue(snapshot.pmi().isEmpty(), "PMI is not implemented yet");
        }
    }

    private static int countLegacy(TreeNode node) {
        int total = 1;
        for (TreeNode child : node.children) {
            total += countLegacy(child);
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
            for (NodeId childId : current.children()) {
                NodeHandle child = snapshot.node(childId);
                assertEquals(current.id(), child.parent(), "parent of " + child.objectId());
                stack.add(child);
            }
        }
        return visited;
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
