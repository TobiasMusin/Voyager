package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.hub.RenderMesh;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderScene.Change;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.hub.SceneSession;

/**
 * Selecting more than one part, moving a group, and opening a group out.
 *
 * <p>All three are state a viewer owns rather than state the file stores, so the tests check the two
 * things that matter about that kind of state: that it is announced exactly as often as it changes,
 * and that it can always be taken back to leave the file's placement untouched.</p>
 */
class RenderSceneSelectionTest {

    private static final Path FIXTURE = Path.of("src/main/resources/9.5/CoffeeMaker.jt");

    private record Fixture(RenderScene scene, List<Change> changes) {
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

    /** The parts drawing at or under {@code node}. */
    private static void collectDrawers(RenderSceneNode node, List<RenderSceneNode> out) {
        if (node.mesh() != null) {
            out.add(node);
        }
        for (RenderSceneNode child : node.children()) {
            collectDrawers(child, out);
        }
    }

    /** Where a part's geometry sits on average, in scene units. */
    private static float[] centre(RenderSceneNode node) {
        return centre(node.mesh(), node.modelTransform());
    }

    /** The same centre measured with a placement held back from an earlier moment. */
    private static float[] centre(RenderSceneNode node, Matrix4x4f placement) {
        return centre(node.mesh(), placement);
    }

    private static float[] centre(RenderMesh mesh, Matrix4x4f model) {
        float[] m = model.storage();
        float x = 0.0f, y = 0.0f, z = 0.0f;
        int count = 0;
        for (int i = 0; i + 2 < mesh.positions().length; i += 3) {
            float px = mesh.positions()[i], py = mesh.positions()[i + 1], pz = mesh.positions()[i + 2];
            x += m[0] * px + m[4] * py + m[8] * pz + m[12];
            y += m[1] * px + m[5] * py + m[9] * pz + m[13];
            z += m[2] * px + m[6] * py + m[10] * pz + m[14];
            count++;
        }
        return new float[] { x / count, y / count, z / count };
    }

    private static float distance(float[] a, float[] b) {
        float dx = a[0] - b[0], dy = a[1] - b[1], dz = a[2] - b[2];
        return (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** The translation column of the matrix a node draws with. */
    private static float[] offset(RenderSceneNode node) {
        float[] model = node.modelTransform().storage();
        return new float[] { model[12], model[13], model[14] };
    }

    @Test
    void aSecondPickWithTheModifierKeepsTheFirst() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        List<RenderSceneNode> parts = geometryOf(scene);
        RenderSceneNode first = parts.get(0);
        RenderSceneNode second = parts.get(1);

        scene.select(first);
        scene.addToSelection(second);

        assertEquals(2, scene.selectionSize());
        assertTrue(scene.isSelected(first), "the modifier is what keeps the first part selected");
        assertTrue(scene.isSelected(second));
        assertSame(second, scene.selectedNode(), "the last thing picked is the anchor");
        assertTrue(first.selected() && second.selected(),
                "the draw list highlights a node, so both flags have to be set");

        scene.addToSelection(second);
        assertEquals(2, scene.selectionSize(), "picking the same part twice must not double it");
    }

    @Test
    void aPlainClickDropsTheRestOfTheSelection() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        List<RenderSceneNode> parts = geometryOf(scene);

        scene.select(parts.get(0));
        scene.addToSelection(parts.get(1));
        scene.addToSelection(parts.get(2));
        fixture.changes.clear();

        scene.select(parts.get(3));

        assertEquals(1, scene.selectionSize());
        assertSame(parts.get(3), scene.selectedNode());
        assertFalse(scene.isSelected(parts.get(0)));
        assertFalse(parts.get(0).selected(), "a dropped part must stop being highlighted");
        assertEquals(1, fixture.changes.size(), "one click is one change, however many parts it drops");
        assertEquals(Change.Kind.SELECTION, fixture.changes.get(0).kind());
    }

    @Test
    void togglingAPartOffMovesTheAnchorToWhatIsLeft() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        List<RenderSceneNode> parts = geometryOf(scene);

