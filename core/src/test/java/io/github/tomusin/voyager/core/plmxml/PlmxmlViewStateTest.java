package io.github.tomusin.voyager.core.plmxml;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.tomusin.voyager.core.Light;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.render.CameraPose;
import io.github.tomusin.voyager.core.render.Projection;

/**
 * The view state Voyager stores inside somebody else's file.
 *
 * <p>Two things have to hold at once: Voyager gets its own picture back, and
 * nothing that was already in the element is disturbed. The second is the one
 * that is easy to get wrong, so it is checked in every test that writes.
 */
class PlmxmlViewStateTest {

    private static PlmxmlElement instanceWith(String... userValues) {
        List<PlmxmlElement> values = new java.util.ArrayList<>();
        for (int i = 0; i < userValues.length; i += 2) {
            values.add(new PlmxmlElement("UserValue", List.of(
                    new PlmxmlAttribute("title", userValues[i]),
                    new PlmxmlAttribute("value", userValues[i + 1])), List.of()));
        }
        return new PlmxmlElement("ProductInstance",
                List.of(new PlmxmlAttribute("id", "inst_1")),
                List.of(new PlmxmlElement("UserData", List.of(), values)));
    }

    @Test
    void anElementWithoutViewStatesReadsAsEmpty() {
        PlmxmlViewState state = PlmxmlViewState.read(
                new PlmxmlElement("ProductInstance", List.of(), List.of()));
        assertTrue(state.isEmpty());
        assertEquals(List.of(), state.lights());
        assertNull(state.pose());
    }

    /** The host's two identifiers come back exactly as written, spaces and commas included. */
    @Test
    void hostIdentifiersAreOpaque() {
        PlmxmlElement element = instanceWith(
                PlmxmlViewState.HOST_ID, "abc def, ghi",
                PlmxmlViewState.PATH_ID, "Getriebe/Welle , 2");
        PlmxmlViewState state = PlmxmlViewState.read(element);
        assertEquals("abc def, ghi", state.hostId());
        assertEquals("Getriebe/Welle , 2", state.pathId());
    }

    /**
     * The file holds the opening angle in radians, Voyager thinks in degrees.
     * A round trip has to give the same degrees back, not a value converted twice.
     */
    @Test
    void theOpeningAngleIsRadiansInTheFileAndDegreesInside() {
        PlmxmlViewState written = new PlmxmlViewState(null, null,
                new CameraPose(1.0f, 2.0f, 3.0f, 250.0f, 25.0f, -35.0f),
                Projection.perspective(50.0f), List.of(), null, null);
        PlmxmlElement element = written.applyTo(
                new PlmxmlElement("ProductInstance", List.of(), List.of()));

        String camera = element.userValue(PlmxmlViewState.CAMERA).orElseThrow();
        // 50 Grad sind 0,87266 Bogenmaß; stünde hier 50, wäre die Umrechnung doppelt.
        assertTrue(camera.contains("fov=0.87266"), camera);

        PlmxmlViewState read = PlmxmlViewState.read(element);
        assertEquals(50.0f, ((Projection.Perspective) read.projection()).fovDegrees(), 1e-4f);
    }

    /** Both pose and projection survive, entry for entry. */
    @Test
    void poseAndProjectionRoundTrip() {
        PlmxmlViewState written = new PlmxmlViewState(null, null,
                new CameraPose(-4.5f, 6.25f, 0.125f, 1234.5f, 12.5f, -87.5f),
                Projection.perspective(37.5f), List.of(), null, null);
        PlmxmlViewState read = PlmxmlViewState.read(written.applyTo(
                new PlmxmlElement("ProductInstance", List.of(), List.of())));

        assertEquals(written.pose(), read.pose());
        assertEquals(written.projection(), read.projection());
    }

