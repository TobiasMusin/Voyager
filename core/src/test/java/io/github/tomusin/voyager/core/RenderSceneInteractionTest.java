package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderScene.Axis;
import io.github.tomusin.voyager.core.hub.RenderScene.Change;
import io.github.tomusin.voyager.core.hub.RenderScene.InteractionMode;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.hub.SceneSession;

/**
 * The three interaction modes and the two things a gizmo drag has to get right: a drag reports an
 * absolute amount that can be taken back exactly, and a stretch only stretches along its own axis.
 *
 * <p>A drag is the one gesture a viewer repeats hundreds of times per session, so drift is not a
 * theoretical worry - a part dragged out and back has to land on the pose it started from, down to the
 * last bit, or the scene quietly accumulates edits it never meant to. Every test here therefore ends by
 * asking for nothing and checking that nothing is left behind.</p>
 */
class RenderSceneInteractionTest {

    private static final Path FIXTURE = Path.of("src/main/resources/9.5/CoffeeMaker.jt");

    private record Fixture(RenderScene scene, List<Change> changes) {
    }

    private static Fixture fixture() throws IOException {
        RenderScene scene = RenderScene.fromSession(SceneSession.of(JtFile.open(FIXTURE)));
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

    /** The translation column of the matrix a node draws with. */
    private static float[] offset(RenderSceneNode node) {
        float[] model = node.modelTransform().storage();
        return new float[] { model[12], model[13], model[14] };
    }

    private static float[] offsetOf(Matrix4x4f matrix) {
        float[] storage = matrix.storage();
        return new float[] { storage[12], storage[13], storage[14] };
    }

    @Test
    void aSceneStartsInSelectModeAndOnlyAnnouncesARealChange() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        assertEquals(InteractionMode.SELECT, scene.interactionMode(),
                "picking must be what a viewer does until the host says otherwise");

        fixture.changes.clear();
        scene.setInteractionMode(InteractionMode.TRANSLATE);
        assertEquals(1, fixture.changes.size());
        assertEquals(Change.Kind.INTERACTION_MODE, fixture.changes.get(0).kind());
        assertNull(fixture.changes.get(0).node(), "the mode covers the whole scene, not one node");

        scene.setInteractionMode(InteractionMode.TRANSLATE);
        assertEquals(1, fixture.changes.size(),
                "a host mirroring the mode in several widgets must not be sent a change it caused");
        assertSame(InteractionMode.TRANSLATE, scene.interactionMode());
    }

    @Test
    void aDragReportsAnAbsoluteAmountAndGivesThePoseBackExactly() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        RenderSceneNode node = geometryOf(scene).get(0);
        Matrix4x4f placement = node.modelTransform();
        float[] placed = offsetOf(placement);

        scene.select(node);
        assertTrue(scene.beginDrag());
        assertTrue(scene.isDragging());

        scene.translateSelectedTo(Axis.X, 12.0f);
        assertEquals(placed[0] + 12.0f, offset(node)[0], 1e-3f);

        // The second call states where the part sits now, it does not add to the first.
        scene.translateSelectedTo(Axis.X, 4.0f);
        assertEquals(placed[0] + 4.0f, offset(node)[0], 1e-3f);
        assertEquals(4.0f, scene.translateAmount(Axis.X));

