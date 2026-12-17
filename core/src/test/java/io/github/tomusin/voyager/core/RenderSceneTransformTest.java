package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.hub.RenderMesh;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderScene.Change;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.hub.SceneSession;

/**
 * Placing a part at an absolute pose rather than sliding it by a step.
 *
 * <p>A shift is easy to get right because it is added on top of whatever the node already does. An
 * absolute pose has to be solved back into the delta the session stores, and the two things that make
 * that solve worth testing are that it lands exactly where it was asked to and that it stays
 * reversible - the file's own matrix is never rewritten, so a reset still gives the file back.</p>
 */
class RenderSceneTransformTest {

    private static final Path FIXTURE = Path.of("src/main/resources/9.5/CoffeeMaker.jt");

    /** The shape's placement in the file: a quarter turn about Z and a shift. */
    private static final Matrix4x4f FILE_TRANSFORM =
            Matrix4x4f.rotationZ(90.0f).multiply(Matrix4x4f.translation(2.0f, -3.0f, 4.0f));

    /** A placement from a bad file that collapses space onto a plane, so it has no inverse. */
    private static final Matrix4x4f FLATTENED_PLACEMENT =
            new Matrix4x4f(1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1);

    private record Fixture(JtSnapshot snapshot, RenderScene scene, List<Change> changes) {
        RenderSceneNode byObject(int objectId) {
            return scene.nodes().stream()
                    .filter(node -> node.objectId() == objectId)
                    .findFirst()
                    .orElseThrow();
        }
    }

    /**
     * Root (1) over a partition (2) holding a shape (3) that carries a non-identity placement, a shape
     * (4) that carries none, and a shape (5) whose placement collapses space onto a plane.
     */
    private static Fixture synthetic() {
        SnapshotBuilder builder = new SnapshotBuilder();
        int root = builder.addNode(1, NodeKind.ASSEMBLY, "root", "GROUP_NODE_ELEMENT", "g1", null, null);
        int partition = builder.addNode(2, NodeKind.PARTITION, "partition", "PART_NODE_ELEMENT", "g2",
                null, null);
        builder.addNode(3, NodeKind.SHAPE, "block", "TRI_STRIP_SET_SHAPE_NODE_ELEMENT", "g3", null, null);
        builder.addNode(4, NodeKind.SHAPE, "plain", "TRI_STRIP_SET_SHAPE_NODE_ELEMENT", "g4", null, null);
        builder.addNode(5, NodeKind.SHAPE, "flattened", "TRI_STRIP_SET_SHAPE_NODE_ELEMENT", "g5", null,
                null);
        builder.setTransform(builder.indexOf(3), FILE_TRANSFORM);
        builder.setTransform(builder.indexOf(5), FLATTENED_PLACEMENT);
        builder.linkChildren(root, new int[] { 2 });
        builder.linkChildren(partition, new int[] { 3, 4, 5 });
        builder.setRoots(new int[] { 1 });
        JtSnapshot snapshot = builder.build(Path.of("synthetic-transform.jt"), null,
                JtReadOptions.defaults());
        RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
        List<Change> changes = new ArrayList<>();
        scene.addListener(changes::add);
        return new Fixture(snapshot, scene, changes);
    }

    private static Fixture fromFile() throws IOException {
        JtSnapshot snapshot = JtFile.open(FIXTURE);
        RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
        List<Change> changes = new ArrayList<>();
        scene.addListener(changes::add);
        return new Fixture(snapshot, scene, changes);
    }

    /** The parts this scene can draw, in tree order. */
    private static List<RenderSceneNode> geometryOf(RenderScene scene) {
        List<RenderSceneNode> parts = new ArrayList<>();
        for (RenderSceneNode node : scene.nodes()) {
            if (node.mesh() != null) {
                parts.add(node);
            }
        }
        return parts;
    }

