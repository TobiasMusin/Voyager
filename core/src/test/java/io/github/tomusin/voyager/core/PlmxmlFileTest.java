package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.tomusin.voyager.core.geometry.MeshView;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.core.plmxml.PlmxmlParseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * What {@link PlmxmlFile} has to guarantee: a structure file plus the geometry files it names ends
 * up in the same scene model a JT file does, so the viewer, the session and the exporter all see one
 * thing.
 *
 * <p>The documents are written by hand here so the test can name every attribute and check what the
 * reader does with a placement, a repeated part and a geometry reference that goes nowhere. The
 * geometry itself comes from the repository's own JT fixture, which keeps the numbers checkable.
 */
final class PlmxmlFileTest {

    private static final Path EXAMPLE_JT =
            Path.of("src/main/resources/example_block_jt10.3.jt").toAbsolutePath().normalize();

    private static Path scratchDir;

    @BeforeAll
    static void createScratchDir() throws IOException {
        scratchDir = Path.of("target", "plmxml-file").toAbsolutePath();
        Files.createDirectories(scratchDir);
    }

    /** Writes a document into the scratch directory and returns its path. */
    private static Path document(String name, String body) throws IOException {
        Path file = scratchDir.resolve(name + ".plmxml");
        Files.writeString(file, """
                <?xml version="1.0" encoding="UTF-8"?>
                <PLMXML xmlns="http://www.plmxml.org/Schemas/PLMXMLSchema" schemaVersion="6.0">
                """ + body + """
                        </PLMXML>
                        """, StandardCharsets.UTF_8);
        return file;
    }

    /** The geometry door a real structure file uses: a JT representation naming one file. */
    private static String jtRepresentation(String partId, Path location) {
        return """
                  <Representation format="JT" id="%s_JT" load="false">
                   <CompoundRep equivalentRef="%s_JT" format="JT" id="%s_REP" load="false" location="%s" name="Block"/>
                  </Representation>
                """.formatted(partId, partId, partId, location);
    }

    @Test
    void theExtensionIsTheOnlyThingNeededToPickTheReader() {
        assertTrue(PlmxmlFile.isPlmxml("Struktur.PLMXML"));
        assertTrue(PlmxmlFile.isPlmxml("C:\\tmp\\a.b.plmxml"));
        assertFalse(PlmxmlFile.isPlmxml("struktur.jt"));
        assertFalse(PlmxmlFile.isPlmxml("struktur.glb"));
    }

    @Test
    void anEmptyDocumentIsRejectedTheWayEveryOtherReaderRejectsIt() throws IOException {
        assertThrows(PlmxmlParseException.class, () -> PlmxmlFile.open(null));
        assertThrows(PlmxmlParseException.class,
                () -> PlmxmlFile.open(scratchDir.resolve("nichtvorhanden.plmxml")));
    }

