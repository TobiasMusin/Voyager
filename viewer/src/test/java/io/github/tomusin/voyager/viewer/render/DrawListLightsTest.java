package io.github.tomusin.voyager.viewer.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import org.joml.Matrix4f;
import org.joml.Vector3f;

import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.Light;
import io.github.tomusin.voyager.core.LightKind;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.SceneSession;

/**
 * Which of a scene's lights a frame actually evaluates.
 *
 * <p>The rule the host is told — any number registered, at most N contributing, chosen by distance —
 * is decided here, in plain Java, so it can be checked without a driver. What matters is that the
 * directional lights never get dropped, that the cap is honoured exactly, and that the same scene
 * twice in a row picks the same lights rather than flickering.</p>
 */
class DrawListLightsTest {

    private static final Path FIXTURE = Path.of("..", "core", "src", "main", "resources", "9.5",
            "CoffeeMaker.jt").toAbsolutePath().normalize();

    @BeforeAll
    static void fixtureIsShippedWithTheCoreArtifact() {
        assertTrue(Files.isRegularFile(FIXTURE), "missing " + FIXTURE);
    }

    private static Light pointAt(float x, float y, float z) {
        return Light.point(x, y, z, 1.0f, 1.0f, 1.0f, 0.0f);
    }

    @Test
    void noCapMeansNoRegisteredLightContributes() {
        List<Light> registered = List.of(
                Light.directional(0.0f, 1.0f, 0.0f, 1.0f, 1.0f, 1.0f),
                pointAt(0.0f, 0.0f, 0.0f));
        assertTrue(DrawList.chooseLights(registered, 0, 0.0f, 0.0f, 0.0f).isEmpty(),
                "a cap of zero is the built-in look, not the first light");
    }

    @Test
    void aSceneWithFewerLightsThanTheCapKeepsThemAllInRegistrationOrder() {
        Light key = Light.directional(0.0f, 1.0f, 0.0f, 1.0f, 1.0f, 1.0f);
        Light lamp = pointAt(5.0f, 5.0f, 5.0f);
        assertEquals(List.of(key, lamp), DrawList.chooseLights(List.of(key, lamp), 8, 0.0f, 0.0f, 0.0f));
    }

    @Test
    void theNearestLocalLightsWinTheSlotsLeftByTheDirectionalOnes() {
        Light key = Light.directional(0.0f, 1.0f, 0.0f, 1.0f, 1.0f, 1.0f);
        Light fill = Light.directional(0.0f, -1.0f, 0.0f, 0.4f, 0.4f, 0.4f);
        Light near = pointAt(1.0f, 0.0f, 0.0f);
        Light middle = pointAt(10.0f, 0.0f, 0.0f);
        Light far = pointAt(1000.0f, 0.0f, 0.0f);

        List<Light> chosen = DrawList.chooseLights(List.of(far, middle, key, far, near, fill), 4,
                0.0f, 0.0f, 0.0f);

        assertEquals(4, chosen.size(), "the cap is a cap");
        assertEquals(List.of(key, fill), chosen.subList(0, 2),
                "directional lights have no position, so they are never the ones dropped");
        assertEquals(List.of(near, middle), chosen.subList(2, 4),
                "the remaining slots go to the lamps nearest what is being drawn");
    }

    @Test
    void movingTheCameraChangesWhichLampsAreNearAndSoWhichContribute() {
        Light nearOrigin = pointAt(0.0f, 0.0f, 0.0f);
        Light nearFarSide = pointAt(1000.0f, 0.0f, 0.0f);

        assertEquals(List.of(nearOrigin),
                DrawList.chooseLights(List.of(nearFarSide, nearOrigin), 1, 0.0f, 0.0f, 0.0f));
        assertEquals(List.of(nearFarSide),
                DrawList.chooseLights(List.of(nearFarSide, nearOrigin), 1, 1000.0f, 0.0f, 0.0f),
                "zoomed in on the far end, the lamp at the origin is no longer what lights the picture");
    }

    @Test
    void equallyDistantLampsAreChosenByRegistrationOrderSoAFrameIsStable() {
        Light first = pointAt(0.0f, 5.0f, 0.0f);
        Light second = pointAt(0.0f, -5.0f, 0.0f);
        List<Light> registered = List.of(first, second);

        List<Light> once = DrawList.chooseLights(registered, 1, 0.0f, 0.0f, 0.0f);
        List<Light> twice = DrawList.chooseLights(registered, 1, 0.0f, 0.0f, 0.0f);
        assertEquals(once, twice);
        assertEquals(List.of(first), once, "a tie goes to whoever was registered first");
    }

    @Test
    void aLampAtANonFinitePositionIsNeverUploaded() {
        Light broken = Light.point(Float.NaN, 0.0f, 0.0f, 1.0f, 1.0f, 1.0f, 10.0f);
        Light usable = pointAt(500.0f, 0.0f, 0.0f);

        assertEquals(List.of(usable), DrawList.chooseLights(List.of(broken, usable), 1, 0.0f, 0.0f, 0.0f));
        assertTrue(DrawList.chooseLights(List.of(broken), 1, 0.0f, 0.0f, 0.0f).isEmpty(),
                "a lamp whose position cannot be measured is left out rather than uploaded as NaN");
    }

