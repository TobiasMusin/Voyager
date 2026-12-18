package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.core.plmxml.PlmxmlSceneWriter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * What {@link PlmxmlSceneWriter} has to guarantee: a scene read out of a structure file can be
 * written again and reads back as the same scene.
 *
 * <p>The interesting question is not the tree, which is copied, but the geometry. A branch whose
 * shapes were never touched points back at the file they came from; a branch whose shapes were moved
 * or hidden gets a file of its own. Both cases are checked here by opening the result again and
 * comparing what the reader hands back.</p>
 */
final class PlmxmlSceneWriterTest {

    private static final Path EXAMPLE_JT =
            Path.of("src/main/resources/example_block_jt10.3.jt").toAbsolutePath().normalize();

    private static Path scratchDir;

    @BeforeAll
    static void createScratchDir() throws IOException {
        scratchDir = Path.of("target", "plmxml-scene-writer").toAbsolutePath();
        Files.createDirectories(scratchDir);
    }

    /** Writes a structure file into the scratch directory and returns its path. */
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

    /** The two-instance tree every case below starts from. */
    private static Path einbau(String name) throws IOException {
        return document(name, """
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
                                partGlobalMatrix="1,0,0,250,0,1,0,0,0,0,1,40,0,0,0,1,"/>
                      <Part id="ref_part1" instanceRefs="" name="PartName1">
                """ + jtRepresentation("ref_part1", EXAMPLE_JT) + """
                      </Part>
                      <Part id="ref_part2" instanceRefs="" name="PartName2">
                """ + jtRepresentation("ref_part2", EXAMPLE_JT) + """
                      </Part>
                     </InstanceGraph>
                    </ProductDef>
                """);
    }

    /** The shapes a branch carries, which a structure file hangs off the part below it. */
    private static List<SceneSession.SceneNode> shapesOf(SceneSession.SceneNode branch) {
        List<SceneSession.SceneNode> shapes = new ArrayList<>();
        for (SceneSession.SceneNode child : branch.children()) {
            for (SceneSession.SceneNode shape : child.children()) {
                if (shape.hasGeometry()) {
                    shapes.add(shape);
                }
            }
        }
        return shapes;
    }

    @Test
    void anUnchangedScenePointsBackAtTheGeometryItCameFrom() throws IOException {
        Path source = einbau("unveraendert");
        try (JtSnapshot snapshot = PlmxmlFile.open(source)) {
            SceneSession session = SceneSession.of(snapshot);
            Path target = scratchDir.resolve("unveraendert-neu.plmxml");
            PlmxmlSceneWriter.Result result = PlmxmlSceneWriter.writeSession(session, target);

            assertTrue(result.geometry().isEmpty(),
                    "nothing was edited, so no geometry file was written: " + result.geometry());
            assertTrue(result.complete(), result.skipped().toString());
            assertEquals(3, result.instances(), "the root and its two branches");

            String text = Files.readString(target);
            assertTrue(text.contains("location=\"" + EXAMPLE_JT + "\""),
                    "the branch still names the file it read");
            assertTrue(text.contains("<CompoundRep id="),
                    "a compound element names its identifier first so it fits on one line");

            try (JtSnapshot again = PlmxmlFile.open(target)) {
                assertEquals(1, again.roots().size());
                NodeHandle root = again.root();
                assertEquals("Baugruppe", root.name());
                List<NodeHandle> placed = again.children(root.id());
                assertEquals(List.of("Block A", "Block B"), placed.stream().map(NodeHandle::name).toList());
                assertEquals("A1234567", placed.get(0).attributes().get("partNumber"));
                assertEquals("1001", placed.get(0).attributes().get("uid"));
                assertTrue(placed.get(1).attributes().isEmpty(), "Block B carried nothing");
                assertEquals(250f, placed.get(1).localTransform().m03(), 1e-5f);
                assertEquals(40f, placed.get(1).localTransform().m23(), 1e-5f);
                assertTrue(again.geometryCount() >= 2, "both branches still name geometry");
                for (NodeHandle node : again.nodes()) {
                    if (node.kind() == NodeKind.SHAPE) {
                        assertEquals(EXAMPLE_JT.toString(), node.attributes().get(PlmxmlFile.SOURCE_ATTRIBUTE));
                    }
                }
            }
        }
    }

