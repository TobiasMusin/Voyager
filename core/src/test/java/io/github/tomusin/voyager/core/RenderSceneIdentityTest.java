package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.hub.SceneSession;

/**
 * The three id spaces a host needs to reach a part: Voyager's own handle, the host's own id, and the
 * host's concatenated path id.
 *
 * <p>The load-bearing rules are that a {@code nodeId} is never reused, that a path id comes back byte
 * for byte (its padding spaces and sibling numbering are how the host tells two
 * identical parts apart), and that an unknown
 * id leaves the selection alone instead of throwing - a host routinely asks for parts it filtered out.</p>
 */
class RenderSceneIdentityTest {

    /**
     * root (1) over a partition (2) holding two identically named shapes (3, 4) and a shape (5) whose
     * name only partially matches the search word.
     */
    private static JtSnapshot synthetic() {
        SnapshotBuilder builder = new SnapshotBuilder();
        int root = builder.addNode(1, NodeKind.ASSEMBLY, "root", "GROUP_NODE_ELEMENT", "g1", null, null);
        int partition = builder.addNode(2, NodeKind.PARTITION, "partition", "PART_NODE_ELEMENT", "g2", null, null);
        builder.addNode(3, NodeKind.SHAPE, "MUTTER", "TRI_STRIP_SET_SHAPE_NODE_ELEMENT", "g3", null, null);
        builder.addNode(4, NodeKind.SHAPE, "MUTTER", "TRI_STRIP_SET_SHAPE_NODE_ELEMENT", "g4", null, null);
        builder.addNode(5, NodeKind.SHAPE, "MUTTERPLATTE", "TRI_STRIP_SET_SHAPE_NODE_ELEMENT", "g5", null, null);
        builder.linkChildren(root, new int[] { 2 });
        builder.linkChildren(partition, new int[] { 3, 4, 5 });
        builder.setRoots(new int[] { 1 });
        return builder.build(Path.of("synthetic-identity.jt"), null, JtReadOptions.defaults());
    }

    private record Fixture(JtSnapshot snapshot, SceneSession session, RenderScene scene) {
        RenderSceneNode byObject(int objectId) {
            return scene.nodes().stream()
                    .filter(node -> node.objectId() == objectId)
                    .findFirst()
                    .orElseThrow();
        }
    }

    private static Fixture fixture() {
        JtSnapshot snapshot = synthetic();
        SceneSession session = SceneSession.of(snapshot);
        return new Fixture(snapshot, session, RenderScene.fromSession(session));
    }

    @Test
    void nodeIdsAreUniqueAndSceneScoped() {
        Fixture fixture = fixture();
        try {
            List<RenderSceneNode> nodes = fixture.scene.nodes();
            assertEquals(nodes.size(), nodes.stream().map(RenderSceneNode::nodeId).distinct().count());
            assertTrue(nodes.stream().allMatch(node -> node.nodeId() > 0L));

            RenderSceneNode shape = fixture.byObject(3);
            assertSame(shape, fixture.scene.nodeById(shape.nodeId()).orElseThrow());
            assertFalse(fixture.scene.nodeById(999L).isPresent());

            // A second scene mints its own ids from scratch: they are scene-scoped, not global.
            try (JtSnapshot other = synthetic()) {
                RenderScene second = RenderScene.fromSession(SceneSession.of(other));
                RenderSceneNode otherShape = second.nodes().stream()
                        .filter(node -> node.objectId() == 3)
                        .findFirst()
                        .orElseThrow();
                assertEquals(shape.nodeId(), otherShape.nodeId(),
                        "ids restart per scene, so a host must qualify them across scenes");
            }
        } finally {
            fixture.snapshot.close();
        }
    }

