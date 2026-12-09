package io.github.tomusin.voyager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.datastructures.TreeNode;
import io.github.tomusin.voyager.export.GltfExporter;
import io.github.tomusin.voyager.readers.JTReader;

/**
 * The glTF 2.0 specification requires the NORMAL attribute to hold unit-length
 * vectors, but JT stores some files' authored normals already scaled by a unit
 * conversion factor. CoffeeMaker is one: its normals are ~39.37 long, exactly
 * 1/0.0254 (inches per metre). Export must normalize them by default and leave
 * them untouched on request.
 */
class GltfExporterNormalsTest {

    private static final Path FIXTURE = Path.of("src", "main", "resources", "9.5", "CoffeeMaker.jt");

    @Test
    void exportNormalizesAuthoredNormalsByDefault() throws Exception {
        assumeTrue(Files.isRegularFile(FIXTURE), "CoffeeMaker fixture is not included in the repository");

        List<float[]> normalized = exportAndReadNormals(GltfExporter.NormalMode.NORMALIZED);
        List<float[]> raw = exportAndReadNormals(GltfExporter.NormalMode.RAW);

        assertEquals(normalized.size(), raw.size());

        double worstRawDeviation = 0.0;
        for (int i = 0; i < normalized.size(); i++) {
            float[] unit = normalized.get(i);
            float[] stored = raw.get(i);

            double unitLength = Math.sqrt(unit[0] * unit[0] + unit[1] * unit[1] + unit[2] * unit[2]);
            double storedLength = Math.sqrt(stored[0] * stored[0] + stored[1] * stored[1] + stored[2] * stored[2]);
            worstRawDeviation = Math.max(worstRawDeviation, Math.abs(storedLength - 1.0));

            // Same direction, rescaled to unit length.
            assertEquals(1.0, unitLength, 1e-6, "default export must emit unit-length normals");
            for (int c = 0; c < 3; c++) {
                assertEquals(stored[c] / storedLength, unit[c], 1e-6, "normalization changed the direction");
            }
        }

        // The whole point of the flag: the file really does store non-unit normals,
        // so the default export is not a no-op for this fixture.
        assertTrue(worstRawDeviation > 1.0,
                "expected CoffeeMaker to store non-unit normals, worst deviation was " + worstRawDeviation);
    }

    @Test
    void normalModeAcceptsBothSpellings() {
        assertEquals(GltfExporter.NormalMode.NORMALIZED, GltfExporter.NormalMode.parse("normalized"));
        assertEquals(GltfExporter.NormalMode.NORMALIZED, GltfExporter.NormalMode.parse("UNIT"));
        assertEquals(GltfExporter.NormalMode.RAW, GltfExporter.NormalMode.parse("raw"));
        assertEquals(GltfExporter.NormalMode.RAW, GltfExporter.NormalMode.parse("As-Stored"));
        assertThrows(IllegalArgumentException.class, () -> GltfExporter.NormalMode.parse("spherical"));
    }

    @Test
    void normalizeNormalsZeroesDegenerateVectors() {
        float[] normals = { 0f, 39.37f, 0f, 0f, 0f, 0f, Float.NaN, 0f, 0f, Float.POSITIVE_INFINITY, 0f, 0f };
        GltfExporter.normalizeNormals(normals);

        assertEquals(0f, normals[0], 1e-6f);
        assertEquals(1f, normals[1], 1e-6f);
        assertEquals(0f, normals[2], 1e-6f);
        for (int i = 3; i < normals.length; i++) assertEquals(0f, normals[i], 0f);
    }

    private static List<float[]> exportAndReadNormals(GltfExporter.NormalMode mode) throws Exception {
        JTReader reader = new JTReader();
        reader.startReading(FIXTURE);
        List<TreeNode> roots = reader.getRootNodes();
        assumeTrue(!roots.isEmpty(), "CoffeeMaker fixture produced no scene graph");

        Path out = Files.createTempFile("voyager-normals-", ".gltf");
        try {
            GltfExporter.export(roots, out, "finest", mode);
            return readNormals(Files.readString(out));
        } finally {
            Files.deleteIfExists(out);
        }
    }

    /**
     * Pulls every VEC3 float accessor referenced as NORMAL out of a single-buffer
     * .gltf with a base64 data URI. Voyager writes accessors in POSITION, NORMAL,
     * indices order, one bufferView each.
     */
    private static List<float[]> readNormals(String gltf) {
        Matcher normalAccessors = Pattern.compile("\"NORMAL\":(\\d+)").matcher(gltf);
        List<Integer> accessorIndices = new ArrayList<>();
        while (normalAccessors.find()) accessorIndices.add(Integer.parseInt(normalAccessors.group(1)));
        assertNotNull(accessorIndices);
        assertTrue(!accessorIndices.isEmpty(), "export wrote no NORMAL attribute");

        Matcher buffer = Pattern.compile("\"uri\":\"data:application/octet-stream;base64,([^\"]+)\"").matcher(gltf);
        assertTrue(buffer.find(), "export wrote no embedded buffer");
        ByteBuffer data = ByteBuffer.wrap(Base64.getDecoder().decode(buffer.group(1))).order(ByteOrder.LITTLE_ENDIAN);

        // bufferViews appear in the same order as the accessors they back.
        List<int[]> bufferViews = new ArrayList<>();
        Matcher view = Pattern.compile("\"byteOffset\":(\\d+),\"byteLength\":(\\d+)").matcher(gltf);
        while (view.find()) bufferViews.add(new int[] { Integer.parseInt(view.group(1)), Integer.parseInt(view.group(2)) });

        List<float[]> normals = new ArrayList<>();
        for (int accessor : accessorIndices) {
            int[] range = bufferViews.get(accessor);
            int count = range[1] / 12;
            for (int i = 0; i < count; i++) {
                int base = range[0] + i * 12;
                normals.add(new float[] { data.getFloat(base), data.getFloat(base + 4), data.getFloat(base + 8) });
            }
        }
        return normals;
    }
}