    @Test
    void moreRegisteredLightsThanTheCapStillDrawsWithoutComplaint() {
        List<Light> lamps = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            lamps.add(pointAt(i, 0.0f, 0.0f));
        }
        List<Light> chosen = DrawList.chooseLights(lamps, RenderScene.DEFAULT_MAX_LIGHTS, 0.0f, 0.0f, 0.0f);
        assertEquals(RenderScene.DEFAULT_MAX_LIGHTS, chosen.size());
        assertEquals(pointAt(0.0f, 0.0f, 0.0f), chosen.get(0));
        assertEquals(pointAt(7.0f, 0.0f, 0.0f), chosen.get(7));
    }

    @Test
    void aDrawListWithoutALightsArgumentIsTheBuiltInLook() {
        DrawList bare = new DrawList(List.of(), 0.0f, 0.0f, 0.0f, 1.0f);
        assertTrue(bare.lights().isEmpty());
        assertEquals(RenderScene.DEFAULT_GLOBAL_AMBIENT, bare.globalAmbient(), 1e-6f,
                "a draw list built without saying anything about the ambient must leave the file's "
                        + "ambient exactly as authored");
    }

    @Test
    void aSceneCarriesItsGlobalAmbientOntoTheDrawList() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            assertEquals(RenderScene.DEFAULT_GLOBAL_AMBIENT, DrawList.from(scene).globalAmbient(), 1e-6f);

            scene.setGlobalAmbient(0.2f);
            assertEquals(0.2f, DrawList.from(scene).globalAmbient(), 1e-6f,
                    "the renderer reads the ambient off the draw list, so a host's request has to "
                            + "travel through here to reach the shader");
        }
    }

    @Test
    void aGlobalAmbientThatCannotBeDrawnFallsBackToLeavingTheFileAlone() {
        DrawList broken = new DrawList(List.of(), 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 1.0f, 1.0f, List.of(),
                Float.NaN);
        assertEquals(RenderScene.DEFAULT_GLOBAL_AMBIENT, broken.globalAmbient(), 1e-6f,
                "a NaN ambient would black out every part, which is worse than ignoring the request");
    }

    @Test
    void aHeadMountedDirectionIsTurnedFromTheCameraFrameIntoWorldSpace() {
        // The direction a head-mounted light is given is stated in the camera's own frame, so turning
        // it into world space has to be exactly invertible by the view matrix: however the camera is
        // pointed, mapping the answer back into camera space must give the direction the host asked
        // for. That is what keeps the lamp riding with the eye instead of sliding around it.
        Matrix4f view = new Matrix4f().rotateY((float) Math.toRadians(37.0f))
                .rotateX((float) Math.toRadians(-64.0f));
        Light head = Light.headMountedDirectional(0.0f, 0.0f, 1.0f, 1.0f, 1.0f, 1.0f);
        Vector3f world = Renderer.headMountedDirection(head, view, new Vector3f());

        Vector3f backIntoCameraSpace = new Vector3f(world).mulDirection(view);
        assertEquals(0.0f, backIntoCameraSpace.x(), 1e-5f);
        assertEquals(0.0f, backIntoCameraSpace.y(), 1e-5f);
        assertEquals(1.0f, backIntoCameraSpace.z(), 1e-5f);

        assertTrue(Math.abs(world.z() - 1.0f) > 0.2f,
                "a turned lamp has to land somewhere else in the world, which is the whole point");
        assertEquals(1.0f, world.length(), 1e-5f,
                "a light direction stays a unit vector, or the brightness changes with the camera");

        // The flag is what the renderer keys off when deciding whether to turn a light at all, so a
        // world-fixed lamp has to be distinguishable from a head-mounted one with the same direction.
        Light worldFixed = Light.directional(0.0f, 0.0f, 1.0f, 1.0f, 1.0f, 1.0f);
        assertTrue(head.headMounted());
        assertFalse(worldFixed.headMounted());
    }

    @Test
    void aSceneCarriesItsLightsOntoTheDrawListTrimmedToTheCap() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));

            assertTrue(DrawList.from(scene).lights().isEmpty(),
                    "a scene that defines no lights must draw the way it always did");

            Light key = Light.directional(0.0f, 1.0f, 0.0f, 1.0f, 1.0f, 1.0f);
            List<Light> lamps = new ArrayList<>();
            lamps.add(key);
            for (int i = 1; i <= 20; i++) {
                lamps.add(pointAt(i * 10.0f, 0.0f, 0.0f));
            }
            scene.setLights(lamps);
            scene.setMaxLights(3);

            List<Light> chosen = DrawList.from(scene).lights();
            assertEquals(3, chosen.size());
            assertSame(key, chosen.get(0));
            assertEquals(LightKind.DIRECTIONAL, chosen.get(0).kind());
        }
    }
}