        scene.setSelection(List.of(parts.get(0), parts.get(1)));
        scene.toggleSelection(parts.get(1));

        assertEquals(1, scene.selectionSize());
        assertSame(parts.get(0), scene.selectedNode(),
                "a details panel describes the anchor, so it cannot be a part that was just dropped");
        assertFalse(parts.get(1).selected());

        scene.toggleSelection(parts.get(0));
        assertTrue(scene.selection().isEmpty());
        assertNull(scene.selectedNode());
    }

    /**
     * What a picked assembly lights up. The assembly has no mesh, so a highlight tied to the picked node
     * alone would light up nothing, and the user reads the click as ignored.
     */
    @Test
    void aSelectedGroupHighlightsThePartsDrawingUnderIt() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        RenderSceneNode group = null;
        List<RenderSceneNode> parts = new ArrayList<>();
        for (RenderSceneNode node : scene.nodes()) {
            if (node.mesh() != null) {
                continue;
            }
            parts.clear();
            collectDrawers(node, parts);
            if (parts.size() > 1) {
                group = node;
                break;
            }
        }
        assertTrue(group != null, "the fixture has no assembly drawing more than one part");

        scene.select(group);

        assertTrue(scene.isSelected(group));
        assertEquals(parts.size(), scene.highlightedNodes().size(),
                "the highlight is not the subtree the gesture would move");
        for (RenderSceneNode part : parts) {
            assertTrue(scene.isHighlighted(part), "a part under the selected group is not highlighted");
            assertFalse(scene.isSelected(part), "highlighting a part is not the same as selecting it");
        }

