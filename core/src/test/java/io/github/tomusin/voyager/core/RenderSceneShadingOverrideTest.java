package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderScene.Change;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.hub.SceneSession;

/**
 * Saying how parts reflect light, without touching the file.
 *
 * <p>A workspace that owns a material library ships a specular colour and a shininess exponent alongside
 * the diffuse colour. Voyager reads the diffuse colour out of the JT file and invents the rest, which
 * is why the same assembly looks glossier here than it does in the viewer it came from. These tests
 * hold the two properties that make such an override usable: it reaches the accessor a renderer asks,
 * and it never drags a colour along with it.</p>
 */
class RenderSceneShadingOverrideTest {

    private static final Path FIXTURE = Path.of("src/main/resources/9.5/CoffeeMaker.jt");

    /** A soft, wide highlight: the response a Gouraud-shaded product library carries. */
    private static final NodeShading GOURAUD =
            new NodeShading(0.2f, 0.2f, 0.2f, 0.1f, 0.1f, 0.1f, 0.0f, 0.0f, 0.0f, 15.0f);
    private static final NodeShading GLOSSY =
            new NodeShading(0.05f, 0.05f, 0.05f, 0.9f, 0.9f, 0.9f, 0.0f, 0.0f, 0.0f, 128.0f);
    private static final NodeMaterial RED = new NodeMaterial(0.9f, 0.1f, 0.1f, 1.0f);

    private record Fixture(RenderScene scene, List<Change> changes) {

        /** The changes of one kind the scene announced so far. */
        List<Change> of(Change.Kind kind) {
            return changes.stream().filter(change -> change.kind() == kind).toList();
        }
    }