    @Test
    void pathIdComesBackByteForByte() {
        Fixture fixture = fixture();
        try {
            RenderSceneNode shape = fixture.byObject(3);
            // A host's concatenated id, spelled the way a host spells it: the padding spaces and the
            // sibling index are what disambiguate two identical parts, so Voyager must not touch them.
            String pathId = "0:0:S000.000.001.001/XXX:0:G001    000000 0000 0001-MUTTER:1:  :2: ";
            fixture.scene.setPathId(shape, pathId);

            assertEquals(pathId, shape.pathId());
            assertSame(shape, fixture.scene.nodeByPathId(pathId).orElseThrow());
            assertFalse(fixture.scene.nodeByPathId(pathId.trim()).isPresent(),
                    "lookup is exact: no trimming, no normalisation");
            assertFalse(fixture.scene.nodeByPathId(pathId.substring(0, pathId.length() - 2)).isPresent(),
                    "lookup is exact: never a prefix");

            fixture.scene.setPathId(shape, null);
            assertNull(shape.pathId());
            assertFalse(fixture.scene.nodeByPathId(pathId).isPresent());
        } finally {
            fixture.snapshot.close();
        }
    }

    @Test
    void duplicateHostIdIsRejectedAndLeavesTheFirstNodeReachable() {
        Fixture fixture = fixture();
        try {
            RenderSceneNode first = fixture.byObject(3);
            RenderSceneNode second = fixture.byObject(4);
            fixture.scene.setHostId(first, "NUT-1");

            assertThrows(IllegalArgumentException.class, () -> fixture.scene.setHostId(second, "NUT-1"));
            assertSame(first, fixture.scene.nodeByHostId("NUT-1").orElseThrow());
            assertNull(second.hostId(), "the rejected node keeps no id");

            // Moving an id from one node to another is allowed and must not leave a stale entry.
            fixture.scene.setHostId(first, null);
            fixture.scene.setHostId(second, "NUT-1");
            assertSame(second, fixture.scene.nodeByHostId("NUT-1").orElseThrow());
        } finally {
            fixture.snapshot.close();
        }
    }

    @Test
    void unknownIdLeavesTheSelectionUntouched() {
        Fixture fixture = fixture();
        try {
            RenderSceneNode shape = fixture.byObject(3);
            RenderSceneNode other = fixture.byObject(4);
            fixture.scene.setPathId(other, "P4");
            fixture.scene.select(shape);

            assertFalse(fixture.scene.selectByPathId("nope"));
            assertFalse(fixture.scene.selectByHostId("nope"));
            assertFalse(fixture.scene.selectByName("SCHRAUBE"));
            assertSame(shape, fixture.scene.selectedNode(), "a miss must not clear or move the selection");

            assertTrue(fixture.scene.selectByPathId("P4"));
            assertSame(other, fixture.scene.selectedNode());
            assertTrue(fixture.scene.selectByHostId(setHost(fixture, 3, "NUT-3")));
            assertSame(shape, fixture.scene.selectedNode());
        } finally {
            fixture.snapshot.close();
        }
    }

    private static String setHost(Fixture fixture, int objectId, String hostId) {
        fixture.scene.setHostId(fixture.byObject(objectId), hostId);
        return hostId;
    }

    @Test
    void nameLookupReturnsEveryMatchExactFirst() {
        Fixture fixture = fixture();
        try {
            List<RenderSceneNode> mutters = fixture.scene.nodesByName("MUTTER");
            assertEquals(3, mutters.size(), "two exact matches plus the partial MUTTERPLATTE");
            assertEquals(List.of(3, 4, 5), mutters.stream().map(RenderSceneNode::objectId).toList(),
                    "exact matches in tree order first, then the contains matches");

            assertTrue(fixture.scene.selectByName("MUTTER"));
            assertEquals(3, fixture.scene.selectedNode().objectId());

            assertTrue(fixture.scene.nodesByName("SCHRAUBE").isEmpty());
            assertThrows(NullPointerException.class, () -> fixture.scene.nodesByName(null));
        } finally {
            fixture.snapshot.close();
        }
    }

    @Test
    void aNodeFromAnotherSceneIsRefused() {
        Fixture fixture = fixture();
        try (JtSnapshot other = synthetic()) {
            RenderScene second = RenderScene.fromSession(SceneSession.of(other));
            RenderSceneNode foreign = second.nodes().get(0);
            assertThrows(IllegalArgumentException.class, () -> fixture.scene.setHostId(foreign, "x"));
        } finally {
            fixture.snapshot.close();
        }
    }
}