    @Test
    void aMovedBranchGetsAGeometryFileOfItsOwn() throws IOException {
        Path source = einbau("verschoben");
        try (JtSnapshot snapshot = PlmxmlFile.open(source)) {
            SceneSession session = SceneSession.of(snapshot);
            SceneSession.SceneNode first = session.roots().get(0).children().get(0);
            List<SceneSession.SceneNode> shapes = shapesOf(first);
            assertFalse(shapes.isEmpty(), "the fixture hangs geometry off the part below the branch");
            session.setTransform(shapes.get(0).id(), Matrix4x4f.translation(10f, 0f, 0f));

            Path target = scratchDir.resolve("verschoben-neu.plmxml");
            PlmxmlSceneWriter.Result result = PlmxmlSceneWriter.writeSession(session, target);

            assertEquals(1, result.geometry().size(), result.geometry().toString());
            Path minted = result.geometry().get(0);
            assertTrue(Files.exists(minted), "the edited branch got a file of its own");
            assertTrue(minted.getParent().equals(target.getParent()), "it sits next to the structure file");
            assertTrue(minted.getFileName().toString().contains("Block_A"), minted.getFileName().toString());
            assertTrue(result.complete(), result.skipped().toString());

            String text = Files.readString(target);
            assertTrue(text.contains("location=\"" + minted.getFileName() + "\""),
                    "the structure file names the new file by its bare name");
            assertTrue(text.contains("location=\"" + EXAMPLE_JT + "\""),
                    "the branch that was left alone still names the file it read");

            try (JtSnapshot again = PlmxmlFile.open(target)) {
                List<NodeHandle> placed = again.children(again.root().id());
                assertEquals(List.of("Block A", "Block B"), placed.stream().map(NodeHandle::name).toList());
                assertTrue(again.geometryCount() >= 2, "both branches still name geometry");
                List<String> sources = new ArrayList<>();
                for (NodeHandle node : again.nodes()) {
                    if (node.kind() == NodeKind.SHAPE) {
                        sources.add(node.attributes().get(PlmxmlFile.SOURCE_ATTRIBUTE));
                    }
                }
                assertTrue(sources.contains(EXAMPLE_JT.toString()),
                        "the branch that was left alone kept the old file: " + sources);
                assertTrue(sources.stream().anyMatch(s -> s.endsWith(minted.getFileName().toString())),
                        sources.toString());
            }
        }
    }

    @Test
    void aSceneThatNeverCameFromAStructureFileWritesItsGeometry() throws IOException {
        Path source = einbau("frisch");
        try (JtSnapshot snapshot = PlmxmlFile.open(source)) {
            SceneSession session = SceneSession.of(snapshot);
            Path target = scratchDir.resolve("frisch-anders.plmxml");
            PlmxmlSceneWriter.Result result = PlmxmlSceneWriter.writeSession(session, target);
            assertTrue(result.geometry().isEmpty(), "nothing edited, so the old files are still good");

            // The same scene written somewhere else still finds its geometry, because the source
            // files are named absolutely.
            Path elsewhere = scratchDir.resolve("anderer-ordner").resolve("kopie.plmxml");
            PlmxmlSceneWriter.Result moved = PlmxmlSceneWriter.writeSession(session, elsewhere);
            assertTrue(moved.geometry().isEmpty(), moved.geometry().toString());
            try (JtSnapshot again = PlmxmlFile.open(elsewhere)) {
                assertTrue(again.geometryCount() >= 2, "the absolute locations still resolve");
            }
        }
    }
}
