package io.github.tomusin.voyager.core;

import io.github.tomusin.voyager.core.codec.CompressedVertexCoordinateArrayRecord;
import io.github.tomusin.voyager.core.codec.CompressedVertexNormalArrayRecord;
import io.github.tomusin.voyager.core.codec.DualVFMeshTopologyDecoder;
import io.github.tomusin.voyager.core.codec.TopologicallyCompressedRepDataRecord;
import io.github.tomusin.voyager.core.codec.TopologicallyCompressedVertexRecordsRecord;
import io.github.tomusin.voyager.core.codec.TriStripSetShapeLODElementRecord;
import io.github.tomusin.voyager.core.geometry.GeometryCodec;
import io.github.tomusin.voyager.core.geometry.MeshView;
import io.github.tomusin.voyager.core.geometry.PrimitiveTopology;
import io.github.tomusin.voyager.fileRecords.SegmentHeaderRecord;
import io.github.tomusin.voyager.segments.ShapeLOD0DataSegment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A shape segment written from a hub mesh has to read back as a JT shape LOD whose decoded geometry
 * is the mesh that went in. The synthesizer, the code text writer and the check-value hash all meet
 * here, so a single round trip pins the whole write path.
 */
class ShapeSegmentSynthesizerTest {

    private static final String SEGMENT_GUID = "{0A0B0C0D-0E0F-1011-12-13-14-15-16-17-18-19}";
    private static final int OBJECT_ID = 7;
    private static final int JT_10 = 10;
    private static final int JT_9 = 9;

    /** A unit cube: eight corners, twelve triangles, every edge shared by exactly two faces. */
    private static final float[] CUBE_COORDS = {
            -1, -1, -1, 1, -1, -1, 1, 1, -1, -1, 1, -1,
            -1, -1, 1, 1, -1, 1, 1, 1, 1, -1, 1, 1,
    };

    private static final int[] CUBE_TRIANGLES = {
            0, 3, 2, 0, 2, 1, 4, 5, 6, 4, 6, 7,
            0, 4, 7, 0, 7, 3, 1, 2, 6, 1, 6, 5,
            0, 1, 5, 0, 5, 4, 3, 7, 6, 3, 6, 2,
    };

    @Test
    void aCubeWrittenFromTheHubReadsBackAsTheSameCube(@TempDir Path dir) throws IOException {
        try (Arena arena = Arena.ofConfined()) {
            MeshView cube = cube(arena, null);
            byte[] segment = write(dir, cube);
            DecodedShape decoded = readBack(dir, segment, cube.vertexCount());

            assertEquals(CUBE_TRIANGLES.length, decoded.triangles.length);
            assertEquals(meshTriangleKeys(cube), decodedTriangleKeys(decoded));
            assertSamePositions(cube, decoded.positions);
        }
    }

    @Test
    void authoredNormalsSurviveTheRoundTrip(@TempDir Path dir) throws IOException {
        float[] normals = new float[CUBE_COORDS.length];
        for (int i = 0; i < normals.length; i++) {
            // A deterministic direction per component so a swapped axis or a lost value shows up.
            normals[i] = (i % 7) * 0.125f - 0.375f;
        }
        try (Arena arena = Arena.ofConfined()) {
            MeshView cube = cube(arena, normals);
            byte[] segment = write(dir, cube);
            DecodedShape decoded = readBack(dir, segment, cube.vertexCount());

            assertEquals(meshTriangleKeys(cube), decodedTriangleKeys(decoded));
            assertSamePositions(cube, decoded.positions);
            // The coder names one attribute per run of equal normals, not one per corner, so the
            // recovered array is smaller than the corner count and holds each shared direction once.
            List<String> authoredCorners = cornerDirectionSet(toPlanar(normals), CUBE_TRIANGLES);
            assertNormalsPreserved(decoded, authoredCorners);
            assertEveryCornerKeepsItsNormal(decoded, CUBE_COORDS, normals);
        }
    }

