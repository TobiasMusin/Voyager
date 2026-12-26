package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.hub.SceneSession;

/**
 * The layer filters a host asks for, applied to the geometry the file describes.
 *
 * <p>A viewer that ignores layer data draws tooling and clamps over the assembly, so the request has
 * to reach the geometry. What matters here is the three-way answer a part can give: included,
 * excluded, or nothing said at all — and that "nothing said" keeps the part on screen.</p>
 *
 * <p>The geometry comes from the repository's own JT fixture, which states its membership as layer
 * {@code 1} and names itself in the {@code ALL} and {@code LAYCUR} filters. The structure file adds
 * one more filter per part, which is how a real assembly says "this one belongs to Finished".</p>
 */
class RenderSceneLayerFilterTest {

    private static final Path EXAMPLE_JT =
            Path.of("src/main/resources/example_block_jt10.3.jt").toAbsolutePath().normalize();

    /** One assembly: a part Finished excludes, a part it keeps, and a part it never mentions. */
    private static Path document(Path dir, String finishedForExcluded, String finishedForKept) throws IOException {
        Path file = dir.resolve("ebenen.plmxml");
        Files.writeString(file, """
                <?xml version="1.0" encoding="UTF-8"?>
                <PLMXML xmlns="http://www.plmxml.org/Schemas/PLMXMLSchema" schemaVersion="6.0">
                 <InstanceGraph rootRefs="rootNode">
                  <ProductInstance id="rootNode" name="Baugruppe" partRef="rev_1"/>
                  <ProductRevisionView id="rev_1" instanceRefs="hidden kept bare" name="Sicht"/>
                  <Instance id="hidden" name="Klemmteil" partRef="part_hidden"/>
                  <Instance id="kept" name="Fertigteil" partRef="part_kept"/>
                  <Instance id="bare" name="OhneEbenen" partRef="part_bare"/>
                  <Part id="part_hidden" instanceRefs="" name="Klemmteil">
                """ + layerValues(finishedForExcluded) + jtRepresentation("part_hidden", "Klemmteil") + """
                  </Part>
                  <Part id="part_kept" instanceRefs="" name="Fertigteil">
                """ + layerValues(finishedForKept) + jtRepresentation("part_kept", "Fertigteil") + """
                  </Part>
                  <Part id="part_bare" instanceRefs="" name="OhneEbenen">
                """ + jtRepresentation("part_bare", "OhneEbenen") + """
                  </Part>
                 </InstanceGraph>
                </PLMXML>
                """, StandardCharsets.UTF_8);
        return file;
    }

    /**
     * A filter the geometry file does not know, plus an active filter naming it. The geometry's own
     * membership stays untouched, so the structure file only ever adds a rule to judge it by.
     */
    private static String layerValues(String finishedIds) {
        return """
                  <UserData id="ud_%1$s">
                   <UserValue title="ACTIVELAYERFILTER::" value="Finished"/>
                   <UserValue title="LAYERFILTER009::" value="Finished=%2$s"/>
                  </UserData>
                """.formatted(finishedIds.replace(',', '_'), finishedIds);
    }

    private static String jtRepresentation(String partId, String name) {
        return """
                  <Representation format="JT" id="%1$s_JT" load="false">
                   <CompoundRep equivalentRef="%1$s_JT" format="JT" id="%1$s_REP" load="false" location="%2$s" name="%3$s"/>
                  </Representation>
                """.formatted(partId, EXAMPLE_JT, name);
    }

    private static List<RenderSceneNode> meshes(RenderScene scene) {
        return scene.nodes().stream().filter(RenderSceneNode::hasGeometry).toList();
    }

    private static RenderSceneNode meshNamed(RenderScene scene, String name) {
        return meshes(scene).stream().filter(node -> name.equals(node.name())).findFirst().orElseThrow();
    }