    @Test
    void aStructureFileOpensItsTreeItsPlacementsAndItsGeometry() throws IOException {
        Path file = document("einbau", """
                    <ProductDef id="ref_id2">
                     <InstanceGraph rootRefs="rootNode">
                      <ProductInstance id="rootNode" name="Baugruppe" partRef="rev_1"/>
                      <ProductRevisionView id="rev_1" instanceRefs="inst1 inst2" name="Sicht"/>
                      <Instance id="inst1" name="Block A" partRef="ref_part1">
                       <UserData id="id1">
                        <UserValue title="partNumber" value="A1234567"/>
                        <UserValue title="uid" value="1001"/>
                       </UserData>
                      </Instance>
                      <Instance id="inst2" name="Block B" partRef="ref_part2"
                                partGlobalMatrix="1,0,0,0,0,1,0,0,0,0,1,0,250,0,40,1,"/>
                      <Part id="ref_part1" instanceRefs="" name="PartName1">
                """ + jtRepresentation("ref_part1", EXAMPLE_JT) + """
                      </Part>
                      <Part id="ref_part2" instanceRefs="" name="PartName2">
                """ + jtRepresentation("ref_part2", EXAMPLE_JT) + """
                      </Part>
                     </InstanceGraph>
                    </ProductDef>
                """);

        try (JtSnapshot snapshot = PlmxmlFile.open(file)) {
            assertFalse(snapshot.isJtBacked(), "a structure file has no table of contents of its own");
            assertTrue(snapshot.segments().isEmpty(), "a structure file has no segments");
            assertNotNull(snapshot.fileHeader(), "a snapshot without a header breaks toString()");
            assertNotNull(snapshot.options(), "a snapshot without options breaks LOD selection");

            assertEquals(1, snapshot.roots().size(), "the InstanceGraph names one root");
            NodeHandle root = snapshot.root();
            assertEquals("Baugruppe", root.name());

            List<NodeHandle> placed = snapshot.children(root.id());
            assertEquals(2, placed.size(), "the revision names two instances");
            assertEquals(List.of("Block A", "Block B"), placed.stream().map(NodeHandle::name).toList());

            // The placement is the only thing that distinguishes the two, and it is stated globally.
            NodeHandle second = placed.get(1);
            assertEquals(250f, second.localTransform().m03(), "the placement did not survive");
            assertEquals(40f, second.localTransform().m23(), "the placement did not survive");
            assertEquals(250f, second.worldTransform().m03(), "the world transform lost the placement");

            // The UserValue entries have to be readable off the node, or nothing downstream can group
            // or search by them.
            assertEquals("A1234567", placed.get(0).attributes().get("partNumber"));
            assertEquals("1001", placed.get(0).attributes().get("uid"));
            assertTrue(placed.get(1).attributes().isEmpty(), "an instance without UserData has none");

            assertTrue(snapshot.geometryCount() >= 2,
                    "each part should carry the fixture's tessellation, found "
                            + snapshot.geometryCount());
            for (NodeHandle node : snapshot.nodes()) {
                if (node.kind() != NodeKind.SHAPE) {
                    continue;
                }
                MeshView mesh = node.mesh();
                assertNotNull(mesh, () -> "shape " + node.name() + " carries no mesh");
                assertTrue(mesh.hasPositions(), () -> "shape " + node.name() + " has no positions");
                assertTrue(mesh.triangleCount() % 3 == 0,
                        () -> "shape " + node.name() + " does not hold whole triangles");
                assertTrue(node.bounds().isValid(), () -> "shape " + node.name() + " has no bounds");
                assertEquals(EXAMPLE_JT.toString(), node.attributes().get(PlmxmlFile.SOURCE_ATTRIBUTE),
                        "the shape lost track of the file its geometry came from");
            }
            assertEquals(new BoundingBox(0f, 0f, 0f, 100f, 80f, 60f),
                    shapeOf(placed.get(0)).bounds(), "the shape bounds drifted");
        }
    }

    @Test
    void aPartUsedTwiceIsStoredOnce() throws IOException {
        Path file = document("wiederholung", """
                    <InstanceGraph rootRefs="rootNode">
                     <ProductInstance id="rootNode" name="Baugruppe" partRef="rev_1"/>
                     <ProductRevisionView id="rev_1" instanceRefs="inst1 inst2" name="Sicht"/>
                     <Instance id="inst1" name="Erste" partRef="ref_part1"/>
                     <Instance id="inst2" name="Zweite" partRef="ref_part1"
                               partGlobalMatrix="1,0,0,0,0,1,0,0,0,0,1,0,10,0,0,1,"/>
                     <Part id="ref_part1" instanceRefs="" name="Block">
                """ + jtRepresentation("ref_part1", EXAMPLE_JT) + """
                     </Part>
                    </InstanceGraph>
                """);

        try (JtSnapshot snapshot = PlmxmlFile.open(file)) {
            List<NodeHandle> placed = snapshot.children(snapshot.root().id());
            assertEquals(2, placed.size());
            NodeHandle first = placed.get(0);
            NodeHandle second = placed.get(1);

            // The first placement owns the definition in the tree; the later one only points at it.
            assertEquals(1, snapshot.children(first.id()).size(), "the first instance owns the part");
            assertTrue(snapshot.children(second.id()).isEmpty(),
                    "a repeated instance must not repeat the definition");
            assertTrue(second.isInstance(), "the repeated instance lost its pointer");
            assertEquals(first.children().get(0).objectId(), second.instanceTarget().objectId(),
                    "the pointer does not name the definition the first instance owns");

            int shapes = 0;
            for (NodeHandle node : snapshot.nodes()) {
                if (node.kind() == NodeKind.SHAPE) {
                    shapes++;
                }
            }
            assertEquals(1, shapes, "the tessellation was stored once per placement instead of once"
                    + " per part");
        }

        // The viewer is what turns the pointer back into drawn geometry, so the two placements have
        // to end up as two drawn copies at two places.
        try (JtSnapshot snapshot = PlmxmlFile.open(file)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            assertEquals(2, scene.visibleGeometryNodes().size(),
                    "a part instanced twice has to be drawn twice");
        }
    }