    @Test
    void theWrittenSegmentCarriesTheShapeLodElementAndItsCheckWords(@TempDir Path dir) throws IOException {
        try (Arena arena = Arena.ofConfined()) {
            MeshView cube = cube(arena, null);
            byte[] segment = write(dir, cube);
            DecodedShape decoded = readBack(dir, segment, cube.vertexCount());

            // The counts the reader uses to size its arrays must match what was encoded. A coder
            // face is a welded vertex and a coder vertex is a triangle, so the coordinate count is
            // the weld count and the three per-vertex streams are sized by the triangle count.
            assertEquals(CUBE_COORDS.length / 3, decoded.topologicalVertices);
            // Without authored normals the coder emits no face attributes at all, so the attribute
            // count is zero even though every face corner still carries a mask bit.
            assertEquals(0, decoded.vertexAttributes);
            assertTrue(decoded.coordinateHash != 0);
            assertTrue(decoded.compositeHash != 0);
        }
    }

    /**
     * A JT 9.x file keeps the same shape with two-byte version fields, no embedded logical element, an
     * extra attribute-mask package, and exponent/mantissa coordinate and normal arrays. The reader picks
     * each of those from the major version, so the round trip has to be pinned at both versions.
     */
    @Test
    void aNinePointFiveSegmentReadsBackAsTheSameCube(@TempDir Path dir) throws IOException {
        float[] normals = new float[CUBE_COORDS.length];
        for (int i = 0; i < normals.length; i++) {
            normals[i] = (i % 7) * 0.125f - 0.375f;
        }
        try (Arena arena = Arena.ofConfined()) {
            MeshView cube = cube(arena, normals);
            byte[] segment = write(dir, cube, JT_9);
            DecodedShape decoded = readBack(dir, segment, cube.vertexCount(), JT_9);

            assertEquals(CUBE_TRIANGLES.length, decoded.triangles.length);
            assertEquals(meshTriangleKeys(cube), decodedTriangleKeys(decoded));
            assertSamePositions(cube, decoded.positions);
            assertNormalsPreserved(decoded, cornerDirectionSet(toPlanar(normals), CUBE_TRIANGLES));
            assertEveryCornerKeepsItsNormal(decoded, CUBE_COORDS, normals);
            assertTrue(decoded.coordinateHash != 0);
            assertTrue(decoded.compositeHash != 0);
        }
    }

    /**
     * An open sheet is the common case in CAD - every sheet-metal part is one - so it has to survive
     * the round trip rather than be skipped. The coder caps each boundary loop with a cover face,
     * which the decoder drops again, so the segment reads back as the same open sheet.
     */
    @Test
    void anOpenSheetReadsBackAsTheSameSheet(@TempDir Path dir) throws IOException {
        float[] coords = {
                0, 0, 0, 1, 0, 0, 0, 1, 0, 1, 1, 0,
        };
        float[] normals = {
                0, 0, 1, 0, 0.25f, 1, 0.5f, 0, 1, 1, 0.75f, 1,
        };
        try (Arena arena = Arena.ofConfined()) {
            // Two triangles sharing one edge: an open strip with one boundary loop of four edges.
            MeshView open = mesh(arena, coords, new int[]{0, 1, 2, 1, 3, 2}, normals);
            byte[] segment = write(dir, open);
            DecodedShape decoded = readBack(dir, segment, open.vertexCount());

            assertEquals(meshTriangleKeys(open), decodedTriangleKeys(decoded));
            assertSamePositions(open, decoded.positions);
            assertEveryCornerKeepsItsNormal(decoded, coords, normals);
        }
    }