    @Test
    void theFilesOwnFilterHidesWhatTheFileSaysIsNotInIt(@TempDir Path temp) throws IOException {
        try (var snapshot = PlmxmlFile.open(document(temp, "42,80", "1,42"))) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            assertEquals(3, meshes(scene).size(), "every part should have brought its geometry");
            assertTrue(meshes(scene).stream().allMatch(RenderSceneNode::visible), "everything starts visible");

            scene.applyLayerFilters(List.of(), true);

            assertFalse(meshNamed(scene, "Klemmteil").visible(),
                    "a part whose membership is not in its own active filter has to go away");
            assertTrue(meshNamed(scene, "Fertigteil").visible(), "the active filter names this part's layer");
            assertTrue(meshNamed(scene, "OhneEbenen").visible(),
                    "a part the file says nothing about is not something anybody asked to hide");
            assertEquals(List.of(), scene.appliedLayerFilters().names());
            assertTrue(scene.appliedLayerFilters().alsoApplyActiveFilter());
        }
    }

    @Test
    void askingForNamedFiltersAddsThemTogether(@TempDir Path temp) throws IOException {
        try (var snapshot = PlmxmlFile.open(document(temp, "42,80", "1,42"))) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));

            scene.applyLayerFilters(List.of("Finished"), false);
            assertFalse(meshNamed(scene, "Klemmteil").visible(), "Finished has a rule and it says no");
            assertTrue(meshNamed(scene, "Fertigteil").visible(), "Finished names this part's layer");

            scene.applyLayerFilters(List.of("Finished", "ALL"), false);
            assertTrue(meshNamed(scene, "Klemmteil").visible(), "ALL names this part's layer");
            assertTrue(meshNamed(scene, "Fertigteil").visible(), "filters add together, they do not intersect");

            scene.applyLayerFilters(List.of(), false);
            assertTrue(meshes(scene).stream().allMatch(RenderSceneNode::visible), "no filters, no mask");
            assertNull(scene.appliedLayerFilters());
        }
    }

    @Test
    void aFilterAPartHasNoRuleForLeavesItAlone(@TempDir Path temp) throws IOException {
        try (var snapshot = PlmxmlFile.open(document(temp, "42,80", "1,42"))) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            JtLayers clamp = meshNamed(scene, "Klemmteil").layers();
            JtLayers bare = meshNamed(scene, "OhneEbenen").layers();

            assertEquals("1", clamp.membership(), "the geometry file states its own membership");
            assertEquals("Finished", clamp.activeFilter(), "the structure file named the filter to judge it by");
            assertEquals(Boolean.FALSE, clamp.includedIn("Finished").orElseThrow());
            assertEquals(Boolean.TRUE, clamp.includedIn("ALL").orElseThrow());
            assertTrue(clamp.includedIn("Unbekannt").isEmpty(), "an unknown filter decides nothing");

            // One inclusion is enough, and it outranks the exclusion the same part also carries.
            assertEquals(Boolean.TRUE, clamp.decide(List.of("Finished", "ALL"), false).orElseThrow());
            assertTrue(bare.decide(List.of("Finished"), false).isEmpty(),
                    "a part nobody wrote a rule for is not a part anybody asked to hide");
        }
    }

    /**
     * A filter name is only ever a name: nothing in the list means "ask the file", so a host that wants
     * both asks for the file separately and the two answers still add together.
     */
    @Test
    void aFilterNameIsNeverASecretForAskingTheFile(@TempDir Path temp) throws IOException {
        try (var snapshot = PlmxmlFile.open(document(temp, "42,80", "1,42"))) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            JtLayers clamp = meshNamed(scene, "Klemmteil").layers();

            assertTrue(clamp.decide(List.of("[Standardfilter]"), false).isEmpty(),
                    "a name the file has no rule for decides nothing, whatever it is spelled like");
            assertEquals(Boolean.FALSE, clamp.decide(List.of(), true).orElseThrow(),
                    "asked on its own, the file's active filter excludes this part");
            assertEquals(Boolean.TRUE, clamp.decide(List.of("ALL"), true).orElseThrow(),
                    "the file's exclusion does not outrank a filter that includes the part");
        }
    }
}