    /**
     * The roll is the third angle, and it only means something to a host that names a camera by an up
     * vector. It is written only when it is not zero, so a view the viewer drove - and every view saved
     * before the roll existed - comes out of the file exactly as it went in.
     */
    @Test
    void aRollRoundTripsButNoRollIsNeverWritten() {
        PlmxmlViewState rolled = new PlmxmlViewState(null, null,
                new CameraPose(0.0f, 0.0f, 0.0f, 100.0f, 25.0f, -35.0f, -1.1021f),
                null, List.of(), null, null);
        PlmxmlElement rolledElement = rolled.applyTo(
                new PlmxmlElement("ProductInstance", List.of(), List.of()));
        assertTrue(rolledElement.userValue(PlmxmlViewState.CAMERA).orElseThrow().contains("rotationZ=-1.1021"),
                rolledElement.userValue(PlmxmlViewState.CAMERA).orElseThrow());
        assertEquals(rolled.pose(), PlmxmlViewState.read(rolledElement).pose());

        PlmxmlElement plainElement = new PlmxmlViewState(null, null,
                new CameraPose(0.0f, 0.0f, 0.0f, 100.0f, 25.0f, -35.0f),
                null, List.of(), null, null)
                .applyTo(new PlmxmlElement("ProductInstance", List.of(), List.of()));
        String camera = plainElement.userValue(PlmxmlViewState.CAMERA).orElseThrow();
        assertFalse(camera.contains("rotationZ"), "a view with no roll wrote one anyway");
        assertEquals(0.0f, PlmxmlViewState.read(plainElement).pose().rotationZ());
    }

    /** An orthographic view is sized by the height it shows, not by an angle. */
    @Test
    void orthographicProjectionRoundTrips() {
        PlmxmlViewState written = new PlmxmlViewState(null, null,
                new CameraPose(0.0f, 0.0f, 0.0f, 100.0f, 0.0f, 0.0f),
                Projection.orthographic(412.5f), List.of(), null, null);
        PlmxmlViewState read = PlmxmlViewState.read(written.applyTo(
                new PlmxmlElement("ProductInstance", List.of(), List.of())));

        assertEquals(Projection.orthographic(412.5f), read.projection());
    }

    /**
     * The three lamp kinds, each with the fields it needs. A directional lamp
     * carries a direction and no position; a point lamp the other way round.
     *
     * <p>The direction is compared with a tolerance rather than exactly: the
     * file holds the normalised vector and {@link Light} normalises again on the
     * way back in, which moves the last digit by one.
     */
    @Test
    void everyLampKindRoundTrips() {
        List<Light> lights = List.of(
                Light.directional(-0.45f, 0.65f, 0.55f, 1.0f, 1.0f, 1.0f),
                Light.point(10.0f, -20.0f, 30.0f, 0.25f, 0.5f, 0.75f, 500.0f),
                Light.spot(1.0f, 2.0f, 3.0f, 0.0f, -1.0f, 0.0f, 1.0f, 0.0f, 0.0f,
                        250.0f, 20.0f, 45.0f));

        PlmxmlElement element = new PlmxmlViewState(null, null, null, null, lights, null, null)
                .applyTo(new PlmxmlElement("ProductInstance", List.of(), List.of()));
        List<Light> read = PlmxmlViewState.read(element).lights();

        assertEquals(lights.size(), read.size());
        for (int i = 0; i < lights.size(); i++) {
            assertSameLight(lights.get(i), read.get(i));
        }
    }

    /**
     * A lamp that rides with the camera is stored as a flag, not as a direction frozen at some
     * orientation, because the renderer turns it with the view every frame.
     */
    @Test
    void aHeadMountedLampRoundTripsAndAnOrdinaryOneStaysOrdinary() {
        List<Light> lights = List.of(
                Light.headMountedDirectional(-1.0f, -1.0f, 1.0f, 1.0f, 1.0f, 1.0f),
                Light.directional(-1.0f, -1.0f, 1.0f, 1.0f, 1.0f, 1.0f));

        PlmxmlElement element = new PlmxmlViewState(null, null, null, null, lights, null, null)
                .applyTo(new PlmxmlElement("ProductInstance", List.of(), List.of()));
        List<Light> read = PlmxmlViewState.read(element).lights();

        assertEquals(2, read.size());
        assertTrue(read.get(0).headMounted());
        assertFalse(read.get(1).headMounted(),
                "a lamp the file never marked must not start following the camera");
        assertEquals(read.get(0).directionX(), read.get(1).directionX(), 1e-6f,
                "the flag is the only difference between the two");
    }