    /**
     * A bowtie - two triangles that meet only at a vertex - has no single fan around that vertex, so
     * the coder has to refuse it and name the vertex rather than emit a segment that reads back wrong.
     */
    @Test
    void aPinchedVertexIsRefusedWithAReason(@TempDir Path dir) {
        try (Arena arena = Arena.ofConfined()) {
            MeshView pinched = mesh(arena, new float[]{
                    0, 0, 0, 1, 0, 0, 0, 1, 0, 1, -1, 0, 1, 1, 0,
            }, new int[]{0, 1, 2, 0, 3, 4}, null);

            ShapeSegmentSynthesizer.Result result = ShapeSegmentSynthesizer.synthesize(pinched, SEGMENT_GUID,
                    OBJECT_ID, ByteOrder.LITTLE_ENDIAN, JT_10);

            assertNull(result.segment(), String.join("; ", result.warnings()));
            assertTrue(String.join("; ", result.warnings()).contains("vertex 0"),
                    "the refusal should name the pinched vertex, but said: " + result.warnings());
        }
    }

    /**
     * Exporters routinely emit a triangle whose three corners land on two distinct positions. It covers
     * no area and the coder cannot fold it into a fan, so it is dropped and the rest of the shape still
     * writes; the node counts have to name what the segment actually holds, not what the mesh offered.
     */
    @Test
    void anArealessTriangleIsDroppedAndTheRestOfTheShapeSurvives(@TempDir Path dir) throws IOException {
        float[] coords = {
                0, 0, 0, 1, 0, 0, 0, 1, 0, 1, 1, 0,
        };
        float[] normals = {
                0, 0, 1, 0, 0.25f, 1, 0.5f, 0, 1, 1, 0.75f, 1,
        };
        int[] triangles = { 0, 1, 2, 1, 3, 2, 0, 1, 0 };
        try (Arena arena = Arena.ofConfined()) {
            MeshView sheet = mesh(arena, coords, triangles, normals);
            ShapeSegmentSynthesizer.Result result = ShapeSegmentSynthesizer.synthesize(sheet, SEGMENT_GUID,
                    OBJECT_ID, ByteOrder.LITTLE_ENDIAN, JT_10);
            assertNotNull(result.segment(), String.join("; ", result.warnings()));
            assertEquals(2, result.storedTriangleCount());
            assertTrue(String.join("; ", result.warnings()).contains("no area"),
                    "the drop should be reported, but the warnings were: " + result.warnings());

            DecodedShape decoded = readBack(dir, result.segment(), 4);
            assertEquals(6, decoded.triangles.length);
            assertEquals(List.of(triangleKey(coordinateKeys(sheet), 0, 1, 2),
                    triangleKey(coordinateKeys(sheet), 1, 3, 2)), decodedTriangleKeys(decoded));
            assertSamePositions(sheet, decoded.positions);
            assertEveryCornerKeepsItsNormal(decoded, coords, normals);
        }
    }

    /** A mesh that is nothing but area-less triangles has no geometry left to write. */
    @Test
    void aMeshOfNothingButArealessTrianglesIsRefused(@TempDir Path dir) {
        try (Arena arena = Arena.ofConfined()) {
            MeshView flat = mesh(arena, new float[]{ 0, 0, 0, 1, 0, 0 }, new int[]{ 0, 1, 0 }, null);

            ShapeSegmentSynthesizer.Result result = ShapeSegmentSynthesizer.synthesize(flat, SEGMENT_GUID,
                    OBJECT_ID, ByteOrder.LITTLE_ENDIAN, JT_10);

            assertNull(result.segment());
            assertTrue(String.join("; ", result.warnings()).contains("no area"),
                    "the refusal should say why, but said: " + result.warnings());
        }
    }

    private static byte[] write(Path dir, MeshView mesh) throws IOException {
        return write(dir, mesh, JT_10);
    }

