package io.github.tomusin.voyager.core;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.codec.BaseNodeDataRecord;
import io.github.tomusin.voyager.core.export.GltfExporter;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.core.hub.SceneSession.SceneNode;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for {@link SceneSession}, the editable hub on top of a {@link JtSnapshot}.
 *
 * <p>The corpus has no hidden nodes and only identity transforms, so the behaviour that matters
 * here — a user hiding a subtree, a transform stacked on the file's own, an edit that must never
 * touch the frozen snapshot — can only be checked against a synthetic snapshot.</p>
 */
class SceneSessionTest {

    /** Translation (5, 0, 0): the translation lives in {@code m03, m13, m23}. */
    private static final Matrix4x4f FILE_TRANSFORM =
            new Matrix4x4f(1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 5, 0, 0, 1);
    /** Translation (0, 0, 7). */
    private static final Matrix4x4f EDIT_TRANSFORM =
            new Matrix4x4f(1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 7, 1);

    @Test
    void theFileAlreadyHidesOneBranch() {
        try (JtSnapshot snapshot = synthetic()) {
            SceneSession session = SceneSession.of(snapshot);

            assertEquals(6, session.nodes().size());
            assertEquals(List.of(1, 2, 3, 6), objectIds(session.visibleNodes()));
            assertTrue(session.byObjectId(1).visible());
            assertFalse(session.byObjectId(4).visible(), "the node carrying the flag");
            assertFalse(session.byObjectId(5).visible(), "a descendant of the flagged node");
        }
    }

    @Test
    void hidingANodeDropsItsWholeSubtreeFromTheDrawList() {
        try (JtSnapshot snapshot = synthetic()) {
            SceneSession session = SceneSession.of(snapshot);

            session.setHidden(session.byObjectId(2).id(), true);

            assertEquals(1, session.editCount());
            assertEquals(List.of(1, 6), objectIds(session.visibleNodes()));
            assertFalse(session.byObjectId(2).visible());
            assertFalse(session.byObjectId(3).visible(), "the child of a hidden node is hidden too");
            assertTrue(session.byObjectId(6).visible(), "a sibling outside the hidden branch");

            session.setHidden(session.byObjectId(2).id(), false);

            assertEquals(0, session.editCount(), "undoing the only edit empties the overlay");
            assertEquals(List.of(1, 2, 3, 6), objectIds(session.visibleNodes()));
        }
    }

    @Test
    void aUserCannotShowWhatTheFileHid() {
        try (JtSnapshot snapshot = synthetic()) {
            SceneSession session = SceneSession.of(snapshot);
            NodeId flagged = session.byObjectId(4).id();
            assertFalse(session.byObjectId(4).visible(), "the file hid this node");

            session.setHidden(flagged, false);

            assertFalse(session.byObjectId(4).visible());
            assertFalse(session.isEditedHidden(flagged), "the show request itself was recorded");
            assertFalse(objectIds(session.visibleNodes()).contains(4));
        }
    }

    @Test
    void anEditTransformStacksOnTopOfTheFilesTransform() {
        try (JtSnapshot snapshot = synthetic()) {
            SceneSession session = SceneSession.of(snapshot);
            SceneNode shape = session.byObjectId(3);

            assertEquals(FILE_TRANSFORM, shape.worldTransform());
            assertEquals(FILE_TRANSFORM, shape.fileWorldTransform());

            session.setTransform(shape.id(), EDIT_TRANSFORM);

            Matrix4x4f composed = shape.worldTransform();
            assertEquals(FILE_TRANSFORM, shape.fileWorldTransform(), "the file's row never changes");
            assertEquals(5.0f, composed.m03());
            assertEquals(0.0f, composed.m13());
            assertEquals(7.0f, composed.m23());
            assertEquals(EDIT_TRANSFORM, session.editTransform(shape.id()));

            session.setTransform(shape.id(), Matrix4x4f.IDENTITY);

            assertEquals(FILE_TRANSFORM, shape.worldTransform());
            assertEquals(0, session.editCount(), "an identity delta is not an edit");
        }
    }