    /**
     * A lamp's sheen colour is stored only when it differs from the colour the lamp already carries, so
     * a file written before the renderer separated diffuse from specular light keeps reading as it
     * always did.
     */
    @Test
    void aLampsWithASheenColourRoundTripsAndOneWithoutStaysUnwritten() {
        List<Light> lights = List.of(
                Light.directional(0.0f, 0.0f, 1.0f, 1.0f, 1.0f, 1.0f)
                        .withSpecularColour(0.5f, 0.25f, 0.125f),
                Light.directional(0.0f, 0.0f, 1.0f, 1.0f, 1.0f, 1.0f));

        PlmxmlElement written = new PlmxmlViewState(null, null, null, null, lights, null, null)
                .applyTo(new PlmxmlElement("ProductInstance", List.of(), List.of()));
        String lamps = written.userValue(PlmxmlViewState.LIGHTS).orElseThrow();
        assertTrue(lamps.contains("specColor"), "the lamp that brings a sheen has to state it");
        assertEquals(1, lamps.chars().filter(c -> c == '|').count(),
                "a lamp that sheens in its own colour writes no extra field");

        List<Light> read = PlmxmlViewState.read(written).lights();
        assertSameLight(lights.get(0), read.get(0));
        assertSameLight(lights.get(1), read.get(1));
    }

    private static void assertSameLight(Light expected, Light actual) {
        assertEquals(expected.kind(), actual.kind());
        assertEquals(expected.headMounted(), actual.headMounted(), "headMounted");
        assertEquals(expected.directionX(), actual.directionX(), 1e-6f, "directionX");
        assertEquals(expected.directionY(), actual.directionY(), 1e-6f, "directionY");
        assertEquals(expected.directionZ(), actual.directionZ(), 1e-6f, "directionZ");
        assertEquals(expected.positionX(), actual.positionX(), 1e-6f, "positionX");
        assertEquals(expected.positionY(), actual.positionY(), 1e-6f, "positionY");
        assertEquals(expected.positionZ(), actual.positionZ(), 1e-6f, "positionZ");
        assertEquals(expected.red(), actual.red(), 1e-6f, "red");
        assertEquals(expected.green(), actual.green(), 1e-6f, "green");
        assertEquals(expected.blue(), actual.blue(), 1e-6f, "blue");
        assertEquals(expected.specularRed(), actual.specularRed(), 1e-6f, "specularRed");
        assertEquals(expected.specularGreen(), actual.specularGreen(), 1e-6f, "specularGreen");
        assertEquals(expected.specularBlue(), actual.specularBlue(), 1e-6f, "specularBlue");
        assertEquals(expected.range(), actual.range(), 1e-6f, "range");
        assertEquals(expected.innerAngleDegrees(), actual.innerAngleDegrees(), 1e-6f, "innerAngle");
        assertEquals(expected.outerAngleDegrees(), actual.outerAngleDegrees(), 1e-6f, "outerAngle");
    }

    /**
     * A lamp with a zero direction contributes nothing rather than being
     * repaired into some plausible default, so the zero has to survive the file.
     */
    @Test
    void aZeroDirectionStaysZero() {
        List<Light> lights = List.of(new Light(io.github.tomusin.voyager.core.LightKind.DIRECTIONAL,
                0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 1.0f, 0.0f, 0.0f, 180.0f));
        PlmxmlElement element = new PlmxmlViewState(null, null, null, null, lights, null, null)
                .applyTo(new PlmxmlElement("ProductInstance", List.of(), List.of()));
        assertEquals(lights, PlmxmlViewState.read(element).lights());
    }

