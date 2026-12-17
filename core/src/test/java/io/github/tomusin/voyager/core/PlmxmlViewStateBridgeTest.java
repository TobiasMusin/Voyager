package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.core.plmxml.PlmxmlDocument;
import io.github.tomusin.voyager.core.plmxml.PlmxmlElement;
import io.github.tomusin.voyager.core.plmxml.PlmxmlViewState;
import io.github.tomusin.voyager.core.plmxml.PlmxmlViewStateBridge;
import io.github.tomusin.voyager.core.render.CameraPose;
import io.github.tomusin.voyager.core.render.Projection;

/**
 * The bridge between a stored view state and a live scene.
 *
 * <p>The interesting cases are the partial ones. A file written by an older build holds a camera and
 * nothing else, and applying it must not switch the lights off; a scene with several roots has no
 * single host id, so reading it must leave that field empty rather than pick a root and invent an
 * identity for the whole assembly.</p>
 *
 * <p>No renderer is involved: the camera half of the bridge is only reached when one is handed in,
 * which is exactly the state of a widget before its first frame.</p>
 */
class PlmxmlViewStateBridgeTest {

    private static JtSnapshot synthetic(int roots) {
        SnapshotBuilder builder = new SnapshotBuilder();
        int[] ids = new int[roots];
        for (int i = 0; i < roots; i++) {
            builder.addNode(i + 1, NodeKind.ASSEMBLY, "root" + (i + 1),
                    "GROUP_NODE_ELEMENT", "g" + (i + 1), null, null);
            ids[i] = i + 1;
        }
        builder.setRoots(ids);
        return builder.build(Path.of("synthetic-view-state.jt"), null, JtReadOptions.defaults());
    }

    private static RenderScene sceneWithRoots(int roots) {
        return RenderScene.fromSession(SceneSession.of(synthetic(roots)));
    }

    @Test
    void readingASceneWithNoRendererLeavesTheCameraOut() {
        RenderScene scene = sceneWithRoots(1);
        PlmxmlViewState state = PlmxmlViewStateBridge.read(scene, null);
        assertNull(state.pose());
        assertNull(state.projection());
        assertEquals(RenderScene.UpAxis.Y, state.upAxis());
        assertTrue(state.lights().isEmpty());
    }

    @Test
    void theIdsComeFromTheSingleRoot() {
        RenderScene scene = sceneWithRoots(1);
        RenderSceneNode root = scene.roots().get(0);
        scene.setHostId(root, "part-17");
        scene.setPathId(root, "assembly/part-17");

        PlmxmlViewState state = PlmxmlViewStateBridge.read(scene, null);
        assertEquals("part-17", state.hostId());
        assertEquals("assembly/part-17", state.pathId());
    }

    @Test
    void aSceneWithSeveralRootsHasNoSingleId() {
        RenderScene scene = sceneWithRoots(2);
        scene.setHostId(scene.roots().get(0), "first");

        PlmxmlViewState state = PlmxmlViewStateBridge.read(scene, null);
        assertNull(state.hostId());
        assertNull(state.pathId());
    }

    @Test
    void anEmptyStateChangesNothing() {
        RenderScene scene = sceneWithRoots(1);
        scene.setLights(List.of(Light.directional(0.0f, 1.0f, 0.0f, 1.0f, 1.0f, 1.0f)));
        scene.setUpAxis(RenderScene.UpAxis.NEGATIVE_Z);

        PlmxmlViewStateBridge.apply(scene, null, PlmxmlViewState.empty());

        assertEquals(1, scene.lights().size());
        assertEquals(RenderScene.UpAxis.NEGATIVE_Z, scene.upAxis());
        assertNull(scene.roots().get(0).hostId());
    }

    @Test
    void aCameraOnlyStateLeavesLightsAndOrientationAlone() {
        RenderScene scene = sceneWithRoots(1);
        scene.setLights(List.of(Light.point(1.0f, 2.0f, 3.0f, 1.0f, 0.0f, 0.0f, 250.0f)));
        scene.setUpAxis(RenderScene.UpAxis.Z);

        PlmxmlViewState cameraOnly = new PlmxmlViewState(null, null,
                new CameraPose(4.0f, 5.0f, 6.0f, 900.0f, 10.0f, 20.0f),
                Projection.orthographic(120.0f), List.of(), null, null);
        PlmxmlViewStateBridge.apply(scene, null, cameraOnly);

        assertEquals(1, scene.lights().size());
        assertEquals(RenderScene.UpAxis.Z, scene.upAxis());
    }

    @Test
    void lightsAndOrientationSurviveTheRoundTripThroughTheBridge() {
        RenderScene source = sceneWithRoots(1);
        source.setLights(List.of(
                Light.directional(0.0f, 0.0f, 1.0f, 1.0f, 1.0f, 1.0f),
                Light.spot(10.0f, 20.0f, 30.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.5f, 0.25f,
                        400.0f, 25.0f, 40.0f)));
        source.setUpAxis(RenderScene.UpAxis.NEGATIVE_Y);
        source.setHostId(source.roots().get(0), "host-9");

        PlmxmlViewState state = PlmxmlViewStateBridge.read(source, null);

        RenderScene target = sceneWithRoots(1);
        PlmxmlViewStateBridge.apply(target, null, state);

        assertEquals(source.lights(), target.lights());
        assertEquals(RenderScene.UpAxis.NEGATIVE_Y, target.upAxis());
        assertEquals("host-9", target.roots().get(0).hostId());
    }

    @Test
    void aWholeViewSurvivesTheTripThroughAFile(@TempDir Path dir) throws IOException {
        RenderScene source = sceneWithRoots(1);
        source.setUpAxis(RenderScene.UpAxis.NEGATIVE_Z);
        source.setLights(List.of(
                Light.directional(0.0f, 0.0f, 1.0f, 1.0f, 1.0f, 1.0f),
                Light.point(10.0f, 20.0f, 30.0f, 1.0f, 0.5f, 0.25f, 500.0f)));
        source.setHostId(source.roots().get(0), "host-4711");

        PlmxmlDocument dokument = new PlmxmlDocument(
                new PlmxmlElement("PLMXML", List.of(),
                        List.of(new PlmxmlElement("ProductInstance", List.of(), List.of()))),
                List.of());
        PlmxmlViewState gespeichert = PlmxmlViewStateBridge.read(source, null);
        dokument.withRoot(root -> root.withChildren(List.of(
                        dokument.withViewState(root.children().get(0), gespeichert))))
                .save(dir.resolve("ansicht.plmxml"));

        PlmxmlDocument wieder = PlmxmlDocument.open(dir.resolve("ansicht.plmxml"));

        RenderScene target = sceneWithRoots(1);
        PlmxmlViewStateBridge.apply(target, null, wieder.viewState(wieder.instances().get(0)));

        assertEquals(RenderScene.UpAxis.NEGATIVE_Z, target.upAxis());
        assertEquals("host-4711", target.roots().get(0).hostId());
        assertEquals(source.lights(), target.lights());
        assertEquals(LightKind.POINT, target.lights().get(1).kind());
    }
}