    @Test
    void discardingTheSessionLeavesTheSnapshotUntouchedAndReusable() {
        try (JtSnapshot snapshot = synthetic()) {
            SceneSession session = SceneSession.of(snapshot);
            session.setHidden(session.byObjectId(2).id(), true);
            session.setTransform(session.byObjectId(3).id(), EDIT_TRANSFORM);
            session.setTags(session.byObjectId(1).id(), new String[] { "brake" });

            assertEquals(3, session.editCount());
            assertEquals(List.of(1, 6), objectIds(session.visibleNodes()));

            session.discardEdits();

            assertEquals(0, session.editCount());
            assertEquals(4, session.visibleNodes().size());
            assertEquals(FILE_TRANSFORM, snapshot.byObjectId(3).worldTransform());
            assertTrue(snapshot.byObjectId(2).visible());
            assertEquals(4, SceneSession.of(snapshot).visibleNodes().size());
        }
    }

    @Test
    void tagsRoundTripAndClearingAnEditRestoresTheFile() {
        try (JtSnapshot snapshot = synthetic()) {
            SceneSession session = SceneSession.of(snapshot);
            NodeId id = session.byObjectId(3).id();

            assertNull(session.tags(id));
            session.setTags(id, new String[] { "brake", "safety" });
            session.setHidden(id, true);

            assertArrayEquals(new String[] { "brake", "safety" }, session.tags(id));
            assertArrayEquals(new String[] { "brake", "safety" }, session.byObjectId(3).tags());
            assertTrue(session.isEditedHidden(id));

            session.clearEdit(id);

            assertEquals(0, session.editCount());
            assertNull(session.tags(id));
            assertFalse(session.isEditedHidden(id));
            assertTrue(session.byObjectId(3).visible());
            assertEquals(FILE_TRANSFORM, session.byObjectId(3).worldTransform());
        }
    }

    @Test
    void manyEditsSurviveTheOverlayGrowing() {
        try (JtSnapshot snapshot = synthetic()) {
            SceneSession session = SceneSession.of(snapshot);
            for (int objectId = 1; objectId <= 6; objectId++) {
                session.setHidden(session.byObjectId(objectId).id(), true);
            }

            assertEquals(6, session.editCount());
            assertEquals(0, session.visibleNodes().size());

            session.setHidden(session.byObjectId(1).id(), false);
            assertEquals(List.of(1), objectIds(session.visibleNodes()), "the root alone; children stay hidden");
            assertEquals(5, session.editCount());

            session.setHidden(session.byObjectId(2).id(), false);
            assertEquals(List.of(1, 2), objectIds(session.visibleNodes()), "node 3 is hidden on its own");

            session.setHidden(session.byObjectId(3).id(), false);

            assertEquals(3, session.editCount());
            assertEquals(List.of(1, 2, 3), objectIds(session.visibleNodes()));
        }
    }

    @Test
    void handlesStillReachTheFile() {
        try (JtSnapshot snapshot = synthetic()) {
            SceneSession session = SceneSession.of(snapshot);
            SceneNode shape = session.byObjectId(3);

            assertEquals("TRI_STRIP_SET_SHAPE_NODE_ELEMENT", shape.nodeType());
            assertEquals(NodeKind.SHAPE, shape.kind());
            assertEquals("block", shape.name());
            assertFalse(shape.hasGeometry());
            assertEquals(List.of(), objectIds(shape.children()));
            assertEquals(List.of(3), objectIds(session.byObjectId(2).children()));
            assertEquals(List.of(2, 4, 6), objectIds(session.root().children()));
            assertEquals(2, shape.parent().objectId());

            assertEquals(shape.id(), session.node(shape.id()).id());
            assertEquals(session.root().id(), session.byObjectId(1).id());
            assertNull(session.byObjectId(999));
            assertThrows(IllegalArgumentException.class, () -> session.setHidden(new NodeId(-1), true));
        }
    }

