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
