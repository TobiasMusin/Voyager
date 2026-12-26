package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.SceneSession;

/**
 * A preset is a name for a rig, so the names have to mean what a host would expect: the built-in look
 * stays the built-in look, and the one-light rig is a real light the renderer can see.
 */
class LightingPresetsTest {
    private static RenderScene scene() {
        SnapshotBuilder builder = new SnapshotBuilder();
        builder.addNode(1, NodeKind.ASSEMBLY, "root", "GROUP_NODE_ELEMENT", "g1", null, null);
        builder.setRoots(new int[] { 1 });
        return RenderScene.fromSession(SceneSession.of(
                builder.build(Path.of("synthetic-presets.jt"), null, JtReadOptions.defaults())));
    }

    @Test
    void theStudioPresetIsTheBuiltInLook() {
        RenderScene scene = scene();
        scene.setLights(LightingPresets.studio());
        assertTrue(scene.lights().isEmpty(), "the built-in look is the absence of lights");
    }

    @Test
    void theNeutralPresetIsOneKeyLightOverALowAmbientFloor() {
        List<Light> rig = LightingPresets.neutral();
        assertEquals(1, rig.size());
        Light key = rig.getFirst();
        assertEquals(LightKind.DIRECTIONAL, key.kind());
        assertEquals(1.0f, key.red(), 1e-6f);
        assertEquals(1.0f, key.green(), 1e-6f);
        assertEquals(1.0f, key.blue(), 1e-6f);
        assertFalse(key.headMounted(), "a neutral key light belongs to the world, not the camera");

        RenderScene scene = scene();
        scene.setLights(rig);
        scene.setGlobalAmbient(LightingPresets.neutralAmbient());
        assertEquals(1, scene.lights().size());
        assertEquals(0.2f, scene.globalAmbient(), 1e-6f);
    }

    @Test
    void theKeyLightPointsUpAtASourceAboveTheScene() {
        Light key = LightingPresets.neutral().getFirst();
        float length = (float) Math.sqrt(key.directionX() * key.directionX()
                + key.directionY() * key.directionY() + key.directionZ() * key.directionZ());
        assertEquals(1.0f, length, 1e-4f, "the direction is a unit vector, as the shader expects");
        assertTrue(key.directionY() > 0.5f, "the direction points towards the source, so a key from above points up");
    }
}
