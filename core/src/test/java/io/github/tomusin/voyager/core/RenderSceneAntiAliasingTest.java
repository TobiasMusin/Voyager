package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderScene.Change;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.core.render.AntiAliasing;

/**
 * The scene's anti-aliasing setting: what it starts at, what it tells the listeners, and what it
 * refuses to accept.
 *
 * <p>The count is scene state rather than view state because a surface has to know it before the
 * surface exists — that is when the driver allocates the sample storage — and a scene is the one
 * thing the tree, the canvas and the controls all read. These tests pin the parts of that promise a
 * host relies on: a default that is not "off", one announcement per real change, and a refusal that
 * reaches the caller instead of a silent rounding.</p>
 */
class RenderSceneAntiAliasingTest {

    private static JtSnapshot synthetic() {
        SnapshotBuilder builder = new SnapshotBuilder();
        builder.addNode(1, NodeKind.ASSEMBLY, "root", "GROUP_NODE_ELEMENT", "g1", null, null);
        builder.setRoots(new int[] { 1 });
        return builder.build(Path.of("synthetic-anti-aliasing.jt"), null, JtReadOptions.defaults());
    }

    private record Fixture(RenderScene scene, List<Change> changes) {
    }

    private static Fixture fixture() {
        RenderScene scene = RenderScene.fromSession(SceneSession.of(synthetic()));
        List<Change> changes = new ArrayList<>();
        scene.addListener(changes::add);
        return new Fixture(scene, changes);
    }

    @Test
    void aSceneStartsAtTheDefaultSampleCount() {
        Fixture fixture = fixture();
        assertEquals(RenderScene.DEFAULT_SAMPLE_COUNT, fixture.scene.sampleCount(),
                "a scene that says nothing about edges still has to say what to ask for");
    }

    @Test
    void changingTheSampleCountTellsTheListenersOnce() {
        Fixture fixture = fixture();
        int anders = RenderScene.DEFAULT_SAMPLE_COUNT == 16 ? 8 : 16;
        fixture.scene.setSampleCount(anders);

        assertEquals(anders, fixture.scene.sampleCount());
        assertEquals(1, fixture.changes.size());
        assertEquals(Change.Kind.ANTI_ALIASING, fixture.changes.get(0).kind());
    }

    /**
     * A surface rebuilds its colour and depth buffers on this change, so an announcement that changes
     * nothing would cost a real rebuild for nothing.
     */
    @Test
    void settingTheSameSampleCountAgainSaysNothing() {
        Fixture fixture = fixture();
        fixture.scene.setSampleCount(RenderScene.DEFAULT_SAMPLE_COUNT);

        assertEquals(0, fixture.changes.size(),
                "the default asked for again is not a change, and a surface would rebuild for it");

        fixture.scene.setSampleCount(0);
        int afterFirst = fixture.changes.size();
        fixture.scene.setSampleCount(0);
        assertEquals(afterFirst, fixture.changes.size(), "off asked for twice announced twice");
    }

    @Test
    void everyBuiltInCountIsAccepted() {
        Fixture fixture = fixture();
        for (int count : AntiAliasing.SUPPORTED_SAMPLE_COUNTS) {
            fixture.scene.setSampleCount(count);
            assertEquals(count, fixture.scene.sampleCount());
        }
    }

    /**
     * A count with no meaning to a driver is rejected here, where the caller hears about it, rather
     * than reaching the driver, which picks a supported count of its own and says nothing.
     */
    @Test
    void aCountThatIsNotOneOfTheBuiltInOnesIsRefused() {
        Fixture fixture = fixture();
        for (int refused : new int[] {1, 3, 6, 12, 32, -1}) {
            assertThrows(IllegalArgumentException.class, () -> fixture.scene.setSampleCount(refused),
                    refused + " is not a sample count a driver can be handed");
        }
        assertEquals(RenderScene.DEFAULT_SAMPLE_COUNT, fixture.scene.sampleCount(),
                "a refused count still changed the scene");
        assertEquals(0, fixture.changes.size(), "a refused count announced something");
    }
}