    @Test
    void geometryThatWasNeverFetchedIsReportedAndNotFatal() throws IOException {
        Path file = document("fehlt", """
                    <InstanceGraph rootRefs="rootNode">
                     <ProductInstance id="rootNode" name="Baugruppe" partRef="ref_part1"/>
                     <Part id="ref_part1" instanceRefs="" name="Block">
                      <Representation format="JT" id="ref_part1_JT" load="false">
                       <CompoundRep format="JT" id="ref_part1_REP" load="false" location="weg/block.jt"/>
                       <CompoundRep format="JT" id="ref_part1_REP2" load="false"/>
                      </Representation>
                      <Representation id="ref_part1_3D" load="false">
                       <CompoundRep id="ref_part1_REP3" name="Anderes Format" location="%s"/>
                      </Representation>
                     </Part>
                    </InstanceGraph>
                """.formatted(EXAMPLE_JT));

        try (JtSnapshot snapshot = PlmxmlFile.open(file)) {
            assertEquals(0, snapshot.geometryCount(), "nothing readable was referenced");
            assertEquals(2, snapshot.nodeCount(), "the tree is still there even without geometry");
            assertTrue(snapshot.diagnostics().stream()
                            .anyMatch(row -> "plmxml.jt.unreadable".equals(row.code())),
                    "an unreadable geometry file has to be reported");
            assertTrue(snapshot.diagnostics().stream()
                            .anyMatch(row -> "plmxml.geometry.missing".equals(row.code())),
                    "a representation without a location has to be reported");
            assertFalse(snapshot.root().children().isEmpty(), "the part is still under its instance");
        }
    }

    @Test
    void aSelfReferencingInstanceLosesItsGeometryInsteadOfLooping() throws IOException {
        Path file = document("zyklus", """
                    <InstanceGraph rootRefs="rootNode">
                     <ProductInstance id="rootNode" name="Baugruppe" partRef="rootNode"/>
                     <Part id="rootNode" instanceRefs="rootNode" name="Block"/>
                    </InstanceGraph>
                """);

        try (JtSnapshot snapshot = PlmxmlFile.open(file)) {
            assertEquals(1, snapshot.nodeCount(), "the walk stopped instead of recursing");
            assertEquals(1, snapshot.roots().size(), "an unclaimed instance still becomes a root");
        }
    }

    @Test
    void theSessionAndTheViewerAcceptWhatTheReaderProduced() throws IOException {
        Path file = document("sichtbar", """
                    <InstanceGraph rootRefs="rootNode">
                     <ProductInstance id="rootNode" name="Baugruppe" partRef="ref_part1"/>
                     <Part id="ref_part1" instanceRefs="" name="Block">
                """ + jtRepresentation("ref_part1", EXAMPLE_JT) + """
                     </Part>
                    </InstanceGraph>
                """);

        try (JtSnapshot snapshot = PlmxmlFile.open(file)) {
            SceneSession session = SceneSession.of(snapshot);
            assertFalse(session.roots().isEmpty(), "the session found no roots");
            assertFalse(session.geometryNodes().isEmpty(), "the session found no geometry");
            for (SceneSession.SceneNode node : session.geometryNodes()) {
                assertTrue(node.visible(), "grafted shapes start visible");
                assertTrue(node.bounds().isValid(), "grafted shapes carry bounds");
            }
            RenderScene scene = RenderScene.fromSession(session);
            assertEquals(session.geometryNodes().size(), scene.visibleGeometryNodes().size(),
                    "the viewer drew a different number of shapes than the session offers");
        }
    }