    /**
     * A snapshot can hold a loop: the builder links a node to whichever node asks for it first, so
     * two nodes that each name the other as a child end up as a two-node cycle that is still
     * reachable from a root. {@code visibleByEdits} walks the parent chain, so it has to stop on its
     * own rather than spin forever.
     */
    @Test
    void aNodeLinkedIntoItsOwnAncestorStillAnswersForVisibility() {
        SnapshotBuilder builder = new SnapshotBuilder();
        builder.addNode(1, NodeKind.ASSEMBLY, "top", "GROUP_NODE_ELEMENT", "g1", null, null);
        builder.addNode(2, NodeKind.ASSEMBLY, "below", "GROUP_NODE_ELEMENT", "g2", null, null);
        builder.addNode(3, NodeKind.SHAPE, "leaf", "TRI_STRIP_SET_SHAPE_NODE_ELEMENT", "g3", null, null);
        builder.linkChildren(1, new int[] { 2, 3 });
        builder.linkChildren(2, new int[] { 1 });
        builder.setRoots(new int[] { 1 });
        try (JtSnapshot snapshot = builder.build(java.nio.file.Path.of("synthetic-loop.jt"), null,
                JtReadOptions.defaults())) {
            SceneSession session = SceneSession.of(snapshot);

            assertTrue(session.byObjectId(3).visible());
            assertTrue(session.byObjectId(2).visible(), "both nodes of the loop");

            session.setHidden(session.byObjectId(2).id(), true);
            assertFalse(session.byObjectId(3).visible(), "hidden through the loop");
            assertFalse(session.byObjectId(1).visible(), "hidden through its own child");
        }
    }

    /**
     * Root (1) with a partition (2) holding a shape (3), a part (6) that stays visible, and a part
     * (4) the file hid which holds a part (5). Node 3 carries a non-identity local transform, so it
     * also exercises the world-transform table the session composes its deltas onto.
     */
    private static JtSnapshot synthetic() {
        SnapshotBuilder builder = new SnapshotBuilder();
        int root = builder.addNode(1, NodeKind.ASSEMBLY, "root", "GROUP_NODE_ELEMENT", "g1",
                null, null);
        int partition = builder.addNode(2, NodeKind.PARTITION, "partition", "PART_NODE_ELEMENT", "g2",
                null, null);
        int shape = builder.addNode(3, NodeKind.SHAPE, "block", "TRI_STRIP_SET_SHAPE_NODE_ELEMENT",
                "g3", null, null);
        int flagged = builder.addNode(4, NodeKind.PART, "hidden", "PART_NODE_ELEMENT", "g4",
                null, null);
        builder.addNode(5, NodeKind.PART, "buried", "PART_NODE_ELEMENT", "g5", null, null);
        builder.addNode(6, NodeKind.SHAPE, "child", "TRI_STRIP_SET_SHAPE_NODE_ELEMENT", "g6",
                null, null);

        builder.setNodeFlags(flagged, BaseNodeDataRecord.IGNORE_FLAG);
        builder.setTransform(shape, FILE_TRANSFORM);
        // linkChildren takes object IDs, not node indices.
        builder.linkChildren(root, new int[] { 2, 4, 6 });
        builder.linkChildren(partition, new int[] { 3 });
        builder.linkChildren(flagged, new int[] { 5 });
        builder.setRoots(new int[] { 1 });
        return builder.build(java.nio.file.Path.of("synthetic-hub.jt"), null,
                JtReadOptions.defaults());
    }

    private static List<Integer> objectIds(List<SceneNode> nodes) {
        List<Integer> ids = new ArrayList<>(nodes.size());
        for (SceneNode node : nodes) {
            ids.add(node.objectId());
        }
        return ids;
    }

    // ------------------------------------------------------------------
    // Phase C "done when": the exporter reads through the session, so an
    // edit changes what is drawn. Checked on a committed fixture because
    // the synthetic snapshot carries no geometry.
    // ------------------------------------------------------------------

    private static final java.nio.file.Path FIXTURE =
            java.nio.file.Path.of("src/main/resources/9.5/CoffeeMaker.jt");

