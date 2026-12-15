package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.tomusin.voyager.core.export.GltfExporter;
import io.github.tomusin.voyager.core.geometry.MeshView;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.segments.DataSegmentType;
import io.github.tomusin.voyager.utils.SegmentCompression;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Proves that {@link JtSceneWriter} authors a readable JT file for a scene that never came from one.
 *
 * <p>The seed is the committed example fixture pushed through the glTF exporter and back in, which is
 * the only way to get a hub with no JT bytes behind it without a second repository of test files.
 *
 * <p>The reader turns every property atom and late-load atom into a node of its own, so a written file
 * comes back with more nodes and more roots than were planned. The assertions therefore hold to the
 * geometry, the bounds and the hierarchy, never to raw counts.
 */
final class JtSceneWriterTest {

    private static final Path EXAMPLE =
            Path.of("src/main/resources/example_block_jt10.3.jt").toAbsolutePath().normalize();

    /**
     * Written copies live under {@code target} so a memory-mapped read-back cannot block deleting them,
     * exactly as in {@link JtWriterTest}.
     */
    static Path scratchDir;

    @BeforeAll
    static void createScratchDir() throws IOException {
        scratchDir = Path.of("target", "jt-scene-writer-roundtrip").toAbsolutePath();
        Files.createDirectories(scratchDir);
    }