    private static byte[] write(Path dir, MeshView mesh, int majorVersion) throws IOException {
        ShapeSegmentSynthesizer.Result result =
                ShapeSegmentSynthesizer.synthesize(mesh, SEGMENT_GUID, OBJECT_ID, ByteOrder.LITTLE_ENDIAN,
                        majorVersion);
        assertNotNull(result.segment(), String.join("; ", result.warnings()));
        assertTrue(result.warnings().isEmpty(), String.join("; ", result.warnings()));
        return result.segment();
    }

    /**
     * A segment is only ever read from a memory-mapped file, so the round trip goes through one:
     * write the bytes, map them, and hand the buffer to the segment parser exactly as {@code JtReader}
     * would.
     */
    private static DecodedShape readBack(Path dir, byte[] segment, int expectedVertexCount) throws IOException {
        return readBack(dir, segment, expectedVertexCount, JT_10);
    }

    private static DecodedShape readBack(Path dir, byte[] segment, int expectedVertexCount, int majorVersion)
            throws IOException {
        Path file = dir.resolve("shape-" + majorVersion + ".jt-segment");
        try (FileChannel channel = FileChannel.open(file,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.READ)) {
            channel.write(ByteBuffer.wrap(segment));
            ByteBuffer mapped = channel.map(FileChannel.MapMode.READ_ONLY, 0, segment.length);
            SegmentHeaderRecord header = new SegmentHeaderRecord(SEGMENT_GUID, 7, segment.length);
            ShapeLOD0DataSegment parsed =
                    new ShapeLOD0DataSegment(header, (MappedByteBuffer) mapped, 0, ByteOrder.LITTLE_ENDIAN,
                            majorVersion);

            Object element = parsed.getElementsByObjectID().get(OBJECT_ID);
            TriStripSetShapeLODElementRecord shape =
                    assertInstanceOf(TriStripSetShapeLODElementRecord.class, element);

            TopologicallyCompressedRepDataRecord rep = shape.vertexShapeLODDataRecord()
                    .topoMeshTopologicallyCompressedLODDataRecord()
                    .topologicallyCompressedRepDataRecord();
            assertNotNull(rep, "the topologically compressed representation was not parsed");

            DecodedShape decoded = new DecodedShape();
            decoded.triangles = DualVFMeshTopologyDecoder.decodeTriangleIndices(rep, expectedVertexCount);
            decoded.positions = positionsOf(rep);
            decoded.normals = normalsOf(rep);
            DualVFMeshTopologyDecoder.CornerIndices corners = DualVFMeshTopologyDecoder.decodeCornerIndices(rep);
            decoded.cornerVertices = corners.vertexIndices();
            decoded.cornerAttributes = corners.normalIndices();
            TopologicallyCompressedVertexRecordsRecord records = rep.topologicallyCompressedVertexRecords();
            assertNotNull(records, "the segment carries no vertex records");
            decoded.topologicalVertices = records.numberOfTopologicalVertices();
            decoded.vertexAttributes = records.numberOfVertexAttributes();
            decoded.coordinateHash = records.compressedVertexCoordinateArray().vertexCoordinateHash();
            decoded.compositeHash = rep.compositeHash();
            return decoded;
        }
    }

    private static final class DecodedShape {
        int[] triangles;
        float[] positions;
        float[] normals;
        int[] cornerVertices;
        int[] cornerAttributes;
        int topologicalVertices;
        int vertexAttributes;
        int coordinateHash;
        long compositeHash;
    }

    /**
     * The coordinate array stores the raw IEEE-754 words of each unique position, one array per axis,
     * in the order the coder first met them.
     */
    private static float[] positionsOf(TopologicallyCompressedRepDataRecord rep) {
        CompressedVertexCoordinateArrayRecord coords = rep.topologicallyCompressedVertexRecords()
                .compressedVertexCoordinateArray();
        return componentsOf(coords.binaryVertexCoords(), coords.expMantCoords(), coords.uniqueVertexCount(),
                coords.numberComponents());
    }