    private static Fixture fixture() throws IOException {
        // The snapshot outlives the scene: the scene reads geometry through it on every access.
        JtSnapshot snapshot = JtFile.open(FIXTURE);
        RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
        List<Change> changes = new ArrayList<>();
        scene.addListener(changes::add);
        return new Fixture(scene, changes);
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

    @Test
    void aSceneStartsWithNothingOverridden() throws IOException {
        Fixture fixture = fixture();
        assertEquals(0, fixture.scene().shadingOverrideCount());
        for (RenderSceneNode node : geometryOf(fixture.scene())) {
            assertSame(node.shading(), fixture.scene().shadingFor(node),
                    "an untouched node does not report the shading the file gave it");
        }
    }

    @Test
    void anOverrideReplacesWhatTheFileSaid() throws IOException {
        Fixture fixture = fixture();
        RenderSceneNode node = geometryOf(fixture.scene()).get(0);

        fixture.scene().setShading(node, GOURAUD);

        assertEquals(GOURAUD, fixture.scene().shadingFor(node), "the override did not reach the accessor");
        assertEquals(1, fixture.scene().shadingOverrideCount());
        assertEquals(1, fixture.of(Change.Kind.SHADING).size(), "the new shading was announced more than once");
        assertEquals(node, fixture.of(Change.Kind.SHADING).get(0).node(),
                "the change does not name the node that changed");
        assertEquals(0, fixture.of(Change.Kind.MATERIAL).size(), "a shading change announced a colour change");
    }

    /**
     * The whole point of the override: the exponent and specular colour a library states have to survive
     * into the numbers a shader is handed, or the picture is still Voyager's guess.
     */
    @Test
    void theOverrideReachesTheNumbersUploadedToTheShader() throws IOException {
        Fixture fixture = fixture();
        RenderSceneNode node = geometryOf(fixture.scene()).get(0);

        fixture.scene().setShading(node, GLOSSY);

        float[] uploaded = fixture.scene().shadingFor(node).toFloatArray();
        assertEquals(128.0f, uploaded[9], 0.0f, "the exponent did not survive the override");
        assertEquals(0.9f, uploaded[3], 0.0f, "the specular red did not survive the override");
    }

    /**
     * Repainting a part says nothing about how glossy it is, and vice versa, so one override must never
     * disturb the other. That is why they are two maps rather than one record.
     */
    @Test
    void aShadingOverrideLeavesTheColourAloneAndBackwards() throws IOException {
        Fixture fixture = fixture();
        RenderSceneNode node = geometryOf(fixture.scene()).get(0);
        NodeMaterial authored = fixture.scene().materialFor(node);

        fixture.scene().setShading(node, GOURAUD);
        assertEquals(authored, fixture.scene().materialFor(node), "a shading change recoloured the part");

        fixture.scene().setMaterial(node, RED);
        assertEquals(GOURAUD, fixture.scene().shadingFor(node), "repainting the part dropped its shading");
    }

    /** A colour stays where it was put, and so does a reflection - a library answering for a child must
     * not be overwritten by a host answering for its assembly. */
    @Test
    void aShadingDoesNotTravelDownToTheChildren() throws IOException {
        Fixture fixture = fixture();
        RenderSceneNode parent = fixture.scene().nodes().stream()
                .filter(node -> node.children().size() > 1)
                .findFirst()
                .orElseThrow(() -> new AssertionError("no node with more than one child"));

        fixture.scene().setShading(parent, GOURAUD);

        for (RenderSceneNode child : parent.children()) {
            assertSame(child.shading(), fixture.scene().shadingFor(child),
                    "answering for the parent answered for a child nobody asked for");
        }
        assertEquals(1, fixture.scene().shadingOverrideCount());
    }

    @Test
    void clearingLetsTheFilesShadingBackIn() throws IOException {
        Fixture fixture = fixture();
        RenderSceneNode node = geometryOf(fixture.scene()).get(0);

        fixture.scene().setShading(node, GOURAUD);
        fixture.scene().clearShading(node);

        assertSame(node.shading(), fixture.scene().shadingFor(node), "the shading stayed overridden");
        assertEquals(0, fixture.scene().shadingOverrideCount());
        assertEquals(2, fixture.of(Change.Kind.SHADING).size(), "the set and the clear were not each announced");
    }

    /** A host offers "reset material" on any row, so resetting an untouched row must be silent. */
    @Test
    void clearingAnUntouchedNodeAnnouncesNothing() throws IOException {
        Fixture fixture = fixture();
        fixture.scene().clearShading(geometryOf(fixture.scene()).get(0));
        assertTrue(fixture.changes().isEmpty(), "an untouched node announced a change");
    }

    @Test
    void settingTheSameShadingAgainAnnouncesNothing() throws IOException {
        Fixture fixture = fixture();
        RenderSceneNode node = geometryOf(fixture.scene()).get(0);

        fixture.scene().setShading(node, GOURAUD);
        fixture.scene().setShading(node, new NodeShading(0.2f, 0.2f, 0.2f, 0.1f, 0.1f, 0.1f,
                0.0f, 0.0f, 0.0f, 15.0f));

        assertEquals(1, fixture.of(Change.Kind.SHADING).size(), "an unchanged shading was announced again");
    }

    @Test
    void aGroupIsAnsweredForByOneCallAndOneAnnouncement() throws IOException {
        Fixture fixture = fixture();
        List<RenderSceneNode> parts = geometryOf(fixture.scene()).subList(0, 3);

        fixture.scene().setShading(parts, GOURAUD);

        for (RenderSceneNode node : parts) {
            assertEquals(GOURAUD, fixture.scene().shadingFor(node), "a node in the group kept its old shading");
        }
        assertEquals(3, fixture.scene().shadingOverrideCount());
        assertEquals(1, fixture.of(Change.Kind.SHADING).size(), "a group answered for one change per node");
    }

    /** A library entry that states a colour and nothing else has no reflection to offer, so a host that
     * swaps libraries has to be able to drop all of them at once. */
    @Test
    void clearingEveryShadingAtOnceReturnsTheWholeSceneToItsFiles() throws IOException {
        Fixture fixture = fixture();
        List<RenderSceneNode> parts = geometryOf(fixture.scene()).subList(0, 4);

        fixture.scene().setShading(parts, GOURAUD);
        assertEquals(4, fixture.scene().shadingOverrideCount());
        fixture.scene().clearAllShadings();

        assertEquals(0, fixture.scene().shadingOverrideCount(), "an override survived the reset");
        for (RenderSceneNode node : parts) {
            assertSame(node.shading(), fixture.scene().shadingFor(node), "a part stayed overridden");
        }
    }

    @Test
    void aNodeFromAnotherSceneIsRefused() throws IOException {
        Fixture first = fixture();
        Fixture second = fixture();
        RenderSceneNode foreign = geometryOf(second.scene()).get(0);

        assertThrows(IllegalArgumentException.class, () -> first.scene().setShading(foreign, GOURAUD));
        assertEquals(0, first.scene().shadingOverrideCount(), "the refused node was stored anyway");
    }

    /**
     * How a part reflects is how it looks, not where it sits, so dropping the parts' edits has to leave
     * the materials alone - and must not drop the colours either.
     */
    @Test
    void droppingEditsKeepsTheMaterials() throws IOException {
        Fixture fixture = fixture();
        List<RenderSceneNode> parts = geometryOf(fixture.scene()).subList(0, 2);

        fixture.scene().setShading(parts, GOURAUD);
        fixture.scene().setMaterial(parts, RED);
        fixture.scene().select(parts.get(0));
        fixture.scene().nudgeSelected(10.0f, 0.0f, 0.0f);
        assertTrue(fixture.scene().editCount() > 0, "the nudge wrote no edit");

        fixture.scene().discardAllEdits();

        assertEquals(0, fixture.scene().editCount(), "the edits survived");
        assertEquals(2, fixture.scene().shadingOverrideCount(), "dropping the edits dropped the shading");
        assertEquals(2, fixture.scene().materialOverrideCount(), "dropping the edits dropped the colours");
        for (RenderSceneNode node : parts) {
            assertEquals(GOURAUD, fixture.scene().shadingFor(node), "a shading was lost with the edits");
        }
    }

    /**
     * Pinning a part to {@link NodeShading#DEFAULT} is not the same as letting the file answer: a host
     * that offers "matte" as a preset means the part to stay matte after a reset.
     */
    @Test
    void pinningANodeToTheDefaultIsNotClearingIt() throws IOException {
        Fixture fixture = fixture();
        RenderSceneNode node = geometryOf(fixture.scene()).stream()
                .filter(part -> !part.shading().equals(NodeShading.DEFAULT))
                .findFirst()
                .orElseThrow(() -> new AssertionError("every part in the fixture already uses the default"));

        fixture.scene().setShading(node, NodeShading.DEFAULT);

        assertEquals(1, fixture.scene().shadingOverrideCount(), "pinning a node to the default cleared it");
        assertEquals(NodeShading.DEFAULT, fixture.scene().shadingFor(node), "the pinned default was ignored");
    }

    /** The override map is replaced, never handed out, so a caller cannot edit scene state behind a getter. */
    @Test
    void theSceneKeepsItsOwnCopyOfTheShadings() throws IOException {
        Fixture fixture = fixture();
        List<RenderSceneNode> parts = geometryOf(fixture.scene()).subList(0, 2);
        List<RenderSceneNode> requested = new ArrayList<>(parts);

        fixture.scene().setShading(requested, GOURAUD);
        requested.clear();

        assertEquals(2, fixture.scene().shadingOverrideCount(), "the scene kept the caller's list");
    }
}
