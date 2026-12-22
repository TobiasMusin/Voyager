package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderScene.Change;
import io.github.tomusin.voyager.core.hub.SceneSession;

/**
 * The scene's lights: what they start at, what replacing them does to a listener, and what the cap
 * refuses to accept.
 *
 * <p>A scene with no lights must keep drawing the way it always did, so the starting state is part of
 * the contract rather than an implementation detail. The cap is checked rather than clamped because a
 * host asking for sixty-four evaluated lights is asking for something the shader cannot do, and a
 * silently reduced answer would be a bug the host never hears about.</p>
 */
class RenderSceneLightsTest {

    private static JtSnapshot synthetic() {
        SnapshotBuilder builder = new SnapshotBuilder();
        int root = builder.addNode(1, NodeKind.ASSEMBLY, "root", "GROUP_NODE_ELEMENT", "g1", null, null);
        builder.setRoots(new int[] { 1 });
        return builder.build(Path.of("synthetic-lights.jt"), null, JtReadOptions.defaults());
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
    void aSceneStartsWithNoLightsAndTheDefaultCap() {
        Fixture fixture = fixture();
        assertTrue(fixture.scene.lights().isEmpty(),
                "a scene that defines no lights must get the built-in look, not a black picture");
        assertEquals(RenderScene.DEFAULT_MAX_LIGHTS, fixture.scene.maxLights());
    }

    @Test
    void replacingTheLightsTellsTheListenersOnce() {
        Fixture fixture = fixture();
        fixture.scene.setLights(List.of(
                Light.directional(0.0f, 1.0f, 0.0f, 1.0f, 1.0f, 1.0f),
                Light.point(10.0f, 20.0f, 30.0f, 1.0f, 0.5f, 0.0f, 500.0f)));

        assertEquals(2, fixture.scene.lights().size());
        assertEquals(1, fixture.changes.size());
        assertEquals(Change.Kind.LIGHTS, fixture.changes.get(0).kind());
    }

    @Test
    void theSceneKeepsItsOwnCopyOfTheListItWasGiven() {
        Fixture fixture = fixture();
        List<Light> given = new ArrayList<>();
        given.add(Light.directional(0.0f, 1.0f, 0.0f, 1.0f, 1.0f, 1.0f));
        fixture.scene.setLights(given);
        given.add(Light.point(0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 1.0f, 1.0f));

        assertEquals(1, fixture.scene.lights().size(),
                "a host clearing its own list must not quietly change what is being drawn");
    }

    @Test
    void anEmptyListIsTheBuiltInLookAndIsStillAnnounced() {
        Fixture fixture = fixture();
        fixture.scene.setLights(List.of(Light.directional(0.0f, 1.0f, 0.0f, 1.0f, 1.0f, 1.0f)));
        fixture.changes.clear();
        fixture.scene.setLights(List.of());

        assertTrue(fixture.scene.lights().isEmpty());
        assertEquals(1, fixture.changes.size(), "switching back to the built-in look changes the picture");
    }

    @Test
    void aNullLightIsRefusedRatherThanDrawnAsNothing() {
        Fixture fixture = fixture();
        assertThrows(NullPointerException.class,
                () -> fixture.scene.setLights(List.of(Light.directional(0.0f, 1.0f, 0.0f, 1.0f, 1.0f, 1.0f), null)));
        assertThrows(NullPointerException.class, () -> fixture.scene.setLights(null));
    }

    @Test
    void theCapIsRefusedOutsideTheRangeTheShaderIsBuiltFor() {
        Fixture fixture = fixture();
        assertThrows(IllegalArgumentException.class, () -> fixture.scene.setMaxLights(-1));
        assertThrows(IllegalArgumentException.class,
                () -> fixture.scene.setMaxLights(RenderScene.MAX_EVALUATED_LIGHTS + 1));

        fixture.scene.setMaxLights(0);
        assertEquals(0, fixture.scene.maxLights(), "zero means no registered light contributes");
        fixture.scene.setMaxLights(RenderScene.MAX_EVALUATED_LIGHTS);
        assertEquals(RenderScene.MAX_EVALUATED_LIGHTS, fixture.scene.maxLights());
    }

    @Test
    void aCapThatDoesNotChangeThePictureIsNotAnnounced() {
        Fixture fixture = fixture();
        fixture.scene.setMaxLights(RenderScene.DEFAULT_MAX_LIGHTS);
        assertTrue(fixture.changes.isEmpty(),
                "setting the cap to what it already was changes nothing, so a listener should not redraw");
    }

    @Test
    void aSceneStartsLeavingTheFileSAmbientAlone() {
        assertEquals(RenderScene.DEFAULT_GLOBAL_AMBIENT, fixture().scene.globalAmbient(),
                "one means the ambient a file authored is the whole floor, which is the look every "
                        + "scene had before a host could ask for more");
    }

    @Test
    void raisingTheGlobalAmbientTellsTheListenersOnce() {
        Fixture fixture = fixture();
        fixture.scene.setGlobalAmbient(0.2f);

        assertEquals(0.2f, fixture.scene.globalAmbient(), 1e-6f);
        assertEquals(1, fixture.changes.size());
        assertEquals(Change.Kind.LIGHTS, fixture.changes.get(0).kind(),
                "the ambient floor is part of the lighting, so a host redrawing on lighting changes "
                        + "has to hear about this one too");
    }

    @Test
    void aGlobalAmbientThatDoesNotChangeThePictureIsNotAnnounced() {
        Fixture fixture = fixture();
        fixture.scene.setGlobalAmbient(RenderScene.DEFAULT_GLOBAL_AMBIENT);
        assertTrue(fixture.changes.isEmpty());
    }

    @Test
    void aGlobalAmbientThatCannotBeDrawnIsRefused() {
        Fixture fixture = fixture();
        assertThrows(IllegalArgumentException.class, () -> fixture.scene.setGlobalAmbient(-1.0f));
        assertThrows(IllegalArgumentException.class, () -> fixture.scene.setGlobalAmbient(Float.NaN));
        assertThrows(IllegalArgumentException.class,
                () -> fixture.scene.setGlobalAmbient(Float.POSITIVE_INFINITY));

        fixture.scene.setGlobalAmbient(0.0f);
        assertEquals(0.0f, fixture.scene.globalAmbient(),
                "zero is a legitimate request: it removes the authored floor entirely");
    }
}