    @Test
    void hidingANodeDropsItsMeshesFromTheExport() throws java.io.IOException {
        org.junit.jupiter.api.Assumptions.assumeTrue(java.nio.file.Files.exists(FIXTURE),
                "committed fixture missing");
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            SceneSession session = SceneSession.of(snapshot);
            SceneNode shape = session.visibleNodes().stream()
                    .filter(SceneNode::hasGeometry)
                    .findFirst()
                    .orElseThrow();

            java.nio.file.Path before = java.nio.file.Path.of(
                    System.getProperty("java.io.tmpdir"), "voyager-export-before.glb");
            GltfExporter.export(session, before, "finest",
                    GltfExporter.NormalMode.NORMALIZED, GltfExporter.Format.GLB);

            session.setHidden(shape.id(), true);
            java.nio.file.Path after = java.nio.file.Path.of(
                    System.getProperty("java.io.tmpdir"), "voyager-export-after.glb");
            GltfExporter.export(session, after, "finest",
                    GltfExporter.NormalMode.NORMALIZED, GltfExporter.Format.GLB);

            int drawn = countMeshes(before);
            int hidden = countMeshes(after);
            assertTrue(hidden < drawn, "hiding " + shape.name() + " should drop meshes: "
                    + drawn + " -> " + hidden);
            assertTrue(session.visibleNodes().stream().noneMatch(n -> n.id().equals(shape.id())));
        }
    }

    /**
     * The session is also what decides <i>which</i> tessellation of a {@code RangeLOD} span is
     * drawn. Checked on the committed three-tier fixture, whose LOD0 group is an empty placeholder.
     */
    @Test
    void theSessionExposesTheTiersASelectionKeeps() throws java.io.IOException {
        java.nio.file.Path lodFixture = java.nio.file.Path.of("src/main/resources/example_block_jt10.3.jt");
        org.junit.jupiter.api.Assumptions.assumeTrue(java.nio.file.Files.exists(lodFixture),
                "committed LOD fixture missing");
        try (JtSnapshot snapshot = JtFile.open(lodFixture)) {
            SceneSession session = SceneSession.of(snapshot);

            assertEquals(3, session.geometryNodes(LodSelector.Selection.all()).size());
            assertEquals(1, session.geometryNodes().size(),
                    "the read options default to the finest tier that has geometry");
            assertEquals(1, session.geometryNodes(LodSelector.Selection.tiers(1)).size());
            assertEquals(List.of(10), objectIds(session.geometryNodes(LodSelector.Selection.tiers(1))));
        }
    }

    @Test
    void readOptionsDriveTheTiersTheSessionShows() throws java.io.IOException {
        java.nio.file.Path lodFixture = java.nio.file.Path.of("src/main/resources/example_block_jt10.3.jt");
        org.junit.jupiter.api.Assumptions.assumeTrue(java.nio.file.Files.exists(lodFixture),
                "committed LOD fixture missing");
        try (JtSnapshot all = JtFile.open(lodFixture, JtReadOptions.defaults().withLod("all"));
                JtSnapshot finest = JtFile.open(lodFixture)) {
            assertEquals(3, SceneSession.of(all).geometryNodes().size());
            assertEquals(1, SceneSession.of(finest).geometryNodes().size());
        }
    }

    /** Counts {@code "mesh":} slots in the JSON chunk of a GLB. */
    private static int countMeshes(java.nio.file.Path glb) throws java.io.IOException {
        byte[] bytes = java.nio.file.Files.readAllBytes(glb);
        int jsonLength = (bytes[12] & 0xFF) | ((bytes[13] & 0xFF) << 8)
                | ((bytes[14] & 0xFF) << 16) | ((bytes[15] & 0xFF) << 24);
        String json = new String(bytes, 20, jsonLength, java.nio.charset.StandardCharsets.ISO_8859_1);
        int count = 0;
        for (int i = json.indexOf("\"mesh\":"); i >= 0; i = json.indexOf("\"mesh\":", i + 1)) {
            count++;
        }
        return count;
    }
}