    private static float[] normalsOf(TopologicallyCompressedRepDataRecord rep) {
        CompressedVertexNormalArrayRecord normals = rep.topologicallyCompressedVertexRecords()
                .compressedVertexNormalArray();
        if (normals == null) {
            return new float[0];
        }
        return componentsOf(normals.binaryVertexNormals(), normals.expMantNormals(), normals.normalCount(),
                normals.numberComponents());
    }

    /**
     * Recovers the float words however they were stored: a JT 10.x segment keeps one package per axis,
     * a JT 9.x segment keeps an exponent and a mantissa package per axis.
     */
    private static float[] componentsOf(io.github.tomusin.voyager.datastructures.VecI32[] axes,
                                        io.github.tomusin.voyager.datastructures.VecI32[] expMant,
                                        int count, int componentCount) {
        float[] planar = new float[componentCount * count];
        for (int component = 0; component < componentCount; component++) {
            int base = component * count;
            if (axes != null) {
                int[] words = axes[component].valueArray();
                for (int i = 0; i < count; i++) {
                    planar[base + i] = Float.intBitsToFloat(words[i]);
                }
            } else {
                int[] exponent = expMant[component * 2].valueArray();
                int[] mantissa = expMant[component * 2 + 1].valueArray();
                for (int i = 0; i < count; i++) {
                    planar[base + i] = Float.intBitsToFloat((exponent[i] << 23) | (mantissa[i] & 0x7FFFFF));
                }
            }
        }
        return planar;
    }

    private static void assertSamePositions(MeshView mesh, float[] recovered) {
        // The coder keeps one entry per unique position, in its own discovery order, so compare the
        // distinct coordinates rather than the arrays.
        Set<String> expected = new LinkedHashSet<>(coordinateKeys(mesh));
        Set<String> actual = new LinkedHashSet<>();
        int count = recovered.length / 3;
        for (int i = 0; i < count; i++) {
            actual.add(Float.floatToRawIntBits(recovered[i]) + ","
                    + Float.floatToRawIntBits(recovered[count + i]) + ","
                    + Float.floatToRawIntBits(recovered[2 * count + i]));
        }
        assertEquals(expected, actual);
    }