        scene.clearSelection();
        assertTrue(scene.highlightedNodes().isEmpty(), "the highlight outlived the selection");
        assertFalse(scene.isHighlighted(parts.get(0)));
    }

    @Test
    void replacingTheSelectionAnnouncesOnce() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        List<RenderSceneNode> parts = geometryOf(scene);

        scene.setSelection(List.of(parts.get(0), parts.get(1), parts.get(2)));

        assertEquals(3, scene.selectionSize());
        assertEquals(1, fixture.changes.size(), "a host restoring a saved group is one change");
        assertSame(parts.get(2), scene.selectedNode());

        scene.setSelection(List.of(parts.get(0), parts.get(1), parts.get(2)));
        assertEquals(1, fixture.changes.size(), "setting the selection to what it already is changes nothing");
    }

    @Test
    void movingTheSelectionCarriesEveryPartTheSameSceneDistance() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        List<RenderSceneNode> parts = geometryOf(scene);
        RenderSceneNode first = parts.get(0);
        RenderSceneNode second = parts.get(1);
        float[] firstBefore = offset(first);
        float[] secondBefore = offset(second);

        scene.setSelection(List.of(first, second));
        fixture.changes.clear(); // the selection itself was announced; here only the drag counts
        scene.moveSelected(12.0f, -7.0f, 3.5f);

        // A group drag means the parts follow the cursor: same direction, same distance, whatever
        // direction each part's own placement happens to point in.
        assertEquals(firstBefore[0] + 12.0f, offset(first)[0], 1e-3f);
        assertEquals(firstBefore[1] - 7.0f, offset(first)[1], 1e-3f);
        assertEquals(firstBefore[2] + 3.5f, offset(first)[2], 1e-3f);
        assertEquals(secondBefore[0] + 12.0f, offset(second)[0], 1e-3f);
        assertEquals(secondBefore[1] - 7.0f, offset(second)[1], 1e-3f);
        assertEquals(secondBefore[2] + 3.5f, offset(second)[2], 1e-3f);

        assertEquals(1, fixture.changes.size(), "one drag is one change, not one per part");
        assertEquals(Change.Kind.TRANSFORM, fixture.changes.get(0).kind());
    }

    @Test
    void aMoveStacksAndNeverTouchesWhatTheFileSaid() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        RenderSceneNode node = geometryOf(scene).get(0);
        Matrix4x4f filePlacement = node.fileDisplayTransform();

        scene.select(node);
        scene.moveSelected(5.0f, 0.0f, 0.0f);
        scene.moveSelected(0.0f, 4.0f, 0.0f);

        assertEquals(filePlacement, node.fileDisplayTransform(),
                "a move is an edit on top of the file, never a rewrite of it");
        assertEquals(1, scene.editCount(), "two moves of one part are one edit");
        float[] moved = offset(node);
        float[] placed = offsetOf(filePlacement);
        assertEquals(placed[0] + 5.0f, moved[0], 1e-3f);
        assertEquals(placed[1] + 4.0f, moved[1], 1e-3f);
    }

    private static float[] offsetOf(Matrix4x4f matrix) {
        float[] storage = matrix.storage();
        return new float[] { storage[12], storage[13], storage[14] };
    }

    @Test
    void resettingTheSelectionUndoesEveryMoveInTheSelection() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        List<RenderSceneNode> parts = geometryOf(scene);
        RenderSceneNode first = parts.get(0);
        RenderSceneNode second = parts.get(1);
        Matrix4x4f firstPlacement = first.fileDisplayTransform();
        Matrix4x4f secondPlacement = second.fileDisplayTransform();

        scene.setSelection(List.of(first, second));
        scene.moveSelected(9.0f, 2.0f, -4.0f);
        assertEquals(2, scene.editCount());

        scene.resetSelected();

        assertEquals(0, scene.editCount(), "reset covers the whole selection, not just the anchor");
        assertEquals(firstPlacement, first.modelTransform());
        assertEquals(secondPlacement, second.modelTransform());
    }

    @Test
    void equalSpacingAddsTheSameGapAndKeepsAlignedRowsTogether() throws IOException {
        try (var block = JtFile.open(Path.of("src/main/resources/example_block_jt10.3.jt"))) {
            var scene = RenderScene.fromSessions(List.of(SceneSession.of(block), SceneSession.of(block),
                    SceneSession.of(block), SceneSession.of(block)));
            var parts = geometryOf(scene);
            assertEquals(4, parts.size());
            scene.moveBy(List.of(parts.get(1)), 10, 0, 0);
            scene.moveBy(List.of(parts.get(2)), 100, 30, 0);
            scene.moveBy(List.of(parts.get(3)), 100, 0, 0);
            var before = parts.stream().map(RenderSceneNode::modelTransform).toList();
            scene.setSelection(List.of(parts.get(2), parts.get(0), parts.get(3), parts.get(1)));
            scene.explodeSelected();
            float[][] delta = new float[4][3];
            for (int i = 0; i < parts.size(); i++) {
                for (int d = 0; d < 3; d++) {
                    delta[i][d] = parts.get(i).modelTransform().storage()[12 + d] - before.get(i).storage()[12 + d];
                }
                assertEquals(0, delta[i][2], 0.001f);
            }
            float gap = delta[1][0] - delta[0][0];
            assertTrue(gap > 0);
            assertEquals(gap, delta[2][0] - delta[1][0], 0.001f);
            assertEquals(gap, delta[2][1] - delta[3][1], 0.001f);
            assertEquals(delta[2][0], delta[3][0], 0.001f);
            assertEquals(delta[0][1], delta[1][1], 0.001f);
            scene.setSpreads(List.of(new RenderScene.Spread(scene.selection(), 1, RenderScene.Axis.X,
                    RenderScene.SpreadMode.PROPORTIONAL)));
            float[] x = new float[3];
            for (int i = 0; i < x.length; i++) {
                x[i] = parts.get(i).modelTransform().storage()[12] - before.get(i).storage()[12];
            }
            assertEquals(9 * (x[1] - x[0]), x[2] - x[1], 0.001f);
        }
    }

    @Test
    void anExplosionOpensThePartsOutAndGivesThemBack() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        List<RenderSceneNode> parts = geometryOf(scene);
        RenderSceneNode first = parts.get(0);
        RenderSceneNode second = parts.get(1);
        List<Matrix4x4f> placements = parts.stream().map(RenderSceneNode::modelTransform).toList();

        scene.setSelection(List.of(first, second));
        float apart = distance(centre(first), centre(second));
        scene.explodeSelected();

        assertTrue(scene.explosionFactor() > 0.0f);
        assertTrue(distance(centre(first), centre(second)) > apart,
                "an explosion that leaves two parts the same distance apart is not opening anything");
        assertTrue(scene.editCount() >= 1, "the spread has to be an edit so a fit and an export see it");

        scene.setExplosionFactor(0.0f);

        assertEquals(0.0f, scene.explosionFactor());
        assertEquals(0, scene.editCount(), "closing the explosion must leave no edits behind");
        for (int i = 0; i < parts.size(); i++) {
            assertEquals(placements.get(i), parts.get(i).modelTransform(),
                    "the parts must land back exactly where the file put them");
        }
    }

    @Test
    void anExplosionOnARealAssemblyMovesThePartsFarEnoughToSee() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        List<RenderSceneNode> parts = geometryOf(scene);
        scene.setSelection(parts);

        float[][] before = parts.stream().map(RenderSceneSelectionTest::centre).toArray(float[][]::new);
        float span = 0.0f;
        for (int a = 0; a < parts.size(); a++) {
            for (int b = a + 1; b < parts.size(); b++) {
                span = Math.max(span, distance(before[a], before[b]));
            }
        }

        scene.explodeSelected();

        float[] travel = new float[parts.size()];
        for (int i = 0; i < parts.size(); i++) {
            travel[i] = distance(before[i], centre(parts.get(i)));
        }
        Arrays.sort(travel);
        float typical = travel[travel.length / 2];

        assertTrue(typical >= 0.05f * span,
                "a spread that moves a typical part by " + typical + " on an assembly " + span
                        + " units across reads as doing nothing; the parts have to separate visibly");
    }

    @Test
    void draggingTheFactorBackAndForthDoesNotDrift() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        List<RenderSceneNode> parts = geometryOf(scene);
        scene.setSelection(parts);

        scene.setExplosionFactor(1.0f);
        List<Matrix4x4f> atOne = parts.stream().map(RenderSceneNode::modelTransform).toList();

        scene.setExplosionFactor(0.4f);
        scene.setExplosionFactor(1.6f);
        scene.setExplosionFactor(1.0f);

        for (int i = 0; i < parts.size(); i++) {
            assertEquals(atOne.get(i), parts.get(i).modelTransform(),
                    "the spread is measured from the file's placement, so returning to a factor "
                            + "must land where that factor put the part the first time");
        }
    }

    @Test
    void aSpreadCanBeOpenedOnElementsTheHostNamedRatherThanOnTheSelection() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        List<RenderSceneNode> parts = geometryOf(scene);
        RenderSceneNode first = parts.get(0);
        List<Matrix4x4f> placements = parts.stream().map(RenderSceneNode::modelTransform).toList();
        scene.select(first);

        scene.setExplosionFactor(1.0f, parts);

        assertEquals(parts, scene.explosionTargets(),
                "the spread belongs to the elements it was opened on, not to whatever is selected");
        assertEquals(1.0f, scene.explosionFactor());
        for (int i = 0; i < parts.size(); i++) {
            assertTrue(distance(centre(parts.get(i)), centre(parts.get(i), placements.get(i))) > 1e-4f,
                    "every element of the named group moves, not only the selected one");
        }
    }

    @Test
    void overlappingSpreadsCanBeEditedAndRemovedIndependently() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        List<RenderSceneNode> parts = geometryOf(scene);
        RenderSceneNode first = parts.get(0);
        RenderSceneNode second = parts.get(1);
        RenderSceneNode third = parts.get(2);
        List<Matrix4x4f> placements = parts.stream().map(RenderSceneNode::modelTransform).toList();

        scene.setExplosionFactor(1.0f, parts);
        assertTrue(distance(centre(first), centre(first, placements.get(0))) > 1e-4f,
                "the first spread has to move something for this test to mean anything");
        var opened = parts.stream().map(RenderSceneNode::modelTransform).toList();

        scene.setExplosionFactor(0.5f, List.of(first, second));

        assertEquals(List.of(first, second), scene.explosionTargets());
        assertEquals(0.5f, scene.explosionFactor());
        assertEquals(opened.get(2), third.modelTransform());
        var both = scene.spreads();
        assertEquals(2, both.size());
        assertFalse(opened.get(0).equals(first.modelTransform()));
        scene.setSpreads(List.of(both.getFirst()));
        assertEquals(opened, parts.stream().map(RenderSceneNode::modelTransform).toList());
        scene.setSpreads(both);
        scene.setSpreads(List.of(both.getLast()));
        assertEquals(placements.get(2), third.modelTransform());
        var onlySecond = first.modelTransform();
        scene.setSpreads(List.of());
        assertEquals(placements, parts.stream().map(RenderSceneNode::modelTransform).toList());
        scene.setExplosionFactor(0.5f, List.of(first, second));
        assertEquals(onlySecond, first.modelTransform());
    }

    @Test
    void closingANamedSpreadForgetsWhichElementsItWasOpenedOn() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        List<RenderSceneNode> parts = geometryOf(scene);
        List<Matrix4x4f> placements = parts.stream().map(RenderSceneNode::modelTransform).toList();

        scene.setExplosionFactor(1.0f, parts);
        assertFalse(scene.explosionTargets().isEmpty());

        scene.setExplosionFactor(0.0f, List.of());

        assertEquals(0.0f, scene.explosionFactor());
        assertTrue(scene.explosionTargets().isEmpty(), "a closed spread owns no elements");
        assertEquals(0, scene.editCount());
        for (int i = 0; i < parts.size(); i++) {
            assertEquals(placements.get(i), parts.get(i).modelTransform());
        }
    }

    /**
     * A group of one has nothing to measure a gap between, so the spread is measured on what is under
     * it. Most assemblies load as a single root, which is exactly that case: "explode the whole
     * assembly" has to open it, not move one root nowhere.
     */
    @Test
    void aSpreadOnASingleRootOpensWhatIsUnderIt() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        List<RenderSceneNode> parts = geometryOf(scene);
        List<Matrix4x4f> placements = parts.stream().map(RenderSceneNode::modelTransform).toList();
        RenderSceneNode root = scene.roots().get(0);

        scene.setExplosionFactor(1.0f, List.of(root));

        List<RenderSceneNode> targets = scene.explosionTargets();
        assertFalse(targets.isEmpty(), "a spread on a lone root must own the parts it opened");
        assertTrue(targets.size() > 1, "opening one root means opening the elements under it, got "
                + targets.size());
        assertTrue(scene.editCount() > 0, "the spread has to be an edit so a fit and an export see it");

        int moved = 0;
        for (RenderSceneNode part : parts) {
            if (!part.modelTransform().equals(placements.get(parts.indexOf(part)))) {
                moved++;
            }
        }
        assertTrue(moved > 1, "parts have to separate from each other, only " + moved + " moved");

        scene.setExplosionFactor(0.0f, targets);

        assertEquals(0, scene.editCount(), "closing what the root opened must leave no edits behind");
        for (int i = 0; i < parts.size(); i++) {
            assertEquals(placements.get(i), parts.get(i).modelTransform(),
                    "the parts must land back exactly where the file put them");
        }
    }

    @Test
    void aSingleSelectedAssemblyDoesNotSplitIntoItsChildren() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        RenderSceneNode root = scene.roots().get(0);
        scene.select(root);
        scene.explodeSelected();

        assertTrue(scene.explosionTargets().isEmpty());
        assertEquals(0, scene.editCount());
    }

    @Test
    void spreadingOneOccurrenceDoesNotMoveAnotherCopyOfTheSamePart() throws IOException {
        RenderScene scene = fixture().scene;
        var parts = geometryOf(scene);
        var copies = parts.stream().collect(java.util.stream.Collectors.groupingBy(RenderSceneNode::sourceNode))
                .values().stream().filter(group -> group.size() > 1).findFirst().orElseThrow();
        var selected = copies.getFirst();
        var untouched = copies.get(1);
        var other = parts.stream().filter(part -> !copies.contains(part)).findFirst().orElseThrow();
        var original = selected.modelTransform();
        var otherCopy = untouched.modelTransform();
        scene.setBranchVisible(selected, false);
        assertFalse(selected.visible());
        assertTrue(untouched.visible());
        scene.setBranchVisible(selected, true);
        assertTrue(selected.visible());
        scene.setSelection(List.of(selected, other));
        scene.explodeSelected();
        assertFalse(original.equals(selected.modelTransform()));
        assertEquals(otherCopy, untouched.modelTransform());
        scene.resetSelected();
        assertEquals(original, selected.modelTransform());
        assertEquals(otherCopy, untouched.modelTransform());
    }

    @Test
    void spreadMovesEntireBranchesOnceAndCanChangeAxis() throws IOException {
        RenderScene scene = fixture().scene;
        var groups = scene.nodes().stream().map(RenderSceneNode::children)
                .map(children -> children.stream().filter(n -> {
                    var meshes = new ArrayList<RenderSceneNode>();
                    collectDrawers(n, meshes);
                    return !meshes.isEmpty() && !n.hasGeometry();
                }).toList()).filter(children -> children.size() >= 3).findFirst().orElseThrow();
        var first = groups.get(0);
        var second = groups.get(1);
        var parts = new ArrayList<RenderSceneNode>();
        collectDrawers(first, parts);
        var before = parts.stream().map(RenderSceneNode::modelTransform).toList();
        var other = groups.get(2).modelTransform();
        scene.setSelection(List.of(parts.get(0), first, second));
        boolean moved = false;
        for (var axis : RenderScene.Axis.values()) {
            var start = first.modelTransform();
            scene.setSelectedSpread(1, axis);
            assertEquals(List.of(first, second), scene.explosionTargets());
            for (int d = 0; d < 3; d++) {
                float delta = first.modelTransform().storage()[12 + d] - start.storage()[12 + d];
                if (d != axis.ordinal()) {
                    assertEquals(0, delta, 0.001f);
                }
                moved |= Math.abs(delta) > 0.001f;
                for (int i = 0; i < parts.size(); i++) {
                    assertEquals(delta, parts.get(i).modelTransform().storage()[12 + d]
                            - before.get(i).storage()[12 + d], 0.001f);
                }
            }
            assertEquals(other, groups.get(2).modelTransform());
            scene.setExplosionFactor(0);
        }
        assertTrue(moved);
        scene.setSelectedSpread(1, RenderScene.Axis.X);
        scene.setSelectedSpread(1, RenderScene.Axis.Y);
        scene.setSelectedSpread(1, RenderScene.Axis.Z);
        var switched = parts.stream().map(RenderSceneNode::modelTransform).toList();
        scene.setSpreads(List.of());
        scene.setSelectedSpread(1, RenderScene.Axis.Z);
        assertEquals(switched, parts.stream().map(RenderSceneNode::modelTransform).toList());
        scene.setSpreads(List.of());
        assertEquals(before, parts.stream().map(RenderSceneNode::modelTransform).toList());

        assertEquals(0, scene.editCount());
    }

    /**
     * A part that already sits apart from its siblings keeps travelling along its own line when the
     * group is widened to its parent, rather than along the line the parent's centre happens to give.
     */
    @Test
    void aSpreadOnASingleRootKeepsEachElementTravellingAwayFromTheOthers() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        List<RenderSceneNode> parts = geometryOf(scene);
        RenderSceneNode first = parts.get(0);
        RenderSceneNode second = parts.get(1);
        List<Matrix4x4f> placements = parts.stream().map(RenderSceneNode::modelTransform).toList();
        float apartBefore = distance(centre(first), centre(second));

        scene.setExplosionFactor(1.0f, List.of(scene.roots().get(0)));

        assertTrue(distance(centre(first), centre(second)) > apartBefore,
                "opening a lone root separates the parts under it, not just moves them together");
        for (RenderSceneNode part : parts) {
            Matrix4x4f file = placements.get(parts.indexOf(part));
            assertTrue(distance(centre(part), centre(part, file)) > 1e-4f,
                    "every part under the root travels away from the middle of the assembly");
        }
    }

    /**
     * "Explode the selection and its children" opens the subtree instead of moving it as one block: the
     * elements that travel are the descendants, each measured against the others.
     */
    @Test
    void explodingTheSelectionWithItsChildrenSpreadsTheDescendantsApart() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        List<RenderSceneNode> parts = geometryOf(scene);
        List<Matrix4x4f> placements = parts.stream().map(RenderSceneNode::modelTransform).toList();
        RenderSceneNode root = scene.roots().get(0);
        float apartBefore = distance(centre(parts.get(0)), centre(parts.get(1)));

        scene.select(root);
        scene.explodeSelectedWithChildren();

        assertEquals(explosionTargetsOfSubtree(root), scene.explosionTargets(),
                "the spread owns every element under the selection, not the selection alone");
        assertTrue(distance(centre(parts.get(0)), centre(parts.get(1))) > apartBefore,
                "the descendants separate from each other");

        scene.setExplosionFactor(0.0f);

        assertEquals(0, scene.editCount(), "closing the spread gives every descendant its own pose back");
        for (int i = 0; i < parts.size(); i++) {
            assertEquals(placements.get(i), parts.get(i).modelTransform());
        }
    }

    /** Every element under {@code node} that draws something, in tree order. */
    private static List<RenderSceneNode> explosionTargetsOfSubtree(RenderSceneNode node) {
        List<RenderSceneNode> targets = new ArrayList<>();
        List<RenderSceneNode> pending = new ArrayList<>();
        pending.add(node);
        for (int i = 0; i < pending.size(); i++) {
            RenderSceneNode current = pending.get(i);
            if (current.hasGeometry()) {
                targets.add(current);
            }
            pending.addAll(current.children());
        }
        return targets;
    }

    @Test
    void discardingAllEditsClearsTheExplosionState() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        List<RenderSceneNode> parts = geometryOf(scene);
        scene.setSelection(List.of(parts.get(0), parts.get(1)));
        scene.setExplosionFactor(1.0f);

        scene.discardAllEdits();

        assertEquals(0.0f, scene.explosionFactor(),
                "the spread was written into edits that are gone, so the scene must not remember it");
        assertEquals(0, scene.editCount());
        scene.setExplosionFactor(0.5f);
        assertTrue(scene.editCount() > 0, "a fresh explosion after a discard still works");
        scene.setExplosionFactor(0.0f);
        assertEquals(0, scene.editCount(), "and it still gives the parts back cleanly");
    }

    @Test
    void hidingTheSelectionHidesEveryPartOfIt() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        List<RenderSceneNode> parts = geometryOf(scene);
        scene.setSelection(List.of(parts.get(0), parts.get(1), parts.get(2)));

        scene.setSelectedVisibility(false);

        assertFalse(parts.get(0).visible());
        assertFalse(parts.get(1).visible());
        assertFalse(parts.get(2).visible());
        scene.setSelectedVisibility(true);
        assertTrue(parts.get(0).visible() && parts.get(1).visible() && parts.get(2).visible());
    }

    @Test
    void togglingTheSelectionSwitchesEveryPartOfIt() throws IOException {
        // The band picks six parts, the key is pressed once, and all six have to go: answering with
        // only the anchor leaves five lit and reads as a control that does not work.
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene();
        List<RenderSceneNode> parts = geometryOf(scene);
        scene.setSelection(List.of(parts.get(0), parts.get(1), parts.get(2)));

        scene.toggleSelectedVisibility();

        assertFalse(parts.get(0).visible());
        assertFalse(parts.get(1).visible());
        assertFalse(parts.get(2).visible());
        scene.toggleSelectedVisibility();
        assertTrue(parts.get(0).visible() && parts.get(1).visible() && parts.get(2).visible());
    }

    @Test
    void aMixedSelectionMovesWithTheAnchor() throws IOException {
        // One part is already out of the way, so the anchor decides the direction and the whole
        // selection still moves together: the press closes the gap instead of leaving one part lit,
        // and the press after that shows everything again.
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene();
        List<RenderSceneNode> parts = geometryOf(scene);
        parts.get(1).setVisible(false);
        scene.setSelection(List.of(parts.get(0), parts.get(1), parts.get(2)));

        scene.toggleSelectedVisibility();

        assertFalse(parts.get(0).visible());
        assertFalse(parts.get(1).visible());
        assertFalse(parts.get(2).visible());
        scene.toggleSelectedVisibility();
        assertTrue(parts.get(0).visible() && parts.get(1).visible() && parts.get(2).visible());
    }

    /**
     * "Hide all others" is the gesture that makes a two-thousand-part assembly readable in one click.
     * The kept part has to stay drawable, which means every assembly above it has to stay switched on:
     * a draw list prunes a hidden subtree, so hiding an ancestor would answer the request with an
     * empty canvas.
     */
    @Test
    void isolatingOnePartHidesEveryOtherPartAndKeepsItsOwnAssembliesOn() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        List<RenderSceneNode> parts = geometryOf(scene);
        RenderSceneNode kept = parts.get(parts.size() / 2);

        scene.hideAllExcept(List.of(kept));

        assertTrue(kept.visible(), "the part asked for was hidden");
        for (RenderSceneNode walk = kept.parent(); walk != null; walk = walk.parent()) {
            assertTrue(walk.visible(), "an assembly above the kept part was hidden, which would prune it");
        }
        for (RenderSceneNode part : parts) {
            if (part != kept) {
                assertFalse(part.visible(), "a part that was not asked for stayed visible: " + part.name());
            }
        }
        assertEquals(List.of(kept), scene.visibleGeometryNodes(),
                "the draw list still holds something other than the isolated part");
    }

    /**
     * A multi-selection is isolated as a group, which is what a person who picked three brackets and
     * asked to see them expects.
     */
    @Test
    void isolatingASelectionKeepsEveryPartOfIt() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        List<RenderSceneNode> parts = geometryOf(scene);
        List<RenderSceneNode> kept = List.of(parts.get(0), parts.get(3), parts.get(6));

        scene.hideAllExcept(kept);

        assertEquals(kept, scene.visibleGeometryNodes());
    }

    /**
     * A menu item is only useful when it never leaves the user guessing. With nothing selected, "hide
     * all others" has no subject, and the honest answer is an empty scene rather than a silent no-op
     * that looks like a broken button.
     */
    @Test
    void isolatingAnEmptySelectionHidesEveryPart() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;

        scene.hideAllExcept(List.of());

        assertEquals(List.of(), scene.visibleGeometryNodes());
        scene.hideAllExcept((Collection<RenderSceneNode>) null);
        assertEquals(List.of(), scene.visibleGeometryNodes());
    }

    /**
     * Isolating reveals what was asked for and switches off the rest; it is not "show everything then
     * hide the rest". A part somebody had already switched off has to stay off, or the gesture quietly
     * undoes their work.
     */
    @Test
    void isolatingAPartLeavesPartsThatWereAlreadyHiddenHidden() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        List<RenderSceneNode> parts = geometryOf(scene);
        RenderSceneNode hiddenFirst = parts.get(parts.size() - 1);
        hiddenFirst.setVisible(false);

        scene.hideAllExcept(List.of(parts.get(0)));

        assertFalse(hiddenFirst.visible(), "isolating another part brought a hidden part back");
        assertTrue(parts.get(0).visible());

        int editsAfterIsolating = scene.editCount();
        scene.hideAllExcept(List.of(parts.get(0)));
        assertEquals(editsAfterIsolating, scene.editCount(),
                "isolating twice wrote edits for parts that were already hidden");
    }

    /**
     * The tree and the canvas both listen rather than poll, so an isolation that announced nothing
     * would leave the tree's checkboxes ticked while the picture went blank.
     */
    @Test
    void isolatingAnnouncesAVisibilityChangeForEveryPartItSwitchedOff() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        List<RenderSceneNode> parts = geometryOf(scene);

        scene.hideAllExcept(List.of(parts.get(0)));

        List<RenderSceneNode> announced = fixture.changes.stream()
                .filter(change -> change.kind() == Change.Kind.VISIBILITY)
                .map(Change::node)
                .toList();
        assertFalse(announced.isEmpty(), "hiding the rest of the scene announced nothing");
        assertTrue(announced.stream().noneMatch(parts.get(0)::equals),
                "the kept part was reported as a visibility change");
    }
}