    @Test
    void thePropertiesOfADefinitionReachTheGeometryCopiedInBelow() throws IOException {
        Path file = document("eigenschaften", """
                    <InstanceGraph rootRefs="rootNode">
                     <ProductInstance id="rootNode" name="Baugruppe" partRef="ref_part1"/>
                     <Part id="ref_part1" instanceRefs="" name="Block">
                      <UserData id="ref_part1_ud">
                       <UserValue class="Base" id="ref_part1_p1" title="Artikelnummer" value="A-1000"/>
                      </UserData>
                """ + jtRepresentation("ref_part1", EXAMPLE_JT) + """
                     </Part>
                    </InstanceGraph>
                """);

        try (JtSnapshot snapshot = PlmxmlFile.open(file)) {
            NodeHandle shape = shapeOf(snapshot.roots().get(0));
            assertEquals("A-1000", shape.attributes().get("Artikelnummer"),
                    "the definition's properties did not reach the shape drawn below it");
            assertTrue(shape.attributes().containsKey(PlmxmlFile.SOURCE_ATTRIBUTE),
                    "the shape lost the geometry file it came from");
        }
    }

    @Test
    void anInstanceWithoutANameIsCalledAfterTheDefinitionItPointsAt() throws IOException {
        Path file = document("namenlos", """
                    <InstanceGraph rootRefs="rootNode">
                     <ProductInstance id="rootNode" name="Baugruppe" partRef="rev_1"/>
                     <ProductRevisionView id="rev_1" instanceRefs="inst1 inst2 inst3" name="Sicht"/>
                     <Instance id="inst1" partRef="ref_part1"/>
                     <Instance id="inst2" name="" partRef="ref_part2"/>
                     <Instance id="inst3" partRef="ref_missing"/>
                     <Part id="ref_part1" instanceRefs="" name="A2236510300,0017.002,DACHRAHMEN HI OB"/>
                     <Part id="ref_part2" instanceRefs="" name=""/>
                    </InstanceGraph>
                """);

        try (JtSnapshot snapshot = PlmxmlFile.open(file)) {
            List<NodeHandle> placed = snapshot.children(snapshot.root().id());
            assertEquals(3, placed.size());
            // A generated identifier is not a name a tree should show; the definition it points at
            // always has one, and that is the name the row gets.
            assertEquals("A2236510300,0017.002,DACHRAHMEN HI OB", placed.get(0).name());
            // Nothing to borrow the name from leaves the identifier, which is at least unique.
            assertEquals("inst2", placed.get(1).name());
            assertEquals("inst3", placed.get(2).name());
        }
    }

    @Test
    void aShapeWithoutANameInItsGeometryFileTakesTheOneTheStructureFileGaveIt() throws IOException {
        Path file = document("formteil", """
                    <InstanceGraph rootRefs="rootNode">
                     <ProductInstance id="rootNode" name="Baugruppe" partRef="ref_part1"/>
                     <Part id="ref_part1" instanceRefs="" name="A2236510300,0017.002,DACHRAHMEN HI OB">
                      <Representation format="JT" id="ref_part1_JT" load="false">
                       <CompoundRep equivalentRef="ref_part1_JT" format="JT" id="ref_part1_REP"
                                      load="false" location="%s" name="DACHRAHMEN HI OB,V_P_223"/>
                      </Representation>
                     </Part>
                    </InstanceGraph>
                """.formatted(EXAMPLE_JT));

        try (JtSnapshot snapshot = PlmxmlFile.open(file)) {
            for (NodeHandle node : snapshot.nodes()) {
                if (node.kind() != NodeKind.SHAPE) {
                    continue;
                }
                // Either the geometry file named the shape, or the structure file did; a blank row
                // in the tree is never the answer.
                String name = node.name();
                assertTrue(name != null && !name.isBlank(),
                        () -> "shape " + node.objectId() + " reached the tree without a name");
            }
            NodeHandle shape = shapeOf(snapshot.roots().get(0));
            // The fixture's own JT nodes carry no name, so the structure file's is what survives.
            assertEquals("DACHRAHMEN HI OB,V_P_223", shape.name(),
                    "the shape did not take the name the structure file gave its CompoundRep");
        }
    }

    /** The single shape under a placement, failing the test when there is not exactly one. */
    private static NodeHandle shapeOf(NodeHandle placement) {
        NodeHandle part = placement.children().get(0);
        assertEquals(1, part.children().size(), "expected exactly one shape under the part");
        return part.children().get(0);
    }
}