    /**
     * The raw bits of each planar (x, y, z) triple, sorted, so two arrays holding the same directions
     * in different orders compare equal.
     */
    private static List<String> directionSet(float[] planar, int count) {
        List<String> keys = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            keys.add(Float.floatToRawIntBits(planar[i]) + ","
                    + Float.floatToRawIntBits(planar[count + i]) + ","
                    + Float.floatToRawIntBits(planar[2 * count + i]));
        }
        keys.sort(null);
        return keys;
    }

    private static List<String> coordinateKeys(MeshView mesh) {
        List<String> keys = new ArrayList<>();
        for (int i = 0; i < mesh.vertexCount(); i++) {
            keys.add(Float.floatToRawIntBits(mesh.x(i)) + ","
                    + Float.floatToRawIntBits(mesh.y(i)) + ","
                    + Float.floatToRawIntBits(mesh.z(i)));
        }
        return keys;
    }

    /**
     * The authored triangles, each named by the coordinates of its corners.
     */
    private static List<String> meshTriangleKeys(MeshView mesh) {
        List<String> keys = new ArrayList<>();
        for (int corner = 0; corner + 2 < mesh.triangleCount(); corner += 3) {
            keys.add(triangleKey(coordinateKeys(mesh),
                    mesh.triangle(corner), mesh.triangle(corner + 1), mesh.triangle(corner + 2)));
        }
        keys.sort(null);
        return keys;
    }

    /**
     * The recovered triangles, named the same way. The decoder numbers primal vertices in the order
     * the coder met them, which is not the authored index order, so the indices themselves are not
     * comparable but the corners they name are.
     */
    private static List<String> decodedTriangleKeys(DecodedShape decoded) {
        List<String> keys = new ArrayList<>();
        for (int corner = 0; corner + 2 < decoded.triangles.length; corner += 3) {
            keys.add(triangleKey(coordinateKeys(decoded.positions),
                    decoded.triangles[corner], decoded.triangles[corner + 1], decoded.triangles[corner + 2]));
        }
        keys.sort(null);
        return keys;
    }

    private static List<String> coordinateKeys(float[] planar) {
        List<String> keys = new ArrayList<>();
        int count = planar.length / 3;
        for (int i = 0; i < count; i++) {
            keys.add(Float.floatToRawIntBits(planar[i]) + ","
                    + Float.floatToRawIntBits(planar[count + i]) + ","
                    + Float.floatToRawIntBits(planar[2 * count + i]));
        }
        return keys;
    }

    /**
     * A triangle keyed by its three corner coordinates, rotated so its smallest corner leads. The
     * coder may start anywhere, but it preserves winding, so a rotation is the only freedom.
     */
    private static String triangleKey(List<String> coordinates, int a, int b, int c) {
        return rotate(coordinates.get(a), coordinates.get(b), coordinates.get(c));
    }

    private static String rotate(String a, String b, String c) {
        if (a.compareTo(b) > 0 && a.compareTo(c) > 0) {
            return b + "," + c + "," + a;
        }
        if (b.compareTo(a) > 0 && b.compareTo(c) > 0) {
            return c + "," + a + "," + b;
        }
        return a + "," + b + "," + c;
    }

    private static MeshView cube(Arena arena, float[] normals) {
        return mesh(arena, CUBE_COORDS, CUBE_TRIANGLES, normals);
    }

    private static MeshView mesh(Arena arena, float[] coords, int[] triangles, float[] normals) {
        int vertexCount = coords.length / 3;
        MemorySegment positions =
                GeometryCodec.putPlanarFloats(arena, planar(coords, vertexCount), vertexCount);
        MemorySegment normalSegment = normals == null
                ? MemorySegment.NULL
                : GeometryCodec.putPlanarFloats(arena, planar(normals, vertexCount), vertexCount);
        return new MeshView(PrimitiveTopology.TRIANGLES, vertexCount, 3,
                normals == null ? 0 : vertexCount,
                positions, normalSegment,
                GeometryCodec.putInts(arena, triangles),
                MemorySegment.NULL, MemorySegment.NULL);
    }

    /**
     * The three components of vertex-interleaved (x, y, z) triples, which is how the constants in this
     * test are written and how a glTF buffer view stores them. A {@link MeshView} keeps them planar.
     */
    private static float[][] planar(float[] interleaved, int vertexCount) {
        float[] flat = toPlanar(interleaved);
        return new float[][]{
                Arrays.copyOfRange(flat, 0, vertexCount),
                Arrays.copyOfRange(flat, vertexCount, 2 * vertexCount),
                Arrays.copyOfRange(flat, 2 * vertexCount, 3 * vertexCount),
        };
    }

    private static float[] toPlanar(float[] interleaved) {
        int vertexCount = interleaved.length / 3;
        float[] planar = new float[interleaved.length];
        for (int i = 0; i < vertexCount; i++) {
            planar[i] = interleaved[3 * i];
            planar[vertexCount + i] = interleaved[3 * i + 1];
            planar[2 * vertexCount + i] = interleaved[3 * i + 2];
        }
        return planar;
    }

    /**
     * The direction bound to each face corner. The writer hands the coder one attribute per corner, so
     * the recovered array names the authored vertex normal of every corner of every triangle.
     */
    private static List<String> cornerDirectionSet(float[] planarNormals, int[] triangles) {
        int vertexCount = planarNormals.length / 3;
        List<String> keys = new ArrayList<>();
        for (int corner = 0; corner < triangles.length; corner++) {
            int vertex = triangles[corner];
            keys.add(Float.floatToRawIntBits(planarNormals[vertex]) + ","
                    + Float.floatToRawIntBits(planarNormals[vertexCount + vertex]) + ","
                    + Float.floatToRawIntBits(planarNormals[2 * vertexCount + vertex]));
        }
        keys.sort(null);
        return keys;
    }

    /**
     * Checks that the stored normal array holds every authored direction and nothing else, and that it
     * is smaller than the corner count: a direction shared by the corners of a face is stored once,
     * which is what the attribute mask exists for. A direction reused on two separated runs of one face
     * has to be stored twice, so only the set of directions is pinned, not how often each appears.
     */
    private static void assertNormalsPreserved(DecodedShape decoded, List<String> authoredCorners) {
        assertEquals(3 * decoded.vertexAttributes, decoded.normals.length);
        assertTrue(decoded.vertexAttributes < authoredCorners.size(),
                "the segment stored " + decoded.vertexAttributes + " normals for "
                        + authoredCorners.size() + " corners");
        List<String> stored = directionSet(decoded.normals, decoded.vertexAttributes);
        List<String> storedDirections = distinctSorted(stored);
        List<String> authoredDirections = distinctSorted(authoredCorners);
        assertEquals(authoredDirections, storedDirections,
                "the stored normals are not the authored directions");
    }

    private static List<String> distinctSorted(List<String> keys) {
        List<String> distinct = new ArrayList<>(new LinkedHashSet<>(keys));
        distinct.sort(null);
        return distinct;
    }

    /**
     * Pins the binding, not just the pool of directions: every corner the reader hands the renderer has
     * to resolve to the normal its authored vertex carried. A mask that names the wrong corner, or a run
     * that spans two different directions, would pass a set comparison and still shade the mesh wrong.
     * The decoded corners name the coder's unique positions, which are numbered in the order the coder
     * met them, so the authored normal is looked up by coordinates rather than by index.
     */
    private static void assertEveryCornerKeepsItsNormal(DecodedShape decoded, float[] authoredCoords,
                                                        float[] authoredNormals) {
        Map<String, String> normalAtPosition = new LinkedHashMap<>();
        for (int vertex = 0; vertex < authoredCoords.length / 3; vertex++) {
            String position = Float.floatToRawIntBits(authoredCoords[3 * vertex]) + ","
                    + Float.floatToRawIntBits(authoredCoords[3 * vertex + 1]) + ","
                    + Float.floatToRawIntBits(authoredCoords[3 * vertex + 2]);
            normalAtPosition.put(position, Float.floatToRawIntBits(authoredNormals[3 * vertex]) + ","
                    + Float.floatToRawIntBits(authoredNormals[3 * vertex + 1]) + ","
                    + Float.floatToRawIntBits(authoredNormals[3 * vertex + 2]));
        }

        assertEquals(decoded.triangles.length, decoded.cornerVertices.length);
        assertEquals(decoded.cornerVertices.length, decoded.cornerAttributes.length);
        int positions = decoded.positions.length / 3;
        for (int corner = 0; corner < decoded.cornerVertices.length; corner++) {
            int vertex = decoded.cornerVertices[corner];
            int attribute = decoded.cornerAttributes[corner];
            assertTrue(attribute >= 0 && attribute < decoded.vertexAttributes,
                    "corner " + corner + " resolves to attribute " + attribute + " of "
                            + decoded.vertexAttributes);
            String position = directionKey(decoded.positions, positions, vertex);
            String authored = normalAtPosition.get(position);
            assertNotNull(authored, "the decoded corner position " + position + " was never authored");
            String actual = directionKey(decoded.normals, decoded.vertexAttributes, attribute);
            assertEquals(authored, actual, "the corner at " + position + " reads back with normal " + actual);
        }
    }

    private static String directionKey(float[] planar, int count, int index) {
        return Float.floatToRawIntBits(planar[index]) + ","
                + Float.floatToRawIntBits(planar[count + index]) + ","
                + Float.floatToRawIntBits(planar[2 * count + index]);
    }
}
