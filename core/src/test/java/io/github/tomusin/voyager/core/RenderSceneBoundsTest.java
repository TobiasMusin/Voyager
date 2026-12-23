package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.hub.SceneSession;

/**
 * Asking a scene how big it is, without anyone having drawn it.
 *
 * <p>A host wires its viewer before the first frame: it sets a background, a camera, a projection. To
 * place a camera it needs the model's size, and it must get that from the scene rather than from a
 * render pass that has not happened yet. These tests pin what that answer has to promise: an empty
 * scene answers with an empty box rather than a lie, the box is measured in scene units so it follows
 * the scale and the turn, and it follows what is hidden and what has been moved.</p>
 */
class RenderSceneBoundsTest {

    private static final Path FIXTURE =
            Path.of("src/main/resources/example_block_jt10.3.jt").toAbsolutePath().normalize();

    /** Opens the shipped fixture; the caller closes the snapshot when done. */
    private static RenderScene openFixture() throws IOException {
        return RenderScene.fromSession(SceneSession.of(JtFile.open(FIXTURE)));
    }

    /**
     * The shipped block twice, the second instance placed 250 units along +x.
     *
     * <p>A single JT file cannot give a test two parts to hide: it holds one part, so hiding it
     * leaves nothing to measure. A structure file naming the same geometry twice does, and keeps
     * the numbers checkable.
     */
    private static JtSnapshot openTwoBlocks() throws IOException {
        Path dir = Path.of("target", "render-scene-bounds").toAbsolutePath();
        Files.createDirectories(dir);
        Path file = dir.resolve("zwei-blocke.plmxml");
        Files.writeString(file, """
                <?xml version="1.0" encoding="UTF-8"?>
                <PLMXML xmlns="http://www.plmxml.org/Schemas/PLMXMLSchema" schemaVersion="6.0">
                 <ProductDef id="ref_id2">
                  <InstanceGraph rootRefs="rootNode">
                   <ProductInstance id="rootNode" name="Baugruppe" partRef="rev_1"/>
                   <ProductRevisionView id="rev_1" instanceRefs="inst1 inst2" name="Sicht"/>
                   <Instance id="inst1" name="Block A" partRef="ref_part1"/>
                   <Instance id="inst2" name="Block B" partRef="ref_part2"
                             partGlobalMatrix="1,0,0,0,0,1,0,0,0,0,1,0,250,0,40,1,"/>
                   <Part id="ref_part1" instanceRefs="" name="PartName1">
                    <Representation format="JT" id="ref_part1_JT" load="false">
                     <CompoundRep equivalentRef="ref_part1_JT" format="JT" id="ref_part1_REP"
                                    load="false" location="%s" name="Block"/>
                    </Representation>
                   </Part>
                   <Part id="ref_part2" instanceRefs="" name="PartName2">
                    <Representation format="JT" id="ref_part2_JT" load="false">
                     <CompoundRep equivalentRef="ref_part2_JT" format="JT" id="ref_part2_REP"
                                    load="false" location="%s" name="Block"/>
                    </Representation>
                   </Part>
                  </InstanceGraph>
                 </ProductDef>
                </PLMXML>
                """.formatted(FIXTURE, FIXTURE), StandardCharsets.UTF_8);
        return PlmxmlFile.open(file);
    }

    @Test
    void aSceneWithNothingInItHasNoBounds() {
        RenderScene scene = RenderScene.fromSessions(List.of());
        BoundingBox bounds = scene.visibleGeometryBounds();
        assertFalse(bounds.isValid(), "an empty scene claimed a box");
        assertEquals(BoundingBox.EMPTY, bounds);
    }

    @Test
    void theBoxHoldsEveryVisibleMeshInSceneUnits() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            BoundingBox box = scene.visibleGeometryBounds();
            assertTrue(box.isValid(), "the fixture has geometry but answered with no box");
            assertEquals(box.centerX(), (box.minX() + box.maxX()) * 0.5f, 1e-5f);

            scene.setModelScale(1000.0f);
            BoundingBox scaled = scene.visibleGeometryBounds();
            assertEquals(box.minX() * 1000.0f, scaled.minX(), 1e-2f);
            assertEquals(box.maxZ() * 1000.0f, scaled.maxZ(), 1e-2f);
        }
    }

    /**
     * Measured with the matrix the draw list uses, or a camera framed on the box would sit in the wrong
     * place for a file whose own up axis is not the viewer's. A quarter turn about the world x axis
     * swaps height and depth and leaves the width alone, whichever way round it turns.
     */
    @Test
    void theBoxTurnsWithTheScene() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            BoundingBox asIs = scene.visibleGeometryBounds();
            scene.setUpAxis(RenderScene.UpAxis.Z);
            BoundingBox turned = scene.visibleGeometryBounds();

            assertEquals(asIs.maxX() - asIs.minX(), turned.maxX() - turned.minX(), 1e-4f);
            assertEquals(asIs.maxY() - asIs.minY(), turned.maxZ() - turned.minZ(), 1e-4f);
            assertEquals(asIs.maxZ() - asIs.minZ(), turned.maxY() - turned.minY(), 1e-4f);
        }
    }

    @Test
    void hidingThePartThatReachesFurthestPullsInTheBox() throws IOException {
        try (JtSnapshot snapshot = openTwoBlocks()) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            BoundingBox whole = scene.visibleGeometryBounds();
            assertEquals(2, scene.visibleGeometryNodes().size(),
                    "the assembly should hold two blocks to hide one of");
            furthestRight(scene).setVisible(false);
            BoundingBox less = scene.visibleGeometryBounds();

            assertTrue(less.isValid(), "hiding one part of the fixture left nothing to measure");
            assertTrue(less.maxX() < whole.maxX() - 1e-5f,
                    "the part reaching x=" + whole.maxX() + " was hidden and the box kept it: " + less);
            assertTrue(less.minX() >= whole.minX() - 1e-5f && less.minY() >= whole.minY() - 1e-5f
                            && less.maxY() <= whole.maxY() + 1e-5f && less.minZ() >= whole.minZ() - 1e-5f
                            && less.maxZ() <= whole.maxZ() + 1e-5f,
                    "hiding something grew the box: " + whole + " -> " + less);
        }
    }

    @Test
    void movingAPartIsReflectedInTheBox() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            RenderSceneNode moved = furthestRight(scene);

            BoundingBox before = scene.visibleGeometryBounds();
            assertTrue(scene.setNodeGlobalTransform(moved,
                    Matrix4x4f.translation(0.0f, 0.0f, 10_000.0f).multiply(scene.globalTransform(moved))),
                    "the scene refused to move a node");
            BoundingBox after = scene.visibleGeometryBounds();

            assertTrue(after.maxZ() > before.maxZ() + 1_000.0f,
                    "a part moved far up and the box did not notice: " + before + " -> " + after);
        }
    }

    /** The drawn node whose geometry reaches furthest along +x, so hiding it must shrink the box. */
    private static RenderSceneNode furthestRight(RenderScene scene) {
        RenderSceneNode winner = null;
        float best = -Float.MAX_VALUE;
        for (RenderSceneNode node : scene.visibleGeometryNodes()) {
            float[] model = scene.modelTransform(node).storage();
            float[] p = node.mesh().positions();
            for (int i = 0; i + 2 < p.length; i += 3) {
                float x = model[0] * p[i] + model[4] * p[i + 1] + model[8] * p[i + 2] + model[12];
                if (x > best) {
                    best = x;
                    winner = node;
                }
            }
        }
        if (winner == null) {
            throw new AssertionError("the fixture has no geometry to measure");
        }
        return winner;
    }
}
