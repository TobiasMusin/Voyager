package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import io.github.tomusin.voyager.core.export.GltfExporter;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.fileRecords.FileHeaderRecord;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Proves that {@link JtWriter} reproduces files that Voyager reads back as the very same snapshot.
 *
 * <p>The oracle is {@link GoldenSnapshotTest#takeSnapshot(Path)}, the same full structural description the
 * golden file stores, so a round trip that drifts in <em>any</em> modelled fact (nodes, geometry hashes,
 * bounds, transforms, visibility, metadata, PMI) fails, not only one that changes bytes.
 *
 * <p>Fixture paths come from {@code -Dvoyager.fixtures} exactly as the golden test resolves them; nothing in
 * this class knows where they live.
 */
final class JtWriterTest {

    /**
     * Written copies live under {@code target}, not in a JUnit temporary directory: a file that was memory
     * mapped stays locked until the mapping is garbage collected, and JUnit fails the whole class when it
     * cannot delete its directory. Leftovers here are harmless build output.
     */
    static Path scratchDir;

    @BeforeAll
    static void createScratchDir() throws IOException {
        scratchDir = Path.of("target", "jt-writer-roundtrip").toAbsolutePath();
        Files.createDirectories(scratchDir);
    }

    @AfterAll
    static void clearScratchDir() {
        try (Stream<Path> files = Files.list(scratchDir)) {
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

    /** A file whose header, table of contents and every segment byte must come back identical. */
    @Test
    void writtenFileIsByteIdenticalToTheSource() throws IOException {
        for (Path fixture : GoldenSnapshotTest.resolveFixtures()) {
            Path written = writeCopy(fixture, false);
            try {
                long mismatch = Files.mismatch(fixture, written);
                if (mismatch >= 0) {
                    fail("Byte drift at offset " + mismatch + " for " + GoldenSnapshotTest.fixtureKey(fixture));
                }
            } finally {
                deleteQuietly(written);
            }
        }
    }

    /** The structural oracle: re-reading the written file must yield the same snapshot as the source. */
    @Test
    void roundTripPreservesEveryModelledFact() throws IOException {
        for (Path fixture : GoldenSnapshotTest.resolveFixtures()) {
            String key = GoldenSnapshotTest.fixtureKey(fixture);
            GoldenSnapshotTest.Snapshot expected = GoldenSnapshotTest.takeSnapshot(fixture);
            Path written = writeCopy(fixture, false);
            try {
                GoldenSnapshotTest.Snapshot actual = GoldenSnapshotTest.takeSnapshot(written);
                assertEquals(expected, actual, () -> "Round-trip drift for " + key);
            } finally {
                deleteQuietly(written);
            }
        }
    }

    /**
     * The roadmap gate: a written file must not raise any diagnostic the source did not already raise, so
     * nothing that parsed before stops parsing afterwards.
     */
    @Test
    void roundTripIntroducesNoNewDiagnostics() throws IOException {
        for (Path fixture : GoldenSnapshotTest.resolveFixtures()) {
            String key = GoldenSnapshotTest.fixtureKey(fixture);
            Set<String> expected = diagnosticKeys(fixture);
            Path written = writeCopy(fixture, false);
            try {
                Set<String> added = new HashSet<>(diagnosticKeys(written));
                added.removeAll(expected);
                assertTrue(added.isEmpty(), () -> "New diagnostics for " + key + ": " + added);
            } finally {
                deleteQuietly(written);
            }
        }
    }

    /**
     * The repair mode: laying the segments out back to back in table-of-contents order must still read back as
     * the same snapshot, even though the offsets recorded in the file change.
     */
    @Test
    void recomputedOffsetsStillRoundTrip() throws IOException {
        for (Path fixture : GoldenSnapshotTest.resolveFixtures()) {
            String key = GoldenSnapshotTest.fixtureKey(fixture);
            GoldenSnapshotTest.Snapshot expected = GoldenSnapshotTest.takeSnapshot(fixture);
            Path written = writeCopy(fixture, true);
            try {
                GoldenSnapshotTest.Snapshot actual = GoldenSnapshotTest.takeSnapshot(written);
                assertEquals(expected, actual, () -> "Drift after recomputing offsets for " + key);
            } finally {
                deleteQuietly(written);
            }
        }
    }

    /**
     * The layout the writer promises in repair mode: prefix, table of contents, then the segments back to back
     * with no padding, so the file ends exactly where the last segment ends.
     */
    @Test
    void recomputedLayoutIsContiguousAndEndsWithTheLastSegment() throws IOException {
        for (Path fixture : GoldenSnapshotTest.resolveFixtures()) {
            String key = GoldenSnapshotTest.fixtureKey(fixture);
            Path written = writeCopy(fixture, true);
            try (JtSnapshot snapshot = JtFile.open(written)) {
                boolean version10OrUp = snapshot.fileHeader().version10OrUp();
                long tableOfContentsOffset = version10OrUp ? 109 : 105;
                int rowLength = version10OrUp ? 32 : 28;
                long expected = tableOfContentsOffset + 4L + snapshot.segments().size() * (long) rowLength;
                for (SegmentInfo segment : snapshot.segments()) {
                    assertEquals(expected, segment.offset(), () -> "Gap before " + segment.guid() + " in " + key);
                    expected += segment.length();
                }
                assertEquals(expected, Files.size(written), () -> "Trailing bytes in " + key);
            } finally {
                deleteQuietly(written);
            }
        }
    }

    /** The header and table of contents must address bytes that are really there. */
    @Test
    void writtenOffsetsStayInsideTheFile() throws IOException {
        for (Path fixture : GoldenSnapshotTest.resolveFixtures()) {
            String key = GoldenSnapshotTest.fixtureKey(fixture);
            Path written = writeCopy(fixture, false);
            try (JtSnapshot snapshot = JtFile.open(written)) {
                long fileSize = Files.size(written);
                for (SegmentInfo segment : snapshot.segments()) {
                    assertTrue(segment.offset() >= 0 && segment.offset() + segment.length() <= fileSize,
                            () -> "Segment " + segment.guid() + " range [" + segment.offset() + ", "
                                    + (segment.offset() + segment.length()) + ") outside " + fileSize
                                    + " bytes of " + key);
                }
                long tableOfContentsEnd = snapshot.fileHeader().tocOffset() + 4L
                        + snapshot.segments().size() * (snapshot.fileHeader().version10OrUp() ? 32L : 28L);
                assertTrue(tableOfContentsEnd <= fileSize, () -> "Table of contents overruns " + key);
            } finally {
                deleteQuietly(written);
            }
        }
    }

    /** A GUID written by the writer must read back as the GUID the reader would have printed. */
    @Test
    void guidRoundTripsInBothByteOrders() {
        Set<String> guids = ReadFromBufferUtils.formatGUIDs();
        assertFalse(guids.isEmpty(), "no known GUIDs to test with");
        for (ByteOrder order : List.of(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            for (String guid : guids) {
                byte[] target = new byte[16];
                JtWriter.writeGuid(target, 0, guid, order);
                ByteBuffer buffer = ByteBuffer.wrap(target).order(order);
                assertEquals(guid.toUpperCase(java.util.Locale.ROOT),
                        ReadFromBufferUtils.getGUID(buffer, 0),
                        () -> "GUID drift for " + guid + " in " + order);
            }
        }
    }

    /** A GUID written at an offset must not disturb the bytes around it. */
    @Test
    void guidWriteIsConfinedToItsSixteenBytes() {
        byte[] target = new byte[24];
        Arrays.fill(target, (byte) 0x5A);
        JtWriter.writeGuid(target, 4, "{12345678-1234-5678-9A-BC-DE-F0-12-34-56-78}",
                ByteOrder.LITTLE_ENDIAN);        for (int i = 0; i < 4; i++) {
            assertEquals((byte) 0x5A, target[i], "overwrote bytes before the GUID");
            assertEquals((byte) 0x5A, target[i + 20], "overwrote bytes after the GUID");
        }
    }

    /** A malformed GUID is a clear error, not a corrupt file. */
    @Test
    void malformedGuidIsRejected() {
        byte[] target = new byte[16];
        for (String bad : List.of("not-a-guid", "{12345678-1234-5678-9A-BC-DE-F0-12-34-56-78-9A-EXTRA}",
                "{ZZZZZZZZ-1234-5678-9A-BC-DE-F0-12-34-56-78-9A}",
                "{12345678-1234-5678-9A-BC-DE-F0-12-34-56-789A}")) {
            try {
                JtWriter.writeGuid(target, 0, bad, ByteOrder.LITTLE_ENDIAN);
                fail("accepted " + bad);
            } catch (JtParseException expected) {
                assertTrue(expected.getMessage().startsWith("Malformed GUID"), expected.getMessage());
            }
        }
    }

    /** The committed 9.5 file exercises the pre-10.0 prefix and table-of-contents row widths. */
    @Test
    void preTenZeroPrefixAndRowsRoundTrip() throws IOException {
        Path fixture = Path.of("src/main/resources/9.5/CoffeeMaker.jt").toAbsolutePath().normalize();
        assertTrue(Files.isRegularFile(fixture), () -> "missing in-repo fixture " + fixture);
        long tableOfContentsOffset;
        int segmentCount;
        try (JtSnapshot snapshot = JtFile.open(fixture)) {
            FileHeaderRecord header = snapshot.fileHeader();
            assertFalse(header.version10OrUp(), () -> "expected a pre-10.0 file, got " + header.version());
            tableOfContentsOffset = header.tocOffset();
            segmentCount = snapshot.segments().size();
        }
        Path written = writeCopy(fixture, false);
        try {
            assertEquals(-1, Files.mismatch(fixture, written), "9.5 file is not byte-identical after a round trip");
            byte[] prefix = new byte[(int) tableOfContentsOffset];
            try (FileChannel channel = FileChannel.open(written, StandardOpenOption.READ)) {
                ByteBuffer buffer = channel.map(FileChannel.MapMode.READ_ONLY, 0, tableOfContentsOffset);
                buffer.get(prefix);
            }
            assertEquals((byte) 0, prefix[80], "byte order flag should mark little-endian");
            ByteBuffer littleEndian = ByteBuffer.wrap(prefix).order(ByteOrder.LITTLE_ENDIAN);
            assertEquals(tableOfContentsOffset, Integer.toUnsignedLong(littleEndian.getInt(85)),
                    "the pre-10.0 offset field should address the table of contents");
            assertEquals(tableOfContentsOffset + 4L + segmentCount * 28L, lowestSegmentOffsetOf(written),
                    "pre-10.0 table of contents rows should be 28 bytes wide");
        } finally {
            deleteQuietly(written);
        }
    }

    /** A written file is just a file: the ordinary reading pipeline accepts it and finds its scene graph. */
    @Test
    void writtenFileOpensLikeAnyFile() throws IOException {
        Path fixture = Path.of("src/main/resources/example_block_jt10.3.jt").toAbsolutePath().normalize();
        Path written = scratchDir.resolve("written.jt");
        try (JtSnapshot snapshot = JtFile.open(fixture)) {
            JtWriter.write(snapshot, written);
        }
        JtReader reader = new JtReader();
        reader.startReading(written);
        assertNotNull(reader.getFileHeaderRecord());
        assertFalse(reader.getNodeMap().isEmpty(), "the written file lost its scene nodes");
    }

    /**
     * A snapshot built by importing a glTF has no JT segments behind it, so there is nothing to reproduce.
     * The writer has to say so rather than emit a hollow file.
     */
    @Test
    void importedSnapshotIsRefused() throws IOException {
        Path source = Path.of("src/main/resources/example_block_jt10.3.jt").toAbsolutePath().normalize();
        Path glb = scratchDir.resolve("imported.glb");
        try (JtSnapshot jt = JtFile.open(source)) {
            GltfExporter.export(SceneSession.of(jt), glb, "finest");
        }
        Path target = scratchDir.resolve("refused.jt");
        try (JtSnapshot imported = GltfFile.open(glb)) {
            assertFalse(imported.isJtBacked(), "an imported snapshot must not claim to be JT backed");
            JtParseException refused = assertThrows(JtParseException.class,
                    () -> JtWriter.write(imported, target));
            assertTrue(refused.getMessage().contains("was imported"),
                    "the refusal should explain itself, but said: " + refused.getMessage());
        } finally {
            deleteQuietly(glb);
        }
        assertFalse(Files.exists(target), "a refused write still produced a file");
    }

    /**
     * The hub export path: rebuilding the logical scene graph from the hub's own tables must still read
     * back as the same snapshot, so synthesis loses nothing the reader could see in the source.
     */
    @Test
    void hubRoundTripPreservesEveryModelledFact() throws IOException {
        for (Path fixture : GoldenSnapshotTest.resolveFixtures()) {
            String key = GoldenSnapshotTest.fixtureKey(fixture);
            GoldenSnapshotTest.Snapshot expected = GoldenSnapshotTest.takeSnapshot(fixture);
            Path written = writeHubCopy(fixture);
            try {
                GoldenSnapshotTest.Snapshot actual = GoldenSnapshotTest.takeSnapshot(written);
                assertEquals(expected, actual, () -> "Hub synthesis drift for " + key);
            } finally {
                deleteQuietly(written);
            }
        }
    }

    /** The rebuilt graph must not raise a diagnostic the source did not already raise. */
    @Test
    void hubRoundTripIntroducesNoNewDiagnostics() throws IOException {
        for (Path fixture : GoldenSnapshotTest.resolveFixtures()) {
            String key = GoldenSnapshotTest.fixtureKey(fixture);
            Set<String> expected = diagnosticKeys(fixture);
            Path written = writeHubCopy(fixture);
            try {
                Set<String> added = new HashSet<>(diagnosticKeys(written));
                added.removeAll(expected);
                assertTrue(added.isEmpty(), () -> "New diagnostics for " + key + ": " + added);
            } finally {
                deleteQuietly(written);
            }
        }
    }

    /**
     * Synthesis must not be cosmetic: the rebuilt graph has to differ from the source segment, otherwise
     * the writer could get away with copying the file. A node moved onto a transform it never had gains
     * a logical element, so the rebuilt file carries one more node than the source.
     */
    @Test
    void hubSynthesisRebuildsTheGraphRatherThanCopyingIt() throws IOException {
        Path fixture = Path.of("src/main/resources/9.5/CoffeeMaker.jt").toAbsolutePath().normalize();
        Path target = Files.createTempFile(scratchDir, "hub-move", ".jt");
        int movedObjectId = -1;
        Matrix4x4f movedWorld = null;
        try (JtSnapshot snapshot = JtFile.open(fixture)) {
            SceneSession session = SceneSession.of(snapshot);
            for (SceneSession.SceneNode node : session.nodes()) {
                if (node.isInstance() || node.parent() == null || !node.localTransform().isIdentity()) {
                    continue;
                }
                movedObjectId = node.objectId();
                // Read the world transform off the file before the edit lands, otherwise the delta
                // is already folded in and would be counted twice.
                Matrix4x4f shift = new Matrix4x4f(1, 0, 0, 4f,
                        0, 1, 0, 0,
                        0, 0, 1, 0,
                        0, 0, 0, 1);
                movedWorld = node.worldTransform().multiply(shift);
                session.setTransform(node.id(), shift);
                break;
            }
            assertTrue(movedObjectId >= 0, "no node without a transform to move");
            JtWriter.writeHub(session, target);
        }
        try (JtSnapshot source = JtFile.open(fixture); JtSnapshot reread = JtFile.open(target)) {
            assertTrue(reread.nodeCount() > source.nodeCount(),
                    "the rebuilt graph has " + reread.nodeCount() + " nodes, the source has "
                            + source.nodeCount() + ", so no element was synthesized");
            NodeHandle moved = reread.byObjectId(movedObjectId);
            assertNotNull(moved, "the moved node is missing from the written file");
            assertMatrixClose(movedWorld, moved.worldTransform(),
                    "the moved node reads back at " + moved.worldTransform());
        } finally {
            deleteQuietly(target);
        }
    }

    /**
     * A range LOD lists its alternatives finest first, and that order <em>is</em> the level of detail: the
     * first child is the one used up close. Synthesis must therefore keep the child list exactly as the file
     * had it, not merely keep the same set of children. The count of range limits is deliberately not
     * compared with the number of children; the format does not require them to match.
     */
    @Test
    void hubSynthesisKeepsRangeLodChildrenInOrder() throws IOException {
        Path fixture = Path.of("src/main/resources/example_block_jt10.3.jt").toAbsolutePath().normalize();
        Path target = Files.createTempFile(scratchDir, "hub-lod", ".jt");
        List<Integer> lodNodeIds = List.of();
        try (JtSnapshot snapshot = JtFile.open(fixture)) {
            for (NodeHandle node : snapshot.nodes()) {
                if (LodSelector.RANGE_LOD_NODE.equals(node.nodeType())) {
                    lodNodeIds = snapshot.children(node.id()).stream().map(NodeHandle::objectId).toList();
                    break;
                }
            }
            assertFalse(lodNodeIds.isEmpty(), "the fixture has no range LOD node to test");
            assertTrue(lodNodeIds.size() > 1, "a single child cannot show an ordering");
            JtWriter.writeHub(SceneSession.of(snapshot), target);
        }
        try (JtSnapshot reread = JtFile.open(target)) {
            for (NodeHandle node : reread.nodes()) {
                if (!LodSelector.RANGE_LOD_NODE.equals(node.nodeType())) {
                    continue;
                }
                List<Integer> actual = reread.children(node.id()).stream().map(NodeHandle::objectId).toList();
                assertEquals(lodNodeIds, actual, "the range LOD children came back in a different order");
                return;
            }
            fail("the written file has no range LOD node");
        } finally {
            deleteQuietly(target);
        }
    }

    /**
     * The point of rebuilding the graph: edits made in a {@link SceneSession} reach the file. A hidden
     * node and a moved node must come back hidden and moved, and everything else must be untouched.
     */
    @Test
    void hubEditsReachTheWrittenFile() throws IOException {
        Path fixture = Path.of("src/main/resources/9.5/CoffeeMaker.jt").toAbsolutePath().normalize();
        Path target = Files.createTempFile(scratchDir, "hub-edits", ".jt");
        NodeId hiddenId = null;
        int hiddenObjectId = -1;
        int movedObjectId = -1;
        Matrix4x4f movedWorld = null;
        try (JtSnapshot snapshot = JtFile.open(fixture)) {
            SceneSession session = SceneSession.of(snapshot);
            for (SceneSession.SceneNode node : session.nodes()) {
                if (node.isInstance() || node.parent() == null) {
                    continue;
                }
                if (hiddenId == null) {
                    hiddenId = node.id();
                    hiddenObjectId = node.objectId();
                    session.setHidden(node.id(), true);
                } else if (movedObjectId < 0 && !descendsFrom(node, hiddenId)) {
                    movedObjectId = node.objectId();
                    Matrix4x4f shift = new Matrix4x4f(1, 0, 0, 7.5f,
                            0, 1, 0, -2.25f,
                            0, 0, 1, 0,
                            0, 0, 0, 1);
                    // Read the world transform off the file before the edit lands, otherwise the delta
                    // is already folded in and would be counted twice.
                    movedWorld = node.worldTransform().multiply(shift);
                    session.setTransform(node.id(), shift);
                    break;
                }
            }
            assertNotNull(hiddenId, "no non-root node to hide");
            assertTrue(movedObjectId >= 0, "no unrelated node to move");
            assertEquals(2, session.editCount());
            JtWriter.writeHub(session, target);
        }
        // A node moved onto a transform it never had gains a logical element, so the rebuilt file has
        // one more node than the source and the hub's indices shift. Object IDs are the stable handle.
        try (JtSnapshot reread = JtFile.open(target)) {
            NodeHandle hidden = reread.byObjectId(hiddenObjectId);
            NodeHandle moved = reread.byObjectId(movedObjectId);
            assertNotNull(hidden, "the hidden node is missing from the written file");
            assertNotNull(moved, "the moved node is missing from the written file");
            assertFalse(hidden.visible(), "the hidden node came back visible");
            assertTrue(moved.visible(), "the moved node came back hidden");
            assertMatrixClose(movedWorld, moved.worldTransform(),
                    "the moved node reads back at " + moved.worldTransform());
        } finally {
            deleteQuietly(target);
        }
    }

    /** Whether {@code node} is {@code ancestor} itself or below it. */
    private static boolean descendsFrom(SceneSession.SceneNode node, NodeId ancestor) {
        for (SceneSession.SceneNode current = node; current != null; current = current.parent()) {
            if (current.id().equals(ancestor)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Compares two matrices elementwise. The hub composes a world transform as {@code parent * local},
     * while baking an edit reassociates the product, so the two results may differ in the last bit.
     */
    private static void assertMatrixClose(Matrix4x4f expected, Matrix4x4f actual, String message) {
        float[] a = expected.storage();
        float[] b = actual.storage();
        for (int i = 0; i < a.length; i++) {
            float delta = Math.abs(a[i] - b[i]);
            float scale = Math.max(1f, Math.abs(a[i]));
            if (delta / scale > 1e-6f) {
                fail(message + ", differs at slot " + i + ": " + a[i] + " vs " + b[i]);
            }
        }
    }

    /** Writes {@code fixture} through the hub path to a fresh scratch file and returns the target. */
    private static Path writeHubCopy(Path fixture) throws IOException {
        Path target = Files.createTempFile(scratchDir, tempPrefix(fixture) + "-hub", ".jt");
        try (JtSnapshot snapshot = JtFile.open(fixture)) {
            JtWriter.writeHub(SceneSession.of(snapshot), target);
        }
        return target;
    }

    /** Writes {@code fixture} to a fresh scratch file and returns the target. */
    private static Path writeCopy(Path fixture, boolean recomputeOffsets) throws IOException {
        Path target = Files.createTempFile(scratchDir, tempPrefix(fixture), ".jt");
        try (JtSnapshot snapshot = JtFile.open(fixture)) {
            JtWriter.write(snapshot, target, recomputeOffsets);
        }
        return target;
    }

    /** A file-name prefix derived from the fixture key, safe for {@link Files#createTempFile}. */
    private static String tempPrefix(Path fixture) {
        String key = GoldenSnapshotTest.fixtureKey(fixture).replace(".jt", "");
        StringBuilder prefix = new StringBuilder(key.length());
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            prefix.append(Character.isLetterOrDigit(c) ? c : '-');
        }
        return prefix.toString();
    }

    /**
     * Deletes a written copy, tolerating the Windows lock that outlives a memory mapping. The file is in a
     * build directory that {@link #clearScratchDir()} sweeps.
     */
    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException stillMapped) {
            // Released when the mapping is garbage collected.
        }
    }

    private static long lowestSegmentOffsetOf(Path file) throws IOException {
        try (JtSnapshot snapshot = JtFile.open(file)) {
            long lowest = Long.MAX_VALUE;
            for (SegmentInfo segment : snapshot.segments()) {
                lowest = Math.min(lowest, segment.offset());
            }
            return lowest;
        }
    }

    /**
     * Diagnostics of one file as {@code code|message} strings. The GUID and node of a diagnostic may differ
     * between two reads of equivalent files, its meaning may not.
     */
    private static Set<String> diagnosticKeys(Path file) throws IOException {
        try (JtSnapshot snapshot = JtFile.open(file)) {
            return snapshot.diagnostics().stream()
                    .map(diagnostic -> diagnostic.code() + "|" + diagnostic.message())
                    .collect(Collectors.toCollection(HashSet::new));
        }
    }
}