    /** The up direction is one of the scene's own names. */
    @Test
    void upAxisUsesTheScenesOwnName() {
        PlmxmlElement element = new PlmxmlViewState(null, null, null, null, List.of(),
                RenderScene.UpAxis.NEGATIVE_Y, null)
                .applyTo(new PlmxmlElement("ProductInstance", List.of(), List.of()));
        assertEquals("NEGATIVE_Y", element.userValue(PlmxmlViewState.UP_AXIS).orElseThrow());
        assertEquals(RenderScene.UpAxis.NEGATIVE_Y, PlmxmlViewState.read(element).upAxis());

        PlmxmlElement bad = instanceWith(PlmxmlViewState.UP_AXIS, "obenherum");
        assertThrows(PlmxmlParseException.class, () -> PlmxmlViewState.read(bad));
    }

    /** An unknown display style name is carried through untouched. */
    @Test
    void theDisplayStyleIsJustAName() {
        PlmxmlElement element = new PlmxmlViewState(null, null, null, null, List.of(), null,
                "Rohbau")
                .applyTo(new PlmxmlElement("ProductInstance", List.of(), List.of()));
        assertEquals("Rohbau", element.userValue(PlmxmlViewState.DISPLAY_STYLE).orElseThrow());
        assertEquals("Rohbau", PlmxmlViewState.read(element).displayStyle());
    }

    /**
     * Writing Voyager's values must leave every value that was already there,
     * and the element's attributes, exactly as they were.
     */
    @Test
    void foreignValuesAreLeftAlone() {
        PlmxmlElement element = instanceWith("Name", "Getriebe", "Eigengewicht", "12,4 kg");
        PlmxmlViewState state = new PlmxmlViewState("host_1", null, null, null, List.of(),
                RenderScene.UpAxis.Z, null);

        PlmxmlElement written = state.applyTo(element);
        assertEquals("Getriebe", written.userValue("Name").orElseThrow());
        assertEquals("12,4 kg", written.userValue("Eigengewicht").orElseThrow());
        assertEquals("host_1", written.userValue(PlmxmlViewState.HOST_ID).orElseThrow());
        assertEquals("inst_1", written.attribute("id").orElseThrow());

        // Reading back gives both Voyager's values and the foreign ones.
        PlmxmlViewState read = PlmxmlViewState.read(written);
        assertEquals("host_1", read.hostId());
        assertEquals(RenderScene.UpAxis.Z, read.upAxis());
    }

    /**
     * An element with no {@code UserData} child gets one, and it goes first: the
     * schema wants metadata before the element's other content.
     */
    @Test
    void userDataIsInsertedAsTheFirstChild() {
        PlmxmlElement element = new PlmxmlElement("ProductInstance",
                List.of(new PlmxmlAttribute("id", "inst_1")),
                List.of(new PlmxmlElement("InstanceGraph", List.of(), List.of())));

        PlmxmlElement written = new PlmxmlViewState("host_1", null, null, null, List.of(), null, null)
                .applyTo(element);
        assertEquals("UserData", written.children().get(0).name());
        assertEquals("InstanceGraph", written.children().get(1).name());
    }

    /** Setting a value that is already there replaces it in place, once. */
    @Test
    void aValueIsReplacedNotDuplicated() {
        PlmxmlElement element = instanceWith(PlmxmlViewState.HOST_ID, "alt");
        PlmxmlElement written = new PlmxmlViewState("neu", null, null, null, List.of(), null, null)
                .applyTo(element);
        assertEquals("neu", written.userValue(PlmxmlViewState.HOST_ID).orElseThrow());
        assertEquals(1, written.userValues().size());
    }

    /**
     * A file that somehow holds two values for one title collapses to one, so a
     * later write cannot leave a stale copy behind.
     */
    @Test
    void duplicateTitlesCollapseToTheOneBeingWritten() {
        PlmxmlElement element = instanceWith(PlmxmlViewState.HOST_ID, "eins",
                PlmxmlViewState.HOST_ID, "zwei");
        PlmxmlElement written = new PlmxmlViewState("drei", null, null, null, List.of(), null, null)
                .applyTo(element);
        assertEquals(1, written.userValues().size());
        assertEquals("drei", written.userValue(PlmxmlViewState.HOST_ID).orElseThrow());
    }

