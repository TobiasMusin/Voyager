package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderScene.Change;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.hub.SceneSession;

/**
 * The seam that keeps a scene-graph panel and a 3D view showing the same thing. Both panels read one
 * {@link RenderScene}, so the scene has to say when it changed rather than have each panel guess.
 *
 * <p>A synthetic snapshot is enough: none of what is announced needs geometry, and the committed
 * fixture would only make these assertions slower to read.</p>
 */
class RenderSceneListenerTest {

    /** Root (1) over a partition (2) holding a shape (3), plus a shape (6) outside the partition. */
    private static JtSnapshot synthetic() {
        SnapshotBuilder builder = new SnapshotBuilder();
        int root = builder.addNode(1, NodeKind.ASSEMBLY, "root", "GROUP_NODE_ELEMENT", "g1", null, null);
        int partition = builder.addNode(2, NodeKind.PARTITION, "partition", "PART_NODE_ELEMENT", "g2", null, null);
        builder.addNode(3, NodeKind.SHAPE, "block", "TRI_STRIP_SET_SHAPE_NODE_ELEMENT", "g3", null, null);
        builder.addNode(6, NodeKind.SHAPE, "child", "TRI_STRIP_SET_SHAPE_NODE_ELEMENT", "g6", null, null);
        builder.linkChildren(root, new int[] { 2, 6 });
        builder.linkChildren(partition, new int[] { 3 });
        builder.setRoots(new int[] { 1 });
        return builder.build(Path.of("synthetic-listener.jt"), null, JtReadOptions.defaults());
    }

    /** A scene, the shape inside it, and the changes the scene announced, in order. */
    private record Fixture(JtSnapshot snapshot, SceneSession session, RenderScene scene,
            RenderSceneNode shape, List<Change> changes) {
    }

    private static Fixture fixture(Consumer<Change> extraListener) {
        JtSnapshot snapshot = synthetic();
        SceneSession session = SceneSession.of(snapshot);
        RenderScene scene = RenderScene.fromSession(session);
        List<Change> changes = new ArrayList<>();
        scene.addListener(changes::add);
        if (extraListener != null) {
            scene.addListener(extraListener);
        }
        RenderSceneNode shape = scene.nodes().stream()
                .filter(node -> node.objectId() == 3)
                .findFirst()
                .orElseThrow();
        return new Fixture(snapshot, session, scene, shape, changes);
    }

    @Test
    void selectingAnnouncesTheNodeAndSelectingItAgainIsSilent() {
        Fixture fixture = fixture(null);
        try {
            fixture.scene.select(fixture.shape);
            fixture.scene.select(fixture.shape);
            fixture.scene.select(null);

            assertEquals(List.of(Change.Kind.SELECTION, Change.Kind.SELECTION), kinds(fixture.changes));
            assertSame(fixture.shape, fixture.changes.get(0).node());
            assertNull(fixture.changes.get(1).node(), "clearing the selection names no node");
        } finally {
            fixture.snapshot.close();
        }
    }

    @Test
    void hidingAnnouncesVisibilityFromEitherDoor() {
        Fixture fixture = fixture(null);
        try {
            fixture.shape.setVisible(false);
            fixture.scene.select(fixture.shape);
            fixture.scene.toggleSelectedVisibility();

            assertEquals(List.of(Change.Kind.VISIBILITY, Change.Kind.SELECTION, Change.Kind.VISIBILITY),
                    fixture.changes.stream().map(Change::kind).toList());
            assertSame(fixture.shape, fixture.changes.get(0).node());
            assertSame(fixture.shape, fixture.changes.get(2).node());
        } finally {
            fixture.snapshot.close();
        }
    }

    @Test
    void anEditAnnouncesWhatItCouldHaveChanged() {
        Fixture fixture = fixture(null);
        try {
            fixture.scene.select(fixture.shape);
            fixture.changes.clear();

            fixture.scene.nudgeSelected(1.0f, 0.0f, 0.0f);
            assertEquals(List.of(Change.Kind.TRANSFORM), kinds(fixture.changes));

            fixture.changes.clear();
            fixture.shape.setVisible(false);
            fixture.changes.clear();
            fixture.scene.resetSelected();
            // An edit can be a hide or a move, and clearing it may undo either, so a panel that
            // refreshed for one and not the other would be left showing a stale row.
            assertEquals(List.of(Change.Kind.VISIBILITY, Change.Kind.TRANSFORM), kinds(fixture.changes));

            fixture.changes.clear();
            fixture.scene.discardAllEdits();
            assertEquals(List.of(Change.Kind.EDITS_DISCARDED), kinds(fixture.changes));
            assertNull(fixture.changes.getFirst().node(), "the change covers the whole scene");
        } finally {
            fixture.snapshot.close();
        }
    }

    /**
     * Turning the scene is a whole-scene change: a tree panel need not refresh, but the renderer and
     * the camera do, so exactly one announcement with no node has to arrive - and none at all when
     * the caller asks for the orientation the scene already has.
     */
    @Test
    void turningTheSceneAnnouncesOnceAndIsSilentWhenNothingChanges() {
        Fixture fixture = fixture(null);
        try {
            assertEquals(Matrix4x4f.IDENTITY, fixture.scene.orientation(), "a fresh scene draws the file as stored");

            fixture.scene.setOrientation(RenderScene.UpAxis.Z.orientation());
            fixture.scene.setOrientation(RenderScene.UpAxis.Z.orientation());
            assertEquals(List.of(Change.Kind.ORIENTATION), kinds(fixture.changes));
            assertNull(fixture.changes.getFirst().node(), "the change covers the whole scene");
            assertEquals(RenderScene.UpAxis.Z.orientation(), fixture.scene.orientation());

            fixture.changes.clear();
            fixture.scene.setOrientation(Matrix4x4f.IDENTITY);
            assertEquals(List.of(Change.Kind.ORIENTATION), kinds(fixture.changes));

            assertThrows(NullPointerException.class, () -> fixture.scene.setOrientation(null));
        } finally {
            fixture.snapshot.close();
        }
    }

    @Test
    void aHostEditingTheSessionDirectlyHasToAnnounceItHimself() {
        Fixture fixture = fixture(null);
        try {
            fixture.session.setHidden(fixture.shape.sourceNode().id(), true);
            assertEquals(List.of(), fixture.changes, "editing the session alone says nothing");

            fixture.scene.announce(new Change(Change.Kind.VISIBILITY, fixture.shape));
            assertEquals(List.of(Change.Kind.VISIBILITY), kinds(fixture.changes));
            assertSame(fixture.shape, fixture.changes.getFirst().node());
        } finally {
            fixture.snapshot.close();
        }
    }

    @Test
    void aRemovedListenerHearsNothing() {
        List<Change> extra = new ArrayList<>();
        Consumer<Change> listener = extra::add;
        Fixture fixture = fixture(listener);
        try {
            fixture.scene.select(fixture.shape);
            fixture.scene.removeListener(listener);
            fixture.scene.select(null);

            assertEquals(1, extra.size(), "the removed listener stopped hearing");
            assertEquals(2, fixture.changes.size(), "the scene's own listener keeps hearing");
        } finally {
            fixture.snapshot.close();
        }
    }

    private static List<Change.Kind> kinds(List<Change> changes) {
        return changes.stream().map(Change::kind).toList();
    }
}
