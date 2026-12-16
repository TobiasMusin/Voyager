package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderScene.Change;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.hub.SceneSession;

/**
 * The one multiplier that says what a file's bare numbers mean.
 *
 * <p>The load-bearing rules are that the scale reaches the draw transform (so bounds, framing and
 * picking follow for free) while never touching what the file said, and that a host toggling the mode
 * is told about it exactly once.</p>
 */
class RenderSceneScaleTest {

    /** Root (1) over a partition (2) holding a shape (3). */
    private static JtSnapshot synthetic() {
        SnapshotBuilder builder = new SnapshotBuilder();
        int root = builder.addNode(1, NodeKind.ASSEMBLY, "root", "GROUP_NODE_ELEMENT", "g1", null, null);
        int partition = builder.addNode(2, NodeKind.PARTITION, "partition", "PART_NODE_ELEMENT", "g2", null, null);
        builder.addNode(3, NodeKind.SHAPE, "block", "TRI_STRIP_SET_SHAPE_NODE_ELEMENT", "g3", null, null);
        builder.linkChildren(root, new int[] { 2 });
        builder.linkChildren(partition, new int[] { 3 });
        builder.setRoots(new int[] { 1 });
        return builder.build(Path.of("synthetic-scale.jt"), null, JtReadOptions.defaults());
    }

    private record Fixture(JtSnapshot snapshot, RenderScene scene, RenderSceneNode shape, List<Change> changes) {
    }

    private static Fixture fixture() {
        JtSnapshot snapshot = synthetic();
        SceneSession session = SceneSession.of(snapshot);
        RenderScene scene = RenderScene.fromSession(session);
        List<Change> changes = new ArrayList<>();
        scene.addListener(changes::add);
        RenderSceneNode shape = scene.nodes().stream()
                .filter(node -> node.objectId() == 3)
                .findFirst()
                .orElseThrow();
        return new Fixture(snapshot, scene, shape, changes);
    }

    @Test
    void theScaleMultipliesTheDrawTransformButNeverTheFile() {
        Fixture fixture = fixture();
        try {
            Matrix4x4f fileTransform = fixture.shape.fileDisplayTransform();
            assertEquals(1.0f, fixture.scene.modelScale(), "a scene starts in the file's own numbers");
            assertEquals(fileTransform, fixture.scene.modelTransform(fixture.shape));

            fixture.scene.setModelScale(1000.0f);

            assertEquals(Matrix4x4f.scale(1000.0f).multiply(fileTransform),
                    fixture.scene.modelTransform(fixture.shape),
                    "the scale is applied above everything, so the whole model grows about the origin");
            assertEquals(fileTransform, fixture.shape.fileDisplayTransform(),
                    "scaling the view must not rewrite what the file said");
            assertEquals(fileTransform, fixture.shape.sourceNode().fileWorldTransform(),
                    "scaling the view must not rewrite the session");
        } finally {
            fixture.snapshot.close();
        }
    }

    /**
     * The scale and the turn are separate settings that compose in one fixed order: the turn is about
     * the model's own axes, the scale is about the world, so a host can set either in either order.
     */
    @Test
    void theScaleComposesAboveTheOrientation() {
        Fixture fixture = fixture();
        try {
            fixture.scene.setUpAxis(RenderScene.UpAxis.Z);
            fixture.scene.setModelScale(0.001f);
            Matrix4x4f expected = Matrix4x4f.scale(0.001f)
                    .multiply(RenderScene.UpAxis.Z.orientation().multiply(fixture.shape.fileDisplayTransform()));
            assertEquals(expected, fixture.scene.modelTransform(fixture.shape));
        } finally {
            fixture.snapshot.close();
        }
    }

    @Test
    void changingTheScaleIsAnnouncedOnceAndSilentlyWhenUnchanged() {
        Fixture fixture = fixture();
        try {
            fixture.scene.setModelScale(Units.METRE.factorTo(Units.MILLIMETRE));
            assertEquals(List.of(Change.Kind.SCALE),
                    fixture.changes.stream().map(Change::kind).toList());
            assertEquals(1000.0f, fixture.scene.modelScale(),
                    "a host picks the unit, it does not hand-roll the factor");

            fixture.scene.setModelScale(1000.0f);
            assertEquals(1, fixture.changes.size(), "setting the scale it already has says nothing");
        } finally {
            fixture.snapshot.close();
        }
    }

    @Test
    void aScaleThatIsNotAPositiveFiniteNumberIsRefused() {
        Fixture fixture = fixture();
        try {
            for (float bad : new float[] { 0.0f, -1.0f, Float.NaN, Float.POSITIVE_INFINITY }) {
                assertThrows(IllegalArgumentException.class, () -> fixture.scene.setModelScale(bad));
            }
            assertEquals(1.0f, fixture.scene.modelScale(), "a refused scale leaves the scene alone");
            assertTrueNoChanges(fixture.changes);
        } finally {
            fixture.snapshot.close();
        }
    }

    private static void assertTrueNoChanges(List<Change> changes) {
        if (!changes.isEmpty()) {
            throw new AssertionError("a refused scale announced " + changes);
        }
    }

    @Test
    void unitFactorsRoundTrip() {
        assertEquals(0.001f, Units.MILLIMETRE.factorTo(Units.METRE));
        assertEquals(1000.0f, Units.METRE.factorTo(Units.MILLIMETRE));
        assertEquals(25.4f, Units.INCH.millimetresPerUnit());
        assertEquals(1.0f, Units.INCH.factorTo(Units.INCH));

        float lengthInMillimetres = 1234.5f;
        float there = lengthInMillimetres * Units.MILLIMETRE.factorTo(Units.FOOT);
        float back = there * Units.FOOT.factorTo(Units.MILLIMETRE);
        assertEquals(lengthInMillimetres, back, 1e-3f);
        assertEquals(4.0f, 101.6f * Units.MILLIMETRE.factorTo(Units.INCH), 1e-4f);
    }
}