    /** Removing Voyager's own value leaves everything else in the element. */
    @Test
    void removingAValueKeepsTheRest() {
        PlmxmlElement element = instanceWith("Name", "Getriebe", PlmxmlViewState.HOST_ID, "host_1");
        PlmxmlElement written = element.withoutUserValue(PlmxmlViewState.HOST_ID);
        assertEquals("Getriebe", written.userValue("Name").orElseThrow());
        assertTrue(written.userValue(PlmxmlViewState.HOST_ID).isEmpty());
    }

    /** A camera string that is missing its equals sign is reported, not guessed. */
    @Test
    void aMalformedCameraIsReported() {
        PlmxmlElement element = instanceWith(PlmxmlViewState.CAMERA, "pivotX 1; distance 5");
        PlmxmlParseException problem = assertThrows(PlmxmlParseException.class,
                () -> PlmxmlViewState.read(element));
        assertTrue(problem.getMessage().contains("="), problem.getMessage());
    }

    /** An unknown lamp kind is reported rather than turned into a default lamp. */
    @Test
    void anUnknownLampKindIsReported() {
        PlmxmlElement element = instanceWith(PlmxmlViewState.LIGHTS, "kind=Flchenlicht");
        assertThrows(PlmxmlParseException.class, () -> PlmxmlViewState.read(element));
    }

    /** A camera written without a projection still gives the pose back. */
    @Test
    void aPoseWithoutAProjectionIsStillAPose() {
        PlmxmlElement element = new PlmxmlViewState(null, null,
                new CameraPose(0.0f, 0.0f, 0.0f, 10.0f, 5.0f, -5.0f), null, List.of(), null, null)
                .applyTo(new PlmxmlElement("ProductInstance", List.of(), List.of()));
        PlmxmlViewState read = PlmxmlViewState.read(element);
        assertEquals(new CameraPose(0.0f, 0.0f, 0.0f, 10.0f, 5.0f, -5.0f), read.pose());
        assertNull(read.projection());
    }

    /** A distance that cannot be used is replaced by a usable one rather than rejected. */
    @Test
    void anUnusableDistanceFallsBackToSomethingUsable() {
        PlmxmlElement element = instanceWith(PlmxmlViewState.CAMERA, "pivotX=1;distance=0");
        PlmxmlViewState read = PlmxmlViewState.read(element);
        assertTrue(read.pose().distance() > 0.0f);
        assertEquals(1.0f, read.pose().pivotX());
    }

    /** The whole state, written and read through a real file. */
    @Test
    void theWholeStateSurvivesAFile(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("ansicht.plmxml");
        PlmxmlElement element = instanceWith("Name", "Getriebe");
        PlmxmlViewState state = new PlmxmlViewState("host_1", "Getriebe/Welle",
                new CameraPose(1.0f, 2.0f, 3.0f, 250.0f, 25.0f, -35.0f),
                Projection.perspective(50.0f),
                List.of(Light.directional(0.0f, 1.0f, 0.0f, 1.0f, 1.0f, 1.0f)),
                RenderScene.UpAxis.Z, "Ansicht");

        PlmxmlDocument document = new PlmxmlDocument(
                new PlmxmlElement("PLMXML", List.of(), List.of(element)), List.of());
        document.withRoot(root -> root.withChildren(
                        List.of(document.withViewState(root.children().get(0), state))))
                .save(file);

        PlmxmlDocument again = PlmxmlDocument.open(file);
        PlmxmlViewState read = again.viewState(again.instances().get(0));
        assertEquals("host_1", read.hostId());
        assertEquals("Getriebe/Welle", read.pathId());
        assertEquals(state.pose(), read.pose());
        assertEquals(state.projection(), read.projection());
        assertEquals(state.lights(), read.lights());
        assertEquals(RenderScene.UpAxis.Z, read.upAxis());
        assertEquals("Ansicht", read.displayStyle());
        assertEquals("Getriebe", again.instances().get(0).userValue("Name").orElseThrow());
    }
}
