package io.github.tomusin.voyager.core;

import io.github.tomusin.voyager.core.export.GltfExporter;
import io.github.tomusin.voyager.core.model.TreeNode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The GLB container has to be byte-correct: both chunks four byte aligned, the chunk
 * lengths accounting for the whole file, and a BIN payload identical to the buffer the
 * JSON container base64 encodes. The fixture is not in version control, so the checks
 * are skipped when it is absent.
 */
public class GlbExportTest {

    private static final Path FIXTURE = Path.of("src/main/resources/9.5/CoffeeMaker.jt");

    private static final int GLB_MAGIC = 0x46546C67;
    private static final int GLB_JSON_CHUNK = 0x4E4F534A;
    private static final int GLB_BIN_CHUNK = 0x004E4942;

    private static final Pattern DATA_URI =
            Pattern.compile("\"uri\"\\s*:\\s*\"data:application/octet-stream;base64,([^\"]*)\"");

    /**
     * A GLB export is a 12 byte header, a JSON chunk and a BIN chunk whose declared
     * lengths add up to the file size, each padded to a four byte boundary.
     */
    @Test
    public void glbContainerIsWellFormed() throws IOException {
        assumeTrue(Files.isRegularFile(FIXTURE), "fixture " + FIXTURE + " not present");
        Glb glb = Glb.parse(export(GltfExporter.Format.GLB));

        assertEquals(GLB_MAGIC, glb.magic, "GLB magic must be \"glTF\"");
        assertEquals(2, glb.version, "GLB version must be 2");
        assertEquals(glb.bytes.length, glb.totalLength, "total length must match the file size");

        assertEquals(GLB_JSON_CHUNK, glb.jsonType, "first chunk must be JSON");
        assertEquals(0, glb.jsonLength % 4, "JSON chunk must be a multiple of four bytes");
        assertEquals(GLB_BIN_CHUNK, glb.binType, "second chunk must be BIN");
        assertEquals(0, glb.binLength % 4, "BIN chunk must be a multiple of four bytes");
        assertEquals(glb.bytes.length, 28 + glb.jsonLength + glb.binLength,
                "chunk lengths must account for the whole file");

        String chunk = new String(glb.bytes, 20, glb.jsonLength, StandardCharsets.UTF_8);
        String json = chunk.replaceAll(" +$", "");
        assertTrue(json.startsWith("{") && json.endsWith("}"), "JSON chunk must be JSON");
        int jsonPadding = chunk.length() - json.length();
        assertTrue(jsonPadding < 4, "JSON chunk must be space padded to a four byte boundary");
        assertFalse(DATA_URI.matcher(json).find(), "GLB embeds its buffer, so it must not name a uri");
    }

    /**
     * The GLB BIN chunk has to hold exactly the bytes the JSON container embeds as a
     * base64 data URI, and both containers have to agree on everything else.
     */
    @Test
    public void glbBinChunkMatchesGltfBuffer() throws IOException {
        assumeTrue(Files.isRegularFile(FIXTURE), "fixture " + FIXTURE + " not present");
        Glb glb = Glb.parse(export(GltfExporter.Format.GLB));
        String gltf = new String(export(GltfExporter.Format.GLTF), StandardCharsets.UTF_8);

        Matcher uri = DATA_URI.matcher(gltf);
        assertTrue(uri.find(), "expected a base64 data URI buffer in the gltf export");
        byte[] embedded = Base64.getDecoder().decode(uri.group(1));

        assertEquals(embedded.length, glb.binLength, "BIN length must match the embedded buffer");
        assertArrayEquals(embedded, glb.bin, "BIN chunk must be byte identical to the gltf buffer");

        // The data URI is encoded a stage at a time, so it must also match a single-shot
        // encoding character for character: no chunk boundary may add padding or split a group.
        assertEquals(Base64.getEncoder().encodeToString(glb.bin), uri.group(1),
                "the embedded buffer must be encoded as one continuous base64 run");

        // The declared BIN length already includes the NUL padding that aligns it.
        assertTrue(glb.trailingPadding.length == 0, "chunk lengths must account for the whole file");
        int binPadding = (4 - (embedded.length & 3)) & 3;
        byte[] zeros = new byte[binPadding];
        byte[] tail = new byte[binPadding];
        System.arraycopy(glb.bin, glb.bin.length - binPadding, tail, 0, binPadding);
        assertArrayEquals(zeros, tail, "BIN chunk must be NUL padded to a four byte boundary");

        // The JSON container's buffer carries a "uri" the GLB chunk omits; it comes first
        // in the object, so drop it (and its trailing comma) before comparing.
        String gltfJson = gltf.replaceAll("\"uri\":\"data:[^\"]*\",", "");
        assertEquals(gltfJson, new String(glb.bytes, 20, glb.jsonLength, StandardCharsets.UTF_8)
                        .replaceAll(" +$", ""),
                "both containers must agree on accessors and buffer views");
    }

    private byte[] export(GltfExporter.Format format) throws IOException {
        JtReader reader = new JtReader();
        reader.startReading(FIXTURE);
        List<TreeNode> roots = reader.getRootNodes();
        assumeTrue(!roots.isEmpty(), "fixture produced no scene graph");

        Path out = Files.createTempFile("voyager-glb-", format.extension());
        try {
            GltfExporter.export(roots, out, "finest", GltfExporter.NormalMode.NORMALIZED, format);
            return Files.readAllBytes(out);
        } finally {
            Files.deleteIfExists(out);
        }
    }

    /** The GLB container split into its header fields, JSON chunk and BIN chunk. */
    private static final class Glb {
        final byte[] bytes;
        final int magic;
        final int version;
        final int totalLength;
        final int jsonLength;
        final int jsonType;
        final int binLength;
        final int binType;
        final byte[] bin;
        final byte[] trailingPadding;

        Glb(byte[] bytes) {
            this.bytes = bytes;
            ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            this.magic = buffer.getInt();
            this.version = buffer.getInt();
            this.totalLength = buffer.getInt();
            // The BIN chunk header follows the JSON chunk body, so its offset depends
            // on the JSON length and cannot be read straight from the file header.
            this.jsonLength = buffer.getInt();
            this.jsonType = buffer.getInt();
            buffer.position(20 + jsonLength);
            this.binLength = buffer.getInt();
            this.binType = buffer.getInt();
            this.bin = new byte[binLength];
            buffer.get(bin);
            this.trailingPadding = new byte[bytes.length - buffer.position()];
            buffer.get(trailingPadding);
        }

        static Glb parse(byte[] bytes) {
            return new Glb(bytes);
        }
    }
}