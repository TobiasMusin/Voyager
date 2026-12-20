package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.hub.SceneSession;

/**
 * The reflection a file authored, reaching the thing that draws.
 *
 * <p>A JT material attribute stores ambient, specular and emission colours and a shininess exponent
 * next to the diffuse colour. A viewer that reads only the colour draws every part with whatever
 * response its shader happened to hardcode, so the ambient floor the author asked for never arrives
 * and a scene full of colour comes out dark. These tests hold the two properties that make that
 * impossible: the factors travel down the display path the way colours do, and repainting a part
 * leaves them alone.</p>
 */
class RenderSceneShadingTest {

    private static final Path FIXTURE = Path.of("src/main/resources/9.5/CoffeeMaker.jt");

    private static RenderScene scene() throws IOException {
        return RenderScene.fromSession(SceneSession.of(JtFile.open(FIXTURE)));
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

    /**
     * The fixture's own numbers, read out of it rather than assumed: the first shape it draws carries
     * a blue ambient of zero, a specular of 0.6/0.6/0.7 and the exponent 15 that JT authors reach for.
     * Voyager's shader used to hardcode 0.14 grey, 0.3 grey and 72 instead, which is a narrower,
     * dimmer highlight on a darker floor - a different part.
     */
    @Test
    void theFactorsTheFileAuthoredReachTheNode() throws IOException {
        RenderSceneNode part = geometryOf(scene()).get(0);
        NodeShading shading = part.shading();

        assertNotEquals(NodeShading.DEFAULT, shading, "the file's own reflection was dropped");
        assertEquals(0.0f, shading.ambientR(), 1e-4f);
        assertEquals(0.0f, shading.ambientG(), 1e-4f);
        assertEquals(0.6f, shading.ambientB(), 1e-4f);
        assertEquals(0.6f, shading.specularR(), 1e-4f);
        assertEquals(0.7f, shading.specularB(), 1e-4f);
        assertEquals(0.0f, shading.emissionR(), 1e-4f);
        assertEquals(15.0f, shading.shininess(), 1e-4f);
    }

    /**
     * A JT file attaches the material to some instances and leaves the rest bare, so a bare node has to
     * be drawn the way its assembly says - the same rule that decides its colour. Measured on the
     * fixture: 324 of its 336 nodes end up with authored factors, and the ones that carry none of their
     * own inherit an ancestor's rather than falling back to the made-up default.
     */
    @Test
    void aNodeWithoutItsOwnMaterialInheritsTheNearestOneAbove() throws IOException {
        RenderScene scene = scene();
        RenderSceneNode inherited = scene.nodes().stream()
                .filter(node -> node.sourceNode().shading() == null)
                .filter(node -> !node.shading().equals(NodeShading.DEFAULT))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no node inherits shading in the fixture"));

        NodeShading expected = null;
        for (RenderSceneNode ancestor = inherited.parent(); ancestor != null; ancestor = ancestor.parent()) {
            if (ancestor.sourceNode().shading() != null) {
                expected = ancestor.sourceNode().shading();
                break;
            }
        }
        assertTrue(expected != null, "a node reported inherited shading with nothing above it to inherit from");
        assertEquals(expected, inherited.shading(), "the inherited reflection did not reach the node");
    }

    /**
     * A file that states no material at all still has to draw, and it has to draw the way it did before
     * these factors existed. {@link NodeShading#DEFAULT} is the shader's old hardcoded response, so the
     * fallback is not a change of picture.
     */
    @Test
    void aFileThatStatesNothingFallsBackToTheResponseTheShaderUsedToHardcode() throws IOException {
        RenderSceneNode root = scene().nodes().get(0);
        assertSame(NodeShading.DEFAULT, root.shading(), "a root with no material did not get the fallback");

        assertEquals(0.14f, NodeShading.DEFAULT.ambientR(), 1e-6f);
        assertEquals(0.3f, NodeShading.DEFAULT.specularR(), 1e-6f);
        assertEquals(0.0f, NodeShading.DEFAULT.emissionB(), 1e-6f);
        assertEquals(72.0f, NodeShading.DEFAULT.shininess(), 1e-6f);
    }

    /**
     * A renderer asks the scene rather than the node, so an override layer can be added later without
     * touching call sites. Until there is one, the two answers have to agree, and neither may be null.
     */
    @Test
    void theSceneAnswersForEveryNodeItHolds() throws IOException {
        RenderScene scene = scene();
        for (RenderSceneNode node : scene.nodes()) {
            assertEquals(node.shading(), scene.shadingFor(node),
                    "the scene and the node disagree about how a part reflects light");
        }
    }

    /**
     * The reason shading is a companion of the colour rather than more components of it: a host that
     * repaints a part says nothing about how glossy it is. Repainting must leave the authored
     * reflection exactly where it was.
     */
    @Test
    void repaintingAPartLeavesItsReflectionAlone() throws IOException {
        RenderScene scene = scene();
        List<RenderSceneNode> parts = geometryOf(scene).subList(0, 3);
        List<NodeShading> before = parts.stream().map(scene::shadingFor).toList();

        scene.setMaterial(parts, new NodeMaterial(0.9f, 0.1f, 0.1f, 1.0f));

        for (int i = 0; i < parts.size(); i++) {
            assertEquals(before.get(i), scene.shadingFor(parts.get(i)),
                    "repainting a part reset the reflection the file authored");
        }
    }

    /**
     * The factors are stored as the file wrote them, but a broken value would be worse than a wrong
     * one: a shininess of zero turns {@code pow(dot, exponent)} into a constant and paints the whole
     * surface with the specular colour, and a non-finite component makes every pixel that touches it
     * black.
     */
    @Test
    void aBrokenFactorIsPushedBackIntoRange() {
        NodeShading clamped = new NodeShading(-2.0f, 3.0f, Float.NaN, 0.5f, 0.5f, 0.5f,
                0.0f, 0.0f, 0.0f, 0.0f);
        assertEquals(0.0f, clamped.ambientR());
        assertEquals(1.0f, clamped.ambientG(), "a factor above one was left to overflow the shader");
        assertEquals(0.0f, clamped.ambientB(), "a NaN ambient would blacken every pixel it touched");
        assertEquals(1.0f, clamped.shininess(), "a zero exponent paints the whole surface with specular");

        assertEquals(NodeShading.DEFAULT.shininess(),
                new NodeShading(0.2f, 0.2f, 0.2f, 0.5f, 0.5f, 0.5f, 0.0f, 0.0f, 0.0f, Float.NaN).shininess(),
                "a non-finite exponent was not replaced with the response the shader used to use");
    }
}