    @AfterAll
    static void clearScratchDir() {
        try (var files = Files.list(scratchDir)) {
            files.forEach(file -> {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException stillMapped) {
                    // The mapping is released when it is garbage collected; the build directory is disposable.
                }
            });
        } catch (IOException missing) {
            // Nothing to clean up.
        }
    }

    /** Exports the fixture to glTF and reads it back, giving a hub with no JT behind it. */
    private static Path importedGlb(String name) throws IOException {
        Path glb = scratchDir.resolve(name + ".glb");
        try (JtSnapshot jt = JtFile.open(EXAMPLE)) {
            GltfExporter.export(SceneSession.of(jt), glb, "finest");
        }
        return glb;
    }

    @Test
    void anImportedSceneRoundTripsThroughAnAuthoredJtFile() throws IOException {
        Path glb = importedGlb("block");
        Path target = scratchDir.resolve("block.jt");
        try (JtSnapshot imported = GltfFile.open(glb)) {
            assertTrue(!imported.isJtBacked(), "the seed must not be JT backed, or this proves nothing");
            JtSceneWriter.Result written = JtSceneWriter.writeSnapshot(imported, target);
            assertTrue(written.complete(), () -> "a mesh was left out: " + written.skipped());
            assertEquals(1, written.shapes(), "the fixture exports one mesh");
            assertTrue(written.bytes() > 0);
        }

        try (JtSnapshot back = JtFile.open(target)) {
            assertEquals(1, back.geometryCount(), "the geometry was not linked back to a node");
            NodeHandle shape = null;
            NodeHandle partition = null;
            for (NodeHandle node : back.nodes()) {
                if (node.hasGeometry()) {
                    shape = node;
                } else if ("PARTITION_NODE".equals(node.nodeType())) {
                    partition = node;
                }
            }
            assertNotNull(shape, "no node carries geometry");
            assertEquals("TRI_STRIP_SET_SHAPE_NODE_ELEMENT", shape.nodeType());
            MeshView mesh = shape.mesh();
            assertEquals(8, mesh.vertexCount(), "the coder stores one coordinate per welded vertex");
            assertEquals(12, mesh.triangleCount() / 3);
            assertEquals(24, mesh.normalCount(), "every corner keeps its authored normal");
            assertEquals(new BoundingBox(0f, 0f, 0f, 100f, 80f, 60f), shape.bounds());

            assertNotNull(partition, "a scene with roots needs a partition to hang them from");
            assertEquals(1, back.children(partition.id()).size(), "the shape node is not under the partition");
            assertTrue(back.segments().stream().anyMatch(row -> row.type() == DataSegmentType.SHAPE_LOD0),
                    "no shape segment in the table of contents");
        }
    }

    /**
     * The names in a written file are minted, not read, so unless they are derived from the scene two
     * exports of it would differ in every GUID and the output could not be diffed.
     */
    @Test
    void writingTheSameSceneTwiceGivesTheSameBytes() throws IOException {
        Path glb = importedGlb("stable");
        Path first = scratchDir.resolve("first.jt");
        Path second = scratchDir.resolve("second.jt");
        try (JtSnapshot imported = GltfFile.open(glb)) {
            JtSceneWriter.writeSnapshot(imported, first);
            JtSceneWriter.writeSnapshot(imported, second);
        }
        assertTrue(ArraysEquals(Files.readAllBytes(first), Files.readAllBytes(second)),
                "two exports of one scene differ");
    }

    private static boolean ArraysEquals(byte[] a, byte[] b) {
        if (a.length != b.length) {
            return false;
        }
        for (int i = 0; i < a.length; i++) {
            if (a[i] != b[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * The viewer saves through a session, whose edits are reversible deltas. A file has no "on top
     * of", so a written file has to carry the baked pose, not the delta.
     */
    @Test
    void aSessionEditIsBakedIntoTheWrittenFile() throws IOException {
        Path glb = importedGlb("edited");
        Path target = scratchDir.resolve("edited.jt");
        try (JtSnapshot imported = GltfFile.open(glb)) {
            SceneSession session = SceneSession.of(imported);
            NodeHandle shape = null;
            for (NodeHandle node : session.snapshot().nodes()) {
                if (node.hasGeometry()) {
                    shape = node;
                }
            }
            assertNotNull(shape);
            session.setTransform(shape.id(), Matrix4x4f.translation(5f, 0f, 0f));
            session.setHidden(imported.roots().get(0).id(), true);
            JtSceneWriter.Result written = JtSceneWriter.writeSnapshot(session, target);
            assertTrue(written.complete(), () -> "a mesh was left out: " + written.skipped());
        }

        try (JtSnapshot back = JtFile.open(target)) {
            NodeHandle shape = null;
            for (NodeHandle node : back.nodes()) {
                if (node.hasGeometry()) {
                    shape = node;
                }
            }
            assertNotNull(shape, "the geometry was lost");
            // A translation sits in m03: the matrix is stored column-major, so the shift is the
            // thirteenth slot, not the fourth.
            assertEquals(5f, shape.localTransform().m03(), 1e-5f, "the moved node did not come back moved");
            assertTrue(!shape.visible(), "the hidden root did not come back hidden");
        }
    }

    @Test
    void aMissingSceneOrTargetIsRefused() throws IOException {
        Path glb = importedGlb("empty");
        try (JtSnapshot imported = GltfFile.open(glb)) {
            assertThrows(IOException.class, () -> JtSceneWriter.writeSnapshot(imported, null));
            assertThrows(IOException.class, () -> JtSceneWriter.writeSnapshot((JtSnapshot) null,
                    scratchDir.resolve("never.jt")));
        }
    }

    /**
     * The reader inspects the last five bytes of the 80 byte version banner and reports a file as
     * possibly corrupted when they are not the terminator the format asks for. A short banner still
     * reads, so only a check against the bytes in the file catches it.
     */
    @Test
    void theWrittenBannerEndsWithTheTerminatorTheReaderExpects() throws IOException {
        Path glb = importedGlb("banner");
        Path target = scratchDir.resolve("banner.jt");
        try (JtSnapshot imported = GltfFile.open(glb)) {
            JtSceneWriter.writeSnapshot(imported, target);
        }
        byte[] head = Files.readAllBytes(target);
        assertEquals(80, JtSceneWriter.BANNER_BYTES, "the banner must fill the region the reader checks");
        assertEquals((byte) ' ', head[75]);
        assertEquals((byte) '\n', head[76]);
        assertEquals((byte) '\r', head[77]);
        assertEquals((byte) '\n', head[78]);
        assertEquals((byte) ' ', head[79]);
    }

    /**
     * The editor path keeps the original bytes for a mesh the coder cannot hold; an authored file has
     * nothing to fall back on, so a refusal has to be visible in the result rather than silently
     * shrinking the scene.
     */
    @Test
    void aRefusedMeshIsReportedRatherThanDropped() throws IOException {
        Path glb = importedGlb("reported");
        try (JtSnapshot imported = GltfFile.open(glb)) {
            JtSceneWriter.Result written = JtSceneWriter.writeSnapshot(imported,
                    scratchDir.resolve("reported.jt"));
            List<String> skipped = written.skipped();
            assertEquals(written.complete(), skipped.isEmpty());
            for (String refusal : skipped) {
                assertTrue(refusal.contains(":"), "a refusal should name the node it refused: " + refusal);
            }
        }
    }

    /**
     * The banner is a gate, not a label. The reference reader's JT 10.x loader parses 10.4, 10.5 and 10.6
     * and refuses a file whose banner names anything from 10.0 through 10.3 outright, before it looks at
     * a single segment, so the version token has to be checked in the bytes.
     */
    @Test
    void theWrittenBannerNamesAVersionTheReferenceReaderAccepts() throws IOException {
        Path glb = importedGlb("version");
        Path target = scratchDir.resolve("version.jt");
        try (JtSnapshot imported = GltfFile.open(glb)) {
            JtSceneWriter.writeSnapshot(imported, target);
        }
        String banner = new String(Files.readAllBytes(target), 0, JtSceneWriter.BANNER_BYTES,
                java.nio.charset.StandardCharsets.US_ASCII);
        assertTrue(banner.startsWith("Version 10."), "the banner does not name a 10.x file: " + banner);
        int minor = banner.charAt("Version 10.".length()) - '0';
        assertTrue(minor >= 4 && minor <= 6,
                "the reference reader refuses a 10." + minor + " banner: " + banner);
    }

    /**
     * The header's GUID is not an identity for the file. The format names the field the LSG segment ID
     * and a reader uses it with the table of contents to find the scene graph, so it has to be the
     * scene graph segment's GUID verbatim. A file whose header names any other GUID - even one present
     * in the table - is unreadable to the reference loader.
     */
    @Test
    void theHeaderNamesTheSceneGraphSegmentGuid() throws IOException {
        Path glb = importedGlb("header-guid");
        Path target = scratchDir.resolve("header-guid.jt");
        try (JtSnapshot imported = GltfFile.open(glb)) {
            JtSceneWriter.writeSnapshot(imported, target);
        }
        byte[] file = Files.readAllBytes(target);
        ByteBuffer head = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(JtSceneWriter.TOC_OFFSET, head.getLong(JtSceneWriter.TOC_OFFSET_FIELD),
                "the table of contents is not where the header says it is");

        int rows = head.getInt(JtSceneWriter.TOC_OFFSET);
        assertTrue(rows > 0);
        String headerGuid = guidAt(file, JtSceneWriter.GUID_OFFSET);
        List<String> listed = new ArrayList<>();
        int lsgRow = -1;
        for (int i = 0; i < rows; i++) {
            int row = JtSceneWriter.TOC_OFFSET + 4 + i * JtSceneWriter.TOC_ROW;
            listed.add(guidAt(file, row));
            if (typeIdOfRow(head, row) == DataSegmentType.LOGICAL_SCENE_GRAPH.getTypeId()) {
                lsgRow = i;
            }
        }
        assertTrue(lsgRow >= 0, "no scene graph row in the table of contents");
        assertEquals(listed.get(lsgRow), headerGuid,
                "the header names a GUID that is not the scene graph segment's");
    }

    /**
     * A segment declares its length in the table of contents. One byte off and a reader either stops
     * short of the payload or runs into the next segment.
     */
    @Test
    void everySegmentDeclaresTheLengthItActuallyHas() throws IOException {
        Path glb = importedGlb("seglen");
        Path target = scratchDir.resolve("seglen.jt");
        try (JtSnapshot imported = GltfFile.open(glb)) {
            JtSceneWriter.writeSnapshot(imported, target);
        }
        byte[] file = Files.readAllBytes(target);
        ByteBuffer head = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN);
        int rows = head.getInt(JtSceneWriter.TOC_OFFSET);
        long end = file.length;
        for (int i = 0; i < rows; i++) {
            int row = JtSceneWriter.TOC_OFFSET + 4 + i * JtSceneWriter.TOC_ROW;
            long offset = head.getLong(row + 16);
            int declared = head.getInt(row + 24);
            assertTrue(offset + declared <= end, "segment " + i + " runs past the end of the file");
            if (typeIdOfRow(head, row) != DataSegmentType.LOGICAL_SCENE_GRAPH.getTypeId()) {
                continue;
            }
            ByteBuffer segment = ByteBuffer.wrap(Arrays.copyOfRange(file, (int) offset, (int) offset + declared))
                    .order(ByteOrder.LITTLE_ENDIAN);
            assertEquals(declared, segment.getInt(20),
                    "the scene graph segment declares " + segment.getInt(20) + " but is " + declared);
        }
    }

    /**
     * The scene graph is a walk of fixed-length elements ended by a signifier. If the declared lengths
     * do not line up, a reader either loses elements or reads garbage, and nothing in Voyager's own
     * reader complains because it stops at the first signifier it finds.
     */
    @Test
    void theSceneGraphElementsWalkWithNoSlack() throws IOException {
        Lsg lsg = sceneGraphOf(write("walk"));
        assertTrue(lsg.elements.size() > 1, "the scene graph holds no elements");
        Set<Integer> ids = new HashSet<>();
        for (Element element : lsg.elements) {
            assertTrue(ids.add(element.objectId), "object id " + element.objectId + " is used twice");
        }
        assertEquals(lsg.rowOwners.length, distinctOwners(lsg.rowOwners).length,
                "an element got more than one property-table row");
    }

    private static int[] distinctOwners(int[] owners) {
        return Arrays.stream(owners).distinct().toArray();
    }

    /**
     * The root has to be the first element in the list. Transposing two elements further down the list
     * is tolerated; moving the root off the front is not.
     */
    @Test
    void theRootElementIsTheFirstElement() throws IOException {
        Path target = write("rootfirst");
        Lsg lsg = sceneGraphOf(target);
        try (JtSnapshot back = JtFile.open(target)) {
            int rootObjectId = back.roots().get(0).objectId();
            assertEquals(rootObjectId, lsg.elements.get(0).objectId,
                    "the first element is not the root of the scene");
        }
    }

    /**
     * Only the three node base types can hold a place in the graph. Naming a property atom's object id
     * in a child list leaves a reader resolving a child that is not a node, which the reference loader
     * refuses.
     */
    @Test
    void noChildListNamesAnAtom() throws IOException {
        Lsg lsg = sceneGraphOf(write("children"));
        Set<Integer> nodeIds = new HashSet<>();
        for (Element element : lsg.elements) {
            if (element.isNode()) {
                nodeIds.add(element.objectId);
            }
        }
        for (Element element : lsg.elements) {
            for (int child : element.childIds) {
                assertTrue(nodeIds.contains(child), "element " + element.objectId + " names child " + child
                        + ", which is not a node element");
                assertTrue(child != element.objectId, "element " + element.objectId + " is its own child");
            }
        }
    }

    /**
     * The reader makes a node out of every element record it parses, property atoms included, so a hub
     * read from a JT file holds atoms hung off the node that owns their properties. Writing them back as
     * graph nodes duplicates every property in the file and is what made an authored file unreadable.
     */
    @Test
    void aPropertyAtomFromAReadJtFileIsNotWrittenAsAGraphNode() throws IOException {
        Path source = Path.of("src/main/resources/example_block_jt10.3.jt").toAbsolutePath().normalize();
        Path target = scratchDir.resolve("jt-backed-children.jt");
        try (JtSnapshot jt = JtFile.open(source)) {
            long atomsInHub = 0;
            for (NodeHandle node : jt.nodes()) {
                if (node.kind() == NodeKind.ATTRIBUTE) {
                    atomsInHub++;
                }
            }
            assertTrue(atomsInHub > 0, "the seed holds no property atoms, so this proves nothing");
            JtSceneWriter.writeSnapshot(jt, target);
        }
        Lsg lsg = sceneGraphOf(target);
        Set<Integer> atomIds = new HashSet<>();
        for (Element element : lsg.elements) {
            if (!element.isNode()) {
                atomIds.add(element.objectId);
            }
        }
        for (Element element : lsg.elements) {
            for (int child : element.childIds) {
                assertTrue(!atomIds.contains(child),
                        "a child list names the atom " + child);
            }
        }
    }

    /**
     * A property-table row belongs to a node or an attribute. The format describes the row's first word
     * as the object id of the element the properties belong to, and the atoms named by its values are
     * properties of that element rather than elements with properties of their own.
     */
    @Test
    void everyPropertyTableRowIsOwnedByANode() throws IOException {
        Lsg lsg = sceneGraphOf(write("rows"));
        Map<Integer, Element> byId = new HashMap<>();
        for (Element element : lsg.elements) {
            byId.put(element.objectId, element);
        }
        Map<Integer, Integer> rowsPerOwner = new HashMap<>();
        for (int owner : lsg.rowOwners) {
            Element element = byId.get(owner);
            assertTrue(element != null && element.isNode(),
                    "property-table row owned by " + owner + ", which is not a node element");
            assertEquals(1, rowsPerOwner.merge(owner, 1, Integer::sum),
                    "element " + owner + " has more than one property-table row");
        }
        assertTrue(lsg.rowOwners.length > 0, "the file carries no property table rows");
    }

    /**
     * An instance names exactly one child, and never itself or one of its ancestors: a cycle sends a
     * reader into infinite recursion. The hub resolves an instance through a separate link, so a
     * writer that only walks the child list drops the target and leaves -1 behind. The seed is the JT
     * fixture, which is the only one of the two that holds an instance.
     */
    @Test
    void anInstanceNamesTheNodeItProxies() throws IOException {
        Path target = scratchDir.resolve("instance.jt");
        try (JtSnapshot jt = JtFile.open(EXAMPLE)) {
            JtSceneWriter.writeSnapshot(jt, target);
        }
        Lsg lsg = sceneGraphOf(target);
        List<Element> instances = new ArrayList<>();
        for (Element element : lsg.elements) {
            if (element.baseType == BASE_TYPE_INSTANCE) {
                instances.add(element);
            }
        }
        assertFalse(instances.isEmpty(), "the seed scene has no instances, so this proves nothing");
        Set<Integer> nodeIds = new HashSet<>();
        for (Element element : lsg.elements) {
            if (element.isNode()) {
                nodeIds.add(element.objectId);
            }
        }
        for (Element instance : instances) {
            assertEquals(1, instance.childIds.length,
                    "instance " + instance.objectId + " names " + instance.childIds.length + " children");
            int child = instance.childIds[0];
            assertTrue(nodeIds.contains(child),
                    "instance " + instance.objectId + " names child " + child + ", which is not a node");
        }
        try (JtSnapshot back = JtFile.open(target)) {
            for (NodeHandle node : back.nodes()) {
                if (!node.isInstance()) {
                    continue;
                }
                assertNotNull(node.instanceTarget(),
                        "instance " + node.objectId() + " came back with nothing to proxy");
                assertTrue(node.instanceTarget().objectId() != node.objectId(),
                        "an instance proxies itself");
            }
        }
    }

    /**
     * A property atom carries two version bytes, one in the base property atom data and one as the
     * atom's own. A reader of a 10.x file expects both to be 2; either one at 1 makes it refuse the
     * file.
     */
    @Test
    void everyPropertyAtomCarriesVersionTwo() throws IOException {
        Lsg lsg = sceneGraphOf(write("atomver"));
        int atoms = 0;
        for (Element element : lsg.elements) {
            if (element.baseType != BASE_TYPE_ATOM && element.baseType != BASE_TYPE_LATE_LOAD) {
                continue;
            }
            atoms++;
            assertEquals(ELEMENT_VERSION, element.atomVersion,
                    "atom " + element.objectId + " declares base property atom version " + element.atomVersion);
            assertEquals(ELEMENT_VERSION, element.ownVersion,
                    "atom " + element.objectId + " declares its own version " + element.ownVersion);
        }
        assertTrue(atoms > 0, "the file holds no property atoms");
    }

    /**
     * A table of contents that names nothing but the scene graph is refused outright, whatever the
     * rest of the file holds, so an authored file always carries the info segment as well. It is the
     * segment the format added in 10.5 to say which system wrote the file, and it sits outside the
     * object-id namespace, so adding it cannot disturb the scene graph.
     */
    @Test
    void theTableOfContentsNamesASegmentBesidesTheSceneGraph() throws IOException {
        Path target = write("infoseg");
        byte[] bytes = Files.readAllBytes(target);
        ByteBuffer head = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int rows = head.getInt(JtSceneWriter.TOC_OFFSET);

        int sceneGraphs = 0;
        int infoSegments = 0;
        String lsgGuid = null;
        String infoGuid = null;
        int infoRow = -1;
        for (int i = 0; i < rows; i++) {
            int row = JtSceneWriter.TOC_OFFSET + 4 + i * JtSceneWriter.TOC_ROW;
            int typeId = typeIdOfRow(head, row);
            if (typeId == DataSegmentType.LOGICAL_SCENE_GRAPH.getTypeId()) {
                sceneGraphs++;
                lsgGuid = guidAt(bytes, row);
            } else if (typeId == DataSegmentType.INFO_SEGMENT.getTypeId()) {
                infoSegments++;
                infoGuid = guidAt(bytes, row);
                infoRow = row;
            }
        }
        assertEquals(1, sceneGraphs, "the file must hold exactly one scene graph");
        assertEquals(1, infoSegments, "a file whose only segment is the scene graph is unreadable");
        assertNotNull(infoGuid);
        assertFalse(lsgGuid.equals(infoGuid), "the info segment needs a GUID of its own");

        // The reader has to be able to frame it: type 31 stores a compression envelope.
        assertTrue(DataSegmentType.hasCompressionEnvelope(DataSegmentType.INFO_SEGMENT.getTypeId()),
                "the reader would take the envelope bytes of the info segment as its payload");
        int offset = (int) head.getLong(infoRow + 16);
        int length = head.getInt(infoRow + 24);
        byte[] payload = SegmentCompression.readSegmentPayload(
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN), offset, length,
                DataSegmentType.INFO_SEGMENT.getTypeId());
        assertNotNull(payload, "the info segment does not decompress");
        assertTrue(contains(payload,
                        JtSceneWriter.ORIGINATOR_PROPERTY.getBytes(java.nio.charset.StandardCharsets.UTF_16LE)),
                "no originator in the info segment");
        assertTrue(contains(payload, JtSceneWriter.ORIGINATOR_VALUE.getBytes(java.nio.charset.StandardCharsets.UTF_16LE)),
                "no originator in the info segment");
    }

    /** True when {@code needle} appears in {@code haystack}. */
    private static boolean contains(byte[] haystack, byte[] needle) {
        outer: for (int at = 0; at + needle.length <= haystack.length; at++) {
            for (int i = 0; i < needle.length; i++) {
                if (haystack[at + i] != needle[i]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    /** Writes the imported fixture and returns the file. */
    private static Path write(String name) throws IOException {
        Path target = scratchDir.resolve(name + ".jt");
        try (JtSnapshot imported = GltfFile.open(importedGlb(name))) {
            JtSceneWriter.writeSnapshot(imported, target);
        }
        return target;
    }

    // --- the byte-level reader the tests above share -------------------------------------------
    // Voyager's own reader resolves references through a map that holds every element record, so it
    // cannot see the difference between a node and an atom. These tests need to look at the bytes.

    private static final int BASE_TYPE_NODE = 1;
    private static final int BASE_TYPE_SHAPE_NODE = 2;
    private static final int BASE_TYPE_INSTANCE = 0;
    private static final int BASE_TYPE_ATOM = 5;
    private static final int BASE_TYPE_LATE_LOAD = 8;
    private static final int ELEMENT_VERSION = 2;
    private static final int SIGNIFIER_BYTES = 20;

    /** One element of the scene graph, as the bytes describe it. */
    private record Element(int baseType, int objectId, int[] childIds, int atomVersion, int ownVersion) {

        boolean isNode() {
            return baseType == BASE_TYPE_NODE || baseType == BASE_TYPE_SHAPE_NODE
                    || baseType == BASE_TYPE_INSTANCE;
        }
    }

    /** The elements of the scene graph and the object ids that own a property row. */
    private record Lsg(List<Element> elements, int[] rowOwners, int payloadLength) {
    }

    private static Lsg sceneGraphOf(Path file) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        ByteBuffer head = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int rows = head.getInt(JtSceneWriter.TOC_OFFSET);
        int lsgRow = -1;
        for (int i = 0; i < rows; i++) {
            int row = JtSceneWriter.TOC_OFFSET + 4 + i * JtSceneWriter.TOC_ROW;
            if (typeIdOfRow(head, row) == DataSegmentType.LOGICAL_SCENE_GRAPH.getTypeId()) {
                lsgRow = row;
            }
        }
        assertTrue(lsgRow >= 0, "no scene graph segment in the table of contents");
        int offset = (int) head.getLong(lsgRow + 16);
        int length = head.getInt(lsgRow + 24);
        byte[] segmentBytes = Arrays.copyOfRange(bytes, offset, offset + length);
        ByteBuffer segment = ByteBuffer.wrap(segmentBytes).order(ByteOrder.LITTLE_ENDIAN);
        int packedLength = segment.getInt(28) - 1;
        byte[] packed = Arrays.copyOfRange(segmentBytes, JtSceneWriter.COMPRESSION_ENVELOPE,
                JtSceneWriter.COMPRESSION_ENVELOPE + packedLength);
        byte[] payload = SegmentCompression.inflate(packed);

        Section first = walk(payload, 0);
        Section second = isSignifier(payload, first.mark + SIGNIFIER_BYTES)
                ? new Section(List.of(), first.mark + SIGNIFIER_BYTES)
                : walk(payload, first.mark + SIGNIFIER_BYTES);
        int table = second.mark + SIGNIFIER_BYTES;

        List<Element> elements = new ArrayList<>(first.elements);
        elements.addAll(second.elements);
        return new Lsg(elements, propertyRowOwners(payload, table), payload.length);
    }

    /** One section of the element list: its elements and the offset of its closing signifier. */
    private record Section(List<Element> elements, int mark) {
    }

    /** Reads elements until the end-of-elements signifier. */
    private static Section walk(byte[] payload, int start) {
        List<Element> into = new ArrayList<>();
        ByteBuffer buffer = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
        int at = start;
        while (!isSignifier(payload, at)) {
            int declared = buffer.getInt(at);
            int baseType = payload[at + 20];
            int objectId = buffer.getInt(at + 21);
            int attributeCount = buffer.getInt(at + 30);
            int[] childIds = new int[0];
            int atomVersion = 0;
            int ownVersion = 0;
            if (baseType == BASE_TYPE_ATOM || baseType == BASE_TYPE_LATE_LOAD) {
                atomVersion = payload[at + 25];
                ownVersion = payload[at + 30];
            } else if (baseType == BASE_TYPE_INSTANCE) {
                childIds = new int[] { buffer.getInt(at + 35 + 4 * attributeCount) };
            } else if (baseType == BASE_TYPE_NODE) {
                int count = buffer.getInt(at + 35 + 4 * attributeCount);
                childIds = new int[count];
                for (int i = 0; i < count; i++) {
                    childIds[i] = buffer.getInt(at + 39 + 4 * attributeCount + 4 * i);
                }
            }
            into.add(new Element(baseType, objectId, childIds, atomVersion, ownVersion));
            at += declared + 4;
            assertTrue(at <= payload.length, "an element runs past the end of the scene graph payload");
        }
        return new Section(into, at);
    }

    /** The end-of-elements signifier: a 16 followed by sixteen 0xFF bytes. */
    private static boolean isSignifier(byte[] payload, int at) {
        if (at + SIGNIFIER_BYTES > payload.length
                || ByteBuffer.wrap(payload, at, 4).order(ByteOrder.LITTLE_ENDIAN).getInt() != 16) {
            return false;
        }
        for (int i = 0; i < 16; i++) {
            if (payload[at + 4 + i] != (byte) 0xFF) {
                return false;
            }
        }
        return true;
    }

    /** The object id that opens each property-table row. */
    private static int[] propertyRowOwners(byte[] payload, int start) {
        ByteBuffer buffer = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
        int count = buffer.getInt(start + 2);
        List<Integer> owners = new ArrayList<>();
        int at = start + 6;
        for (int i = 0; i < count && at + 4 <= payload.length; i++) {
            owners.add(buffer.getInt(at));
            at += 4;
            while (at + 4 <= payload.length) {
                int key = buffer.getInt(at);
                at += 4;
                if (key == 0) {
                    break;
                }
                at += 4;
            }
        }
        return owners.stream().mapToInt(Integer::intValue).toArray();
    }

    private static String guidAt(byte[] bytes, int at) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 16; i++) {
            text.append(String.format("%02x", bytes[at + i] & 0xFF));
        }
        return text.toString();
    }

    private static int typeIdOfRow(ByteBuffer head, int row) {
        return head.getInt(row + 28) >>> 24;
    }
}
