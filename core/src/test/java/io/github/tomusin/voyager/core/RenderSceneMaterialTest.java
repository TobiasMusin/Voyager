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
 * Repainting parts without touching the file.
 *
 * <p>A colour is scene state, not a file edit, so the tests here check the two properties that follow
 * from that: an override never leaks where it was not asked for, and dropping edits leaves the colour
 * alone.</p>
 */
class RenderSceneMaterialTest {

    private static final Path FIXTURE = Path.of("src/main/resources/9.5/CoffeeMaker.jt");

    private static final NodeMaterial RED = new NodeMaterial(0.9f, 0.1f, 0.1f, 1.0f);
    private static final NodeMaterial GLASS = new NodeMaterial(0.2f, 0.6f, 0.9f, 0.35f);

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
        assertEquals(0, fixture.scene().materialOverrideCount());
        for (RenderSceneNode node : geometryOf(fixture.scene())) {
            assertSame(node.material(), fixture.scene().materialFor(node),
                    "an untouched node does not report the colour the file gave it");
        }
    }

    @Test
    void anOverrideReplacesWhatTheFileSaid() throws IOException {
        Fixture fixture = fixture();
        RenderSceneNode node = geometryOf(fixture.scene()).get(0);

        fixture.scene().setMaterial(node, RED);

        assertEquals(RED, fixture.scene().materialFor(node), "the override did not reach the accessor");
        assertEquals(1, fixture.scene().materialOverrideCount());
        assertEquals(1, fixture.of(Change.Kind.MATERIAL).size(), "the repaint was announced more than once");
        assertEquals(node, fixture.of(Change.Kind.MATERIAL).get(0).node(),
                "the change does not name the node that changed");
    }

    /**
     * A file that colours each child individually must not be wiped by a host that recolours the
     * assembly, so a colour stays where it was put.
     */
    @Test
    void aColourDoesNotTravelDownToTheChildren() throws IOException {
        Fixture fixture = fixture();
        RenderSceneNode parent = fixture.scene().nodes().stream()
                .filter(node -> node.children().size() > 1)
                .findFirst()
                .orElseThrow(() -> new AssertionError("no node with more than one child"));

        fixture.scene().setMaterial(parent, RED);

        for (RenderSceneNode child : parent.children()) {
            assertSame(child.material(), fixture.scene().materialFor(child),
                    "repainting the parent repainted a child nobody asked for");
        }
        assertEquals(1, fixture.scene().materialOverrideCount());
    }

    @Test
    void clearingLetsTheFilesColourBackIn() throws IOException {
        Fixture fixture = fixture();
        RenderSceneNode node = geometryOf(fixture.scene()).get(0);

        fixture.scene().setMaterial(node, RED);
        fixture.scene().clearMaterial(node);

        assertSame(node.material(), fixture.scene().materialFor(node), "the colour stayed overridden");
        assertEquals(0, fixture.scene().materialOverrideCount());
        assertEquals(2, fixture.of(Change.Kind.MATERIAL).size(), "the set and the clear were not each announced");
    }

    /** A host offers "reset colour" on any row, so resetting an untouched row must be silent. */
    @Test
    void clearingAnUntouchedNodeAnnouncesNothing() throws IOException {
        Fixture fixture = fixture();
        fixture.scene().clearMaterial(geometryOf(fixture.scene()).get(0));
        assertTrue(fixture.changes().isEmpty(), "an untouched node announced a change");
    }

    @Test
    void settingTheSameColourAgainAnnouncesNothing() throws IOException {
        Fixture fixture = fixture();
        RenderSceneNode node = geometryOf(fixture.scene()).get(0);

        fixture.scene().setMaterial(node, RED);
        fixture.scene().setMaterial(node, new NodeMaterial(0.9f, 0.1f, 0.1f, 1.0f));

        assertEquals(1, fixture.of(Change.Kind.MATERIAL).size(), "an unchanged colour was announced again");
    }

    @Test
    void aGroupIsRepaintedByOneCallAndOneAnnouncement() throws IOException {
        Fixture fixture = fixture();
        List<RenderSceneNode> parts = geometryOf(fixture.scene()).subList(0, 3);

        fixture.scene().setMaterial(parts, GLASS);

        for (RenderSceneNode node : parts) {
            assertEquals(GLASS, fixture.scene().materialFor(node), "a node in the group kept its old colour");
        }
        assertEquals(3, fixture.scene().materialOverrideCount());
        assertEquals(1, fixture.of(Change.Kind.MATERIAL).size(), "a group repaint announced one change per node");
    }

    /**
     * The scene keys its overrides by node identity, so a node from elsewhere would be stored and never
     * drawn - which reads as a broken colour picker rather than as a programming error.
     */
    @Test
    void aNodeFromAnotherSceneIsRefused() throws IOException {
        Fixture first = fixture();
        Fixture second = fixture();
        RenderSceneNode foreign = geometryOf(second.scene()).get(0);

        assertThrows(IllegalArgumentException.class, () -> first.scene().setMaterial(foreign, RED));
        assertEquals(0, first.scene().materialOverrideCount(), "the refused node was stored anyway");
    }

    /**
     * A colour is how a part looks, not where it sits. Dropping the parts' edits - and resetting the
     * selection - has to leave the picture's colours alone.
     */
    @Test
    void droppingEditsKeepsTheColours() throws IOException {
        Fixture fixture = fixture();
        List<RenderSceneNode> parts = geometryOf(fixture.scene()).subList(0, 2);

        fixture.scene().setMaterial(parts, RED);
        fixture.scene().select(parts.get(0));
        fixture.scene().nudgeSelected(10.0f, 0.0f, 0.0f);
        assertTrue(fixture.scene().editCount() > 0, "the nudge wrote no edit");

        fixture.scene().discardAllEdits();

        assertEquals(0, fixture.scene().editCount(), "the edits survived");
        assertEquals(2, fixture.scene().materialOverrideCount(), "dropping the edits dropped the colours");
        for (RenderSceneNode node : parts) {
            assertEquals(RED, fixture.scene().materialFor(node), "a colour was lost with the edits");
        }
    }

    /** A see-through override has to reach the alpha the renderer sorts its draw order by. */
    @Test
    void anOverrideCarriesItsOpacity() throws IOException {
        Fixture fixture = fixture();
        RenderSceneNode node = geometryOf(fixture.scene()).stream()
                .filter(part -> !part.material().isTransparent())
                .findFirst()
                .orElseThrow(() -> new AssertionError("every part in the fixture is already see-through"));

        fixture.scene().setMaterial(node, GLASS);

        assertTrue(fixture.scene().materialFor(node).isTransparent(), "the override's alpha was lost");
    }

    /** The override map is replaced, never handed out, so a caller cannot edit scene state behind a getter. */
    @Test
    void theSceneKeepsItsOwnCopyOfTheColours() throws IOException {
        Fixture fixture = fixture();
        List<RenderSceneNode> parts = geometryOf(fixture.scene()).subList(0, 2);
        List<RenderSceneNode> requested = new ArrayList<>(parts);

        fixture.scene().setMaterial(requested, RED);
        requested.clear();

        assertEquals(2, fixture.scene().materialOverrideCount(), "the scene kept the caller's list");
    }
}