    private static float[] centre(RenderSceneNode node) {
        RenderMesh mesh = node.mesh();
        float[] m = node.modelTransform().storage();
        float x = 0.0f, y = 0.0f, z = 0.0f;
        int count = 0;
        for (int i = 0; i + 2 < mesh.positions().length; i += 3) {
            float px = mesh.positions()[i], py = mesh.positions()[i + 1], pz = mesh.positions()[i + 2];
            x += m[0] * px + m[4] * py + m[8] * pz + m[12];
            y += m[1] * px + m[5] * py + m[9] * pz + m[13];
            z += m[2] * px + m[6] * py + m[10] * pz + m[14];
            count++;
        }
        return new float[] { x / count, y / count, z / count };
    }

    private static float distance(float[] a, float[] b) {
        float dx = a[0] - b[0], dy = a[1] - b[1], dz = a[2] - b[2];
        return (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** Asserts that two matrices answer the same for the same handful of points. */
    private static void assertSamePlacement(Matrix4x4f expected, Matrix4x4f actual) {
        assertSamePlacement(expected, actual, "the two placements disagree");
    }

    private static void assertSamePlacement(Matrix4x4f expected, Matrix4x4f actual, String why) {
        float[][] probes = { { 0, 0, 0 }, { 1, 2, -3 }, { -7.5f, 0.25f, 4.0f } };
        for (float[] p : probes) {
            float[] e = apply(expected, p);
            float[] a = apply(actual, p);
            for (int i = 0; i < 3; i++) {
                assertEquals(e[i], a[i], 1.0e-4f,
                        why + ": probe " + java.util.Arrays.toString(p) + " differs on axis " + i);
            }
        }
    }

    private static float[] apply(Matrix4x4f m, float[] p) {
        float[] s = m.storage();
        return new float[] {
                s[0] * p[0] + s[4] * p[1] + s[8] * p[2] + s[12],
                s[1] * p[0] + s[5] * p[1] + s[9] * p[2] + s[13],
                s[2] * p[0] + s[6] * p[1] + s[10] * p[2] + s[14],
        };
    }

    @Test
    void aNodeStartsInThePoseTheFileGivesIt() {
        Fixture fixture = synthetic();
        try {
            RenderSceneNode shape = fixture.byObject(3);
            assertSamePlacement(FILE_TRANSFORM, fixture.scene.globalTransform(shape));
            assertEquals(0, fixture.scene.editCount());
            assertNull(fixture.byObject(4).session().editTransform(fixture.byObject(4).sourceNode().id()),
                    "a node with no placement reports no edit at all");
        } finally {
            fixture.snapshot.close();
        }
    }

    @Test
    void anAbsolutePoseLandsExactlyWhereItWasAskedFor() {
        Fixture fixture = synthetic();
        try {
            RenderSceneNode shape = fixture.byObject(3);
            Matrix4x4f wanted = Matrix4x4f.rotationY(37.0f).multiply(Matrix4x4f.translation(10.0f, 0.0f, -2.0f));

            assertTrue(fixture.scene.setNodeGlobalTransform(shape, wanted));

            assertSamePlacement(wanted, fixture.scene.globalTransform(shape));
            assertSamePlacement(wanted, shape.modelTransform(), "the scene draws with this matrix");
            assertEquals(1, fixture.scene.editCount(), "the pose is stored as an edit, not in the file");
        } finally {
            fixture.snapshot.close();
        }
    }

    @Test
    void aPlacedPartStillGivesTheFilePoseBackOnReset() {
        Fixture fixture = synthetic();
        try {
            RenderSceneNode shape = fixture.byObject(3);
            Matrix4x4f filePose = fixture.scene.globalTransform(shape);
            fixture.scene.select(shape);

            fixture.scene.setNodeGlobalTransform(shape, Matrix4x4f.translation(5.0f, 5.0f, 5.0f));
            fixture.scene.resetSelected();

            assertSamePlacement(filePose, fixture.scene.globalTransform(shape));
            assertEquals(0, fixture.scene.editCount(), "a reset must leave no edit behind");
        } finally {
            fixture.snapshot.close();
        }
    }

    @Test
    void aLocalPoseIsMeasuredAgainstWhereTheParentSitsNow() {
        Fixture fixture = synthetic();
        try {
            RenderSceneNode partition = fixture.byObject(2);
            RenderSceneNode shape = fixture.byObject(3);
            Matrix4x4f parentMove = Matrix4x4f.translation(100.0f, 0.0f, 0.0f);
            Matrix4x4f wantedLocal = Matrix4x4f.translation(1.0f, 2.0f, 3.0f);

            fixture.scene.setNodeGlobalTransform(partition, parentMove);
            assertTrue(fixture.scene.setNodeLocalTransform(shape, wantedLocal));

            assertSamePlacement(parentMove.multiply(wantedLocal), fixture.scene.globalTransform(shape),
                    "a child of a dragged parent follows it: the local pose is relative to the "
                            + "parent's current pose, not to the parent's file pose");
            assertSamePlacement(wantedLocal, fixture.scene.localTransform(shape));
        } finally {
            fixture.snapshot.close();
        }
    }

    @Test
    void aRootNodeIsPlacedAndReadInTheSpaceTheSceneDrawsIn() {
        Fixture fixture = synthetic();
        try {
            RenderSceneNode root = fixture.byObject(1);
            Matrix4x4f wanted = Matrix4x4f.translation(-4.0f, 8.0f, 1.0f);

            assertTrue(fixture.scene.setNodeLocalTransform(root, wanted));

            assertSamePlacement(wanted, fixture.scene.globalTransform(root));
            assertSamePlacement(wanted, fixture.scene.localTransform(root),
                    "a root has no parent to be relative to, so both readings agree");
        } finally {
            fixture.snapshot.close();
        }
    }

    @Test
    void theSceneSOrientationAndScaleStayOutOfThePose() {
        Fixture fixture = synthetic();
        try {
            RenderSceneNode shape = fixture.byObject(3);
            Matrix4x4f wanted = Matrix4x4f.translation(6.0f, 0.0f, 0.0f);
            fixture.scene.setUpAxis(RenderScene.UpAxis.NEGATIVE_Y);
            fixture.scene.setModelScale(2.0f);

            assertTrue(fixture.scene.setNodeGlobalTransform(shape, wanted));

            assertSamePlacement(wanted, fixture.scene.globalTransform(shape),
                    "the pose is stated in the space a move is measured in, which excludes the "
                            + "scene's own turn and scale");
            assertSamePlacement(RenderScene.UpAxis.NEGATIVE_Y.orientation().multiply(
                    Matrix4x4f.scale(2.0f)).multiply(wanted), shape.modelTransform());
        } finally {
            fixture.snapshot.close();
        }
    }

    @Test
    void aDegeneratePlacementIsRefusedRatherThanGuessedAt() {
        Fixture fixture = synthetic();
        try {
            RenderSceneNode flattened = fixture.byObject(5);
            Matrix4x4f before = fixture.scene.globalTransform(flattened);
            Matrix4x4f wanted = Matrix4x4f.translation(3.0f, 3.0f, 3.0f);

            assertFalse(fixture.scene.setNodeGlobalTransform(flattened, wanted));
            assertFalse(fixture.scene.setNodeLocalTransform(flattened, wanted));

            assertSamePlacement(before, fixture.scene.globalTransform(flattened),
                    "a refused write must leave the part exactly where it was");
            assertEquals(0, fixture.scene.editCount());

            // A part with usable axes can still be placed at a pose that flattens it: the pose is the
            // host's, and only the solve against the node's own axes can fail.
            RenderSceneNode shape = fixture.byObject(3);
            assertTrue(fixture.scene.setNodeGlobalTransform(shape, FLATTENED_PLACEMENT));
            assertSamePlacement(FLATTENED_PLACEMENT, fixture.scene.globalTransform(shape));
        } finally {
            fixture.snapshot.close();
        }
    }

    @Test
    void aPlacedPartKeepsAnOpenExplosionAndStillClosesCleanly() throws IOException {
        Fixture fixture = fromFile();
        try {
            List<RenderSceneNode> parts = geometryOf(fixture.scene);
            RenderSceneNode moved = parts.get(0);
            List<Matrix4x4f> filePlacements = parts.stream().map(RenderSceneNode::modelTransform).toList();

            fixture.scene.setExplosionFactor(1.0f, parts);
            float apartBefore = distance(centre(parts.get(0)), centre(parts.get(1)));

            fixture.scene.setNodeGlobalTransform(moved,
                    fixture.scene.globalTransform(moved).multiply(Matrix4x4f.translation(0.0f, 25.0f, 0.0f)));

            assertEquals(1.0f, fixture.scene.explosionFactor(), "placing a part does not close the spread");
            assertTrue(distance(centre(parts.get(0)), centre(parts.get(1))) > apartBefore * 0.5f,
                    "the parts are still spread, the moved one just sits elsewhere");

            fixture.scene.setExplosionFactor(0.0f, parts);

            for (int i = 0; i < parts.size(); i++) {
                if (parts.get(i) == moved) {
                    continue;
                }
                assertSamePlacement(filePlacements.get(i), parts.get(i).modelTransform(),
                        "closing the spread returns the untouched parts to the file's pose");
            }
            fixture.scene.discardAllEdits();
            for (int i = 0; i < parts.size(); i++) {
                assertSamePlacement(filePlacements.get(i), parts.get(i).modelTransform(),
                        "and discarding edits takes back the placed part too");
            }
            assertEquals(0, fixture.scene.editCount());
        } finally {
            fixture.snapshot.close();
        }
    }

    @Test
    void aPlacedPartIsAnnouncedAsATransformChange() {
        Fixture fixture = synthetic();
        try {
            RenderSceneNode shape = fixture.byObject(3);
            fixture.scene.setNodeGlobalTransform(shape, Matrix4x4f.translation(1.0f, 0.0f, 0.0f));

            assertEquals(1, fixture.changes.size());
            assertEquals(Change.Kind.TRANSFORM, fixture.changes.get(0).kind());
            assertEquals(shape, fixture.changes.get(0).node());

            Matrix4x4f flattened = Matrix4x4f.translation(1.0f, 1.0f, 1.0f);
            fixture.scene.setNodeGlobalTransform(fixture.byObject(5), flattened);
            assertEquals(1, fixture.changes.size(), "a refused write announces nothing");
        } finally {
            fixture.snapshot.close();
        }
    }

    @Test
    void aNodeFromAnotherSceneIsRefused() {
        Fixture fixture = synthetic();
        try (JtSnapshot other = syntheticSnapshot()) {
            RenderScene second = RenderScene.fromSession(SceneSession.of(other));
            RenderSceneNode foreign = nodeOf(second, 3);
            assertThrows(IllegalArgumentException.class, () -> fixture.scene.globalTransform(foreign));
            assertThrows(IllegalArgumentException.class,
                    () -> fixture.scene.setNodeGlobalTransform(foreign, Matrix4x4f.IDENTITY));
            assertThrows(NullPointerException.class, () -> fixture.scene.globalTransform(null));
        } finally {
            fixture.snapshot.close();
        }
    }

    private static JtSnapshot syntheticSnapshot() {
        SnapshotBuilder builder = new SnapshotBuilder();
        int root = builder.addNode(1, NodeKind.ASSEMBLY, "root", "GROUP_NODE_ELEMENT", "g1", null, null);
        builder.addNode(3, NodeKind.SHAPE, "block", "TRI_STRIP_SET_SHAPE_NODE_ELEMENT", "g3", null, null);
        builder.setTransform(builder.indexOf(3), FILE_TRANSFORM);
        builder.linkChildren(root, new int[] { 3 });
        builder.setRoots(new int[] { 1 });
        return builder.build(Path.of("synthetic-transform-other.jt"), null, JtReadOptions.defaults());
    }

    private static RenderSceneNode nodeOf(RenderScene scene, int objectId) {
        return scene.nodes().stream()
                .filter(node -> node.objectId() == objectId)
                .findFirst()
                .orElseThrow();
    }
}