        scene.translateSelectedTo(Axis.X, 0.0f);
        assertEquals(placement, node.modelTransform(),
                "a part dragged out and back has to land on the pose it started from");
        assertEquals(0, scene.editCount(), "a drag that ends where it began leaves no edit behind");
    }

    @Test
    void draggingOneHandleAfterAnotherCarriesThePartDiagonally() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        RenderSceneNode node = geometryOf(scene).get(0);
        float[] placed = offset(node);

        scene.select(node);
        scene.beginDrag();
        scene.translateSelectedTo(Axis.X, 9.0f);
        scene.translateSelectedTo(Axis.Z, -5.0f);

        assertEquals(placed[0] + 9.0f, offset(node)[0], 1e-3f,
                "moving along Z must not undo the move already made along X");
        assertEquals(placed[2] - 5.0f, offset(node)[2], 1e-3f);
        assertEquals(0.0f, offset(node)[1] - placed[1], 1e-3f, "nothing was asked for along Y");
    }

    @Test
    void aScaleStretchesOnlyAlongItsOwnAxis() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        RenderSceneNode node = geometryOf(scene).get(0);
        BoundingBox before = scene.boundsOf(List.of(node));
        assertTrue(before.sizeX() > 0.0f && before.sizeY() > 0.0f);

        scene.select(node);
        scene.beginDrag();
        scene.scaleSelectedTo(Axis.X, 2.0f);

        BoundingBox after = scene.boundsOf(List.of(node));
        assertEquals(2.0f * before.sizeX(), after.sizeX(), 1e-3f * before.sizeX());
        assertEquals(before.sizeY(), after.sizeY(), 1e-3f * before.sizeY(),
                "a scale gizmo handle along X grows the part along X and leaves it as thick across it");
        assertEquals(before.sizeZ(), after.sizeZ(), 1e-3f * before.sizeZ());

        // Anchored on the middle: the part grows outwards rather than sliding along the axis.
        assertEquals(before.centerX(), after.centerX(), 1e-3f * before.sizeX());

        scene.scaleSelectedTo(Axis.X, 1.0f);
        assertEquals(0, scene.editCount(), "returning to 100% must leave no edit behind");
        assertEquals(before.sizeX(), scene.boundsOf(List.of(node)).sizeX(), 1e-4f);
    }

    @Test
    void aScaleDraggedOutAndBackDoesNotDrift() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        RenderSceneNode node = geometryOf(scene).get(0);
        Matrix4x4f placement = node.modelTransform();

        scene.select(node);
        scene.beginDrag();
        for (float factor : new float[] { 1.07f, 1.31f, 0.62f, 2.44f, 1.0f }) {
            scene.scaleSelectedTo(Axis.Y, factor);
        }

        assertEquals(placement, node.modelTransform(),
                "writing every amount from the remembered pose, not composing tiny steps, is what "
                        + "lets a handle be wiggled without walking the part away from itself");
        assertEquals(1.0f, scene.scaleFactor(Axis.Y));
    }

    @Test
    void aSelectionHoldingAPartAndItsOwnAssemblyStretchesItOnce() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        RenderSceneNode part = geometryOf(scene).get(0);
        RenderSceneNode assembly = part.parent();
        assertTrue(assembly != null && !assembly.hasGeometry(),
                "this test needs a part hanging under an assembly node");

        scene.setSelection(List.of(assembly, part));
        float before = scene.boundsOf(List.of(part)).sizeX();

        scene.beginDrag();
        scene.scaleSelectedTo(Axis.X, 2.0f);

        // Writing the stretch on the assembly already carries the part, so writing it on both would
        // leave the part at four times its width.
        assertEquals(2.0f * before, scene.boundsOf(List.of(part)).sizeX(), 1e-3f * before);
    }

    @Test
    void aStepperAccumulatesWhereADragStatesAnAmount() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        RenderSceneNode node = geometryOf(scene).get(0);
        float[] placed = offset(node);

        scene.select(node);
        scene.translateSelectedAlong(Axis.X, 3.0f);
        scene.translateSelectedAlong(Axis.X, 3.0f);
        assertEquals(placed[0] + 6.0f, offset(node)[0], 1e-3f,
                "a nudge button is asked for the same step again, so it has to stack");

        scene.resetSelected();
        assertEquals(0, scene.editCount());

        float width = scene.selectionBounds().sizeZ();
        scene.scaleSelectedBy(Axis.Z, 1.5f);
        scene.scaleSelectedBy(Axis.Z, 1.5f);
        assertEquals(2.25f * width, scene.selectionBounds().sizeZ(), 1e-3f * width,
                "two presses of the same stepper grow the part by both factors");
    }

    @Test
    void resettingTheSelectionClosesTheDragItWasMeasuredFrom() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        RenderSceneNode node = geometryOf(scene).get(0);
        Matrix4x4f placement = node.modelTransform();
        float[] placed = offsetOf(placement);

        scene.select(node);
        scene.beginDrag();
        scene.translateSelectedTo(Axis.X, 20.0f);
        scene.resetSelected();

        assertFalse(scene.isDragging(), "reset cleared the poses the drag was measured from");
        assertEquals(placement, node.modelTransform());

        // A host that keeps sending the drag's last amount after a reset must not resurrect the old
        // baseline; the part moves from where it stands now instead.
        scene.beginDrag();
        scene.translateSelectedTo(Axis.X, 5.0f);
        assertEquals(placed[0] + 5.0f, offset(node)[0], 1e-3f);
    }

    @Test
    void aDragRemembersTheSizeItStartedFromSoAPullStaysWorthTheSame() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        RenderSceneNode node = geometryOf(scene).get(0);
        BoundingBox before = scene.boundsOf(List.of(node));

        assertEquals(0.0f, scene.dragSize(Axis.X),
                "outside a drag there is no starting size to divide by");

        scene.select(node);
        scene.beginDrag();
        assertEquals(before.sizeX(), scene.dragSize(Axis.X), 1e-3f * before.sizeX());
        assertEquals(before.sizeY(), scene.dragSize(Axis.Y), 1e-3f * before.sizeY());

        // The divisor a scale handle uses has to stay put while the part grows, or the handle
        // accelerates and the same pull means more and more each frame.
        scene.scaleSelectedTo(Axis.X, 3.0f);
        assertEquals(before.sizeX(), scene.dragSize(Axis.X), 1e-3f * before.sizeX(),
                "the lever is the size at the start of the drag, not the size now");

        scene.endDrag();
        assertEquals(0.0f, scene.dragSize(Axis.X), "a closed drag holds no baseline");
    }

    @Test
    void aDragNeedsASelectionAndRefusesNonsenseAmounts() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;

        assertFalse(scene.beginDrag(), "nothing is selected, so there is nothing to drag");
        assertFalse(scene.isDragging());
        assertFalse(scene.translateSelectedTo(Axis.X, 4.0f));
        assertFalse(scene.scaleSelectedTo(Axis.Y, 2.0f));

        RenderSceneNode node = geometryOf(scene).get(0);
        scene.select(node);
        scene.beginDrag();
        assertThrows(IllegalArgumentException.class, () -> scene.scaleSelectedTo(Axis.X, 0.0f),
                "a part of negative or zero size is not a thing a viewer can draw");
        assertThrows(IllegalArgumentException.class,
                () -> scene.translateSelectedTo(Axis.X, Float.NaN));
    }

    @Test
    void aDragMovesAlongTheSceneAxesEvenWhenTheModelIsShownTurned() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        RenderSceneNode node = geometryOf(scene).get(0);

        // A quarter turn about Z: the file's own axes now point somewhere else on the screen, and a
        // handle dragged along the screen's X has to follow the screen, not the file.
        scene.setOrientation(Matrix4x4f.rotationZ(90.0f));
        float[] turned = offset(node);

        scene.select(node);
        scene.beginDrag();
        scene.translateSelectedTo(Axis.X, 6.0f);

        assertEquals(turned[0] + 6.0f, offset(node)[0], 1e-3f);
        assertEquals(turned[1], offset(node)[1], 1e-3f);
        assertEquals(turned[2], offset(node)[2], 1e-3f);

        scene.translateSelectedTo(Axis.X, 0.0f);
        assertEquals(0, scene.editCount(), "a turned model must still come back exactly");
    }

    @Test
    void aDragCarriesEverySelectedPartAndAnnouncesOnce() throws IOException {
        Fixture fixture = fixture();
        RenderScene scene = fixture.scene;
        List<RenderSceneNode> parts = geometryOf(scene);
        RenderSceneNode first = parts.get(0);
        RenderSceneNode second = parts.get(1);
        float[] firstBefore = offset(first);
        float[] secondBefore = offset(second);

        scene.setSelection(List.of(first, second));
        fixture.changes.clear();
        scene.beginDrag();
        scene.translateSelectedTo(Axis.Y, 7.0f);

        assertEquals(firstBefore[1] + 7.0f, offset(first)[1], 1e-3f);
        assertEquals(secondBefore[1] + 7.0f, offset(second)[1], 1e-3f);
        assertEquals(1, fixture.changes.size(), "one drag step is one change, however many parts it moves");
        assertEquals(Change.Kind.TRANSFORM, fixture.changes.get(0).kind());
    }
}
