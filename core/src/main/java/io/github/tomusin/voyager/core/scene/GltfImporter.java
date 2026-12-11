package io.github.tomusin.voyager.core.scene;

import com.dslplatform.json.JsonReader;

import io.github.tomusin.voyager.core.Diagnostic;
import io.github.tomusin.voyager.core.Matrix4x4f;
import io.github.tomusin.voyager.core.geometry.PrimitiveTopology;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reads a {@code .glb} or {@code .gltf} file into a {@link SceneGraph}.
 *
 * <p>The two containers are one format: {@code .glb} wraps the same JSON document in a binary
 * envelope with a chunk of payload, {@code .gltf} keeps the JSON in a text file and points at the
 * payload with a {@code uri}. Both are handled here, and {@link #importFile(Path)} picks between
 * them by looking at the bytes rather than the extension, so a mislabelled file still imports.
 *
 * <p>Like the JT reader, the importer never puts geometry on the Java heap. The payload of every
 * {@link Buffer} is copied into the arena owned by the returned {@link SceneGraph} in staged reads,
 * and accessors are resolved against it lazily through {@link ElementChannel}. A 250 MB {@code
 * .glb} therefore costs one copy of its payload, off-heap, and nothing proportional to it on the
 * heap.
 *
 * <p>Anything Voyager does not model yet — skins, animations, cameras, textures, materials beyond
 * the PBR factors — is reported as a {@link Diagnostic} and skipped rather than guessed at or
 * rejected, so a file that uses them still imports its geometry.
 *
 * <p>The importer is stateless and safe to reuse. Instances hold no resources; every {@code
 * import*} call returns an independent {@link SceneGraph} that the caller must close.
 */
public final class GltfImporter {

    /** Container extension of the binary glTF form. */
    public static final String GLB_EXTENSION = ".glb";

    private static final int GLB_MAGIC = 0x46546C67;
    private static final int GLB_VERSION = 2;
    private static final int GLB_JSON_CHUNK = 0x4E4F534A;
    private static final int GLB_BIN_CHUNK = 0x004E4942;
    private static final int GLB_HEADER_BYTES = 12;
    private static final int GLB_CHUNK_HEADER_BYTES = 8;

    /** Payload is staged through a buffer this size, so importing never allocates per file size. */
    private static final int STAGE_BYTES = 64 * 1024;

    /**
     * Payload this large or larger is mapped instead of copied. A copy has to be committed before the
     * first byte can be read, so a 250 MB chunk is 250 MB of resident memory on top of whatever the
     * caller derives from it; a mapping is demand paged, and the pages the reader never touches never
     * cost anything. Below the threshold the page faults cost more than the copy is worth, and the
     * bytes stay in the graph's arena, so closing the graph remains the one operation that releases
     * everything.
     */
    private static final long MAP_THRESHOLD_BYTES = 16L * 1024 * 1024;

    private static final String DATA_URI_PREFIX = "data:";
    private static final String BASE64_MARKER = ";base64,";

    /**
     * Reads whichever container the file turns out to be.
     *
     * @throws GltfParseException if the container or document is malformed
     */
    public SceneGraph importFile(Path path) {
        ByteBuffer header = ByteBuffer.allocate(GLB_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        int read;
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
            read = readFully(channel, header, 0);
        } catch (IOException exc) {
            throw new GltfParseException("Datei konnte nicht gelesen werden: " + path, exc);
        }
        if (read >= GLB_HEADER_BYTES
                && header.getInt(0) == GLB_MAGIC
                && header.getInt(4) == GLB_VERSION) {
            return importGlb(path);
        }
        return importGltf(path);
    }

    /**
     * Reads a binary glTF file: the 12-byte header, the JSON chunk and the payload chunk.
     *
     * @throws GltfParseException if the container is malformed
     */
    public SceneGraph importGlb(Path path) {
        Arena arena = Arena.ofShared();
        try {
            byte[] json;
            long binOffset;
            long binLength;
            try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
                long fileSize = channel.size();
                ByteBuffer header = ByteBuffer.allocate(GLB_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
                if (readFully(channel, header, 0) < GLB_HEADER_BYTES) {
                    throw new GltfParseException("Die Datei ist zu kurz für einen glTF-Header");
                }
                int magic = header.getInt(0);
                int version = header.getInt(4);
                long totalLength = header.getInt(8) & 0xFFFFFFFFL;
                if (magic != GLB_MAGIC) {
                    throw new GltfParseException("Kein glTF-Container: magische Bytes sind 0x"
                            + Integer.toHexString(magic) + ", erwartet 0x" + Integer.toHexString(GLB_MAGIC));
                }
                if (version != GLB_VERSION) {
                    throw new GltfParseException("glTF-Container Version " + version + " wird nicht unterstützt");
                }
                if (totalLength > fileSize) {
                    throw new GltfParseException("Der Header behauptet " + totalLength
                            + " Bytes, die Datei ist nur " + fileSize + " Bytes lang");
                }

                long cursor = GLB_HEADER_BYTES;
                long jsonOffset = -1;
                json = null;
                binOffset = -1;
                binLength = 0;
                while (cursor + GLB_CHUNK_HEADER_BYTES <= fileSize) {
                    ByteBuffer chunkHeader =
                            ByteBuffer.allocate(GLB_CHUNK_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
                    if (readFully(channel, chunkHeader, cursor) < GLB_CHUNK_HEADER_BYTES) {
                        break;
                    }
                    long chunkLength = chunkHeader.getInt(0) & 0xFFFFFFFFL;
                    int chunkType = chunkHeader.getInt(4);
                    long chunkBody = cursor + GLB_CHUNK_HEADER_BYTES;
                    if (chunkBody + chunkLength > fileSize) {
                        throw new GltfParseException("Chunk 0x" + Integer.toHexString(chunkType) + " bei Offset "
                                + cursor + " ragt " + (chunkBody + chunkLength - fileSize)
                                + " Bytes über das Dateiende hinaus");
                    }
                    if (chunkType == GLB_JSON_CHUNK) {
                        if (json != null) {
                            throw new GltfParseException("Mehr als ein JSON-Chunk");
                        }
                        if (chunkLength > Integer.MAX_VALUE - 8) {
                            throw new GltfParseException("Der JSON-Chunk ist mit " + chunkLength + " Bytes zu groß");
                        }
                        ByteBuffer jsonBuffer = ByteBuffer.allocate((int) chunkLength);
                        if (readFully(channel, jsonBuffer, chunkBody) < chunkLength) {
                            throw new GltfParseException("Der JSON-Chunk ist abgeschnitten");
                        }
                        json = jsonBuffer.array();
                        jsonOffset = chunkBody;
                    } else if (chunkType == GLB_BIN_CHUNK) {
                        if (binOffset >= 0) {
                            throw new GltfParseException("Mehr als ein BIN-Chunk");
                        }
                        binOffset = chunkBody;
                        binLength = chunkLength;
                    }
                    // Chunks are padded to a 4-byte boundary; the padding belongs to the chunk.
                    cursor = chunkBody + roundUp4(chunkLength);
                }
                if (json == null) {
                    throw new GltfParseException("Der Container hat keinen JSON-Chunk"
                            + (jsonOffset < 0 ? "" : " bei Offset " + jsonOffset));
                }
            }

            List<Diagnostic> diagnostics = new ArrayList<>();
            Map<String, Object> document = parseJson(json);
            MemorySegment glbBin = MemorySegment.NULL;
            if (binLength > 0) {
                if (binLength > Integer.MAX_VALUE - 8) {
                    throw new GltfParseException("Der BIN-Chunk ist mit " + binLength + " Bytes zu groß");
                }
                if (binLength >= MAP_THRESHOLD_BYTES) {
                    glbBin = mapPayload(path, binOffset, binLength);
                } else {
                    glbBin = arena.allocate(binLength);
                    try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
                        copyInto(channel, binOffset, binLength, glbBin);
                    }
                }
            }
            return new Model(arena, diagnostics, glbBin, binLength).build(document, path);
        } catch (RuntimeException exc) {
            arena.close();
            throw exc;
        } catch (IOException exc) {
            arena.close();
            throw new GltfParseException("Datei konnte nicht gelesen werden: " + path, exc);
        }
    }

    /**
     * Maps the payload chunk instead of copying it.
     *
     * <p>A glTF reader only ever reads the payload, and a hub consumer repacks the few streams it
     * keeps into its own arena, so a committed copy of a 250 MB chunk would only overlap the result.
     * A mapping is paged by the OS, which keeps the peak near the size of the geometry actually kept.
     * The mapping is released by the buffer's cleaner once it is unreachable, not by the arena, so it
     * outlives {@link SceneGraph#close()} by design; the file may be deleted while mapped.
     */
    private static MemorySegment mapPayload(Path path, long offset, long length) throws IOException {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
            return MemorySegment.ofBuffer(channel.map(FileChannel.MapMode.READ_ONLY, offset, length));
        }
    }

    /**
     * Reads a text glTF file, resolving each buffer's {@code uri} against the file's directory.
     *
     * <p>Absolute URIs and {@code http:} URIs cannot be resolved locally; those buffers are
     * reported and skipped, and the accessors that need them are dropped with their own
     * diagnostics. Embedded {@code data:} URIs and sibling files work.
     *
     * @throws GltfParseException if the document is malformed
     */
    public SceneGraph importGltf(Path path) {
        Arena arena = Arena.ofShared();
        try {
            byte[] json = Files.readAllBytes(path);
            List<Diagnostic> diagnostics = new ArrayList<>();
            Map<String, Object> document = parseJson(json);
            return new Model(arena, diagnostics, MemorySegment.NULL, 0).build(document, path);
        } catch (RuntimeException exc) {
            arena.close();
            throw exc;
        } catch (IOException exc) {
            arena.close();
            throw new GltfParseException("Datei konnte nicht gelesen werden: " + path, exc);
        }
    }

    // ------------------------------------------------------------------ JSON

    private static final JsonReader.ReadObject<String> KEYS = JsonReader::readString;

    /**
     * Reads any JSON value into {@link String}, {@link Integer}, {@link Long}, {@link Double},
     * {@link Boolean}, {@link LinkedHashMap} or {@link ArrayList}, keeping document order.
     *
     * <p>{@link JsonReader#readNumber()} hands back its internal scratch array, which is longer
     * than the number and still holds the digits of the previous one, so the text is cut by how far
     * the reader advanced rather than by scanning for a terminator.
     */
    private static final JsonReader.ReadObject<Object> VALUES = new JsonReader.ReadObject<Object>() {
        @Override
        public Object read(JsonReader reader) throws IOException {
            switch (reader.last()) {
                case '"':
                    return reader.readString();
                case '{':
                    return reader.readMap(KEYS, this);
                case '[':
                    return reader.readCollection(this);
                case 'n':
                    reader.wasNull();
                    return null;
                case 't':
                    reader.wasTrue();
                    return Boolean.TRUE;
                case 'f':
                    reader.wasFalse();
                    return Boolean.FALSE;
                default:
                    long start = reader.positionInStream();
                    char[] digits = reader.readNumber();
                    int scanned = (int) (reader.positionInStream() - start) + 1;
                    String text = numberText(digits, scanned);
                    if (text.indexOf('.') < 0 && text.indexOf('e') < 0 && text.indexOf('E') < 0) {
                        long asLong = Long.parseLong(text);
                        if (asLong >= Integer.MIN_VALUE && asLong <= Integer.MAX_VALUE) {
                            return (int) asLong;
                        }
                        return asLong;
                    }
                    return Double.parseDouble(text);
            }
        }

        /**
         * Cuts the number out of the reader's scratch array. The scanned run ends at the delimiter
         * that follows the number, so in a pretty-printed document it also holds the newline and
         * indentation between the value and that delimiter; the scratch array beyond it still holds
         * the digits of earlier numbers.
         */
        private static String numberText(char[] digits, int scanned) {
            int end = 0;
            while (end < scanned && isNumberChar(digits[end])) {
                end++;
            }
            return new String(digits, 0, end);
        }

        private static boolean isNumberChar(char c) {
            return c >= '0' && c <= '9' || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E';
        }
    };

    private static Map<String, Object> parseJson(byte[] json) {
        JsonReader<Object> reader = new JsonReader<>(json, null);
        try {
            if (reader.getNextToken() != '{') {
                throw reader.newParseError("Erwartet '{' am Anfang des Dokuments");
            }
            return reader.readMap(KEYS, VALUES);
        } catch (IOException exc) {
            throw new GltfParseException("Das JSON konnte nicht gelesen werden: " + exc.getMessage(), exc);
        }
    }

    // ------------------------------------------------------------- container

    private static long roundUp4(long value) {
        return (value + 3) & ~3L;
    }

    /** Fills {@code buffer} from {@code offset}, returning how many bytes were actually read. */
    private static int readFully(FileChannel channel, ByteBuffer buffer, long offset) throws IOException {
        int total = 0;
        while (buffer.hasRemaining()) {
            int read = channel.read(buffer, offset + total);
            if (read < 0) {
                break;
            }
            total += read;
        }
        return total;
    }

    /** Copies {@code length} bytes of {@code channel} into {@code target} in staged reads. */
    private static void copyInto(FileChannel channel, long offset, long length, MemorySegment target)
            throws IOException {
        ByteBuffer stage = ByteBuffer.allocate((int) Math.min(length, STAGE_BYTES));
        long done = 0;
        while (done < length) {
            stage.clear();
            stage.limit((int) Math.min(stage.capacity(), length - done));
            int read = channel.read(stage, offset + done);
            if (read < 0) {
                throw new GltfParseException("Die Datei endete nach " + done + " von " + length + " Bytes");
            }
            stage.flip();
            target.asSlice(done, stage.remaining()).asByteBuffer().put(stage);
            done += stage.limit();
        }
    }

    // ----------------------------------------------------------------- model

    /** One import in progress: the arena, the diagnostics and the lists being filled. */
    private static final class Model {

        private final Arena arena;
        private final List<Diagnostic> diagnostics;
        private final MemorySegment glbBin;
        private final long glbBinLength;
        private Map<String, Object> document;

        private final List<Buffer> buffers = new ArrayList<>();
        private final List<BufferView> views = new ArrayList<>();
        private final List<Accessor> accessors = new ArrayList<>();
        private final List<Material> materials = new ArrayList<>();
        private final List<Mesh> meshes = new ArrayList<>();
        private final List<Node> nodes = new ArrayList<>();
        private final List<int[]> scenes = new ArrayList<>();

        private Path source;
        private int sceneIndex = -1;
        private String assetVersion;
        private String assetGenerator;
        private List<String> extensionsUsed = List.of();
        private List<String> extensionsRequired = List.of();

        Model(Arena arena, List<Diagnostic> diagnostics, MemorySegment glbBin, long glbBinLength) {
            this.arena = arena;
            this.diagnostics = diagnostics;
            this.glbBin = glbBin;
            this.glbBinLength = glbBinLength;
        }

        SceneGraph build(Map<String, Object> document, Path source) {
            this.document = document;
            this.source = source;

            Map<String, Object> asset = objectOrNull(document.get("asset"));
            if (asset == null) {
                diagnostics.add(Diagnostic.warning("gltf.asset", "Das Dokument hat kein asset-Objekt"));
            } else {
                assetVersion = string(asset, "version");
                assetGenerator = string(asset, "generator");
            }
            extensionsUsed = stringList(document.get("extensionsUsed"));
            extensionsRequired = stringList(document.get("extensionsRequired"));
            for (String required : extensionsRequired) {
                diagnostics.add(Diagnostic.warning("gltf.extension",
                        "Die Erweiterung '" + required + "' wird als erforderlich erklärt, aber nicht "
                                + "unterstützt; die betroffenen Elemente werden übersprungen"));
            }

            buffers();
            views();
            accessors();
            materials();
            meshes();
            nodes();
            scenes(document);
            skipped(document);

            return new SceneGraph(arena, buffers, views, accessors, materials, meshes, nodes, scenes,
                    sceneIndex, assetVersion, assetGenerator, extensionsUsed, extensionsRequired,
                    diagnostics);
        }

        private void buffers() {
            List<Object> declared = list(document().get("buffers"));
            for (int index = 0; index < declared.size(); index++) {
                Map<String, Object> entry = object(declared.get(index), "buffers[" + index + "]");
                String name = string(entry, "name");
                long byteLength = longValue(entry, "byteLength", "buffers[" + index + "]");
                String uri = string(entry, "uri");

                MemorySegment data = null;
                long available = 0;
                if (uri == null) {
                    if (glbBin == MemorySegment.NULL || glbBinLength == 0) {
                        diagnostics.add(Diagnostic.error("gltf.buffer",
                                "Buffer " + index + " hat keine uri, aber der Container hat keinen BIN-Chunk"));
                    } else {
                        // The whole BIN chunk is kept: views may address any part of it, and a document
                        // is allowed to declare buffer 0 shorter than the chunk.
                        data = glbBin;
                        available = glbBinLength;
                    }
                } else if (uri.startsWith(DATA_URI_PREFIX)) {
                    data = decodeDataUri(uri, index);
                    if (data != null) {
                        available = data.byteSize();
                    }
                } else {
                    Path sidecar = resolve(uri);
                    if (sidecar == null) {
                        diagnostics.add(Diagnostic.error("gltf.buffer",
                                "Buffer " + index + " zeigt auf '" + uri + "', das nicht als Datei neben "
                                        + source.getFileName() + " gefunden wurde"));
                    } else {
                        try {
                            long size = Files.size(sidecar);
                            if (size == 0) {
                                data = MemorySegment.NULL;
                            } else if (size >= MAP_THRESHOLD_BYTES && size <= Integer.MAX_VALUE - 8L) {
                                data = mapPayload(sidecar, 0, size);
                            } else {
                                // A mapping is addressed by an int, so an oversized sibling is copied instead.
                                data = arena.allocate(size);
                                try (FileChannel channel = FileChannel.open(sidecar, StandardOpenOption.READ)) {
                                    copyInto(channel, 0, size, data);
                                }
                            }
                            available = data.byteSize();
                        } catch (IOException exc) {
                            diagnostics.add(Diagnostic.error("gltf.buffer",
                                    "Buffer " + index + " (" + uri + ") konnte nicht gelesen werden: "
                                            + exc.getMessage()));
                        }
                    }
                }

                if (data == null) {
                    buffers.add(emptyBuffer(index, name, uri));
                    continue;
                }
                if (byteLength > available) {
                    diagnostics.add(Diagnostic.warning("gltf.buffer",
                            "Buffer " + index + " erklärt " + byteLength + " Bytes, aber es liegen nur "
                                    + available + " vor"));
                }
                buffers.add(new Buffer(index, name, byteLength, uri, data));
            }
        }

        /**
         * A buffer whose bytes could not be resolved. It still occupies its document slot so every
         * later buffer keeps its number; its window is empty, so any view into it fails its range
         * check and the accessors hanging off those views are dropped in turn.
         */
        private Buffer emptyBuffer(int index, String name, String uri) {
            return new Buffer(index, name, 0, uri, MemorySegment.NULL);
        }

        private MemorySegment decodeDataUri(String uri, int index) {
            int marker = uri.indexOf(BASE64_MARKER);
            if (marker < 0) {
                diagnostics.add(Diagnostic.error("gltf.buffer",
                        "Buffer " + index + " hat eine data-URI ohne ';base64,'"));
                return null;
            }
            byte[] decoded;
            try {
                decoded = Base64.getDecoder().decode(uri.substring(marker + BASE64_MARKER.length()));
            } catch (IllegalArgumentException exc) {
                diagnostics.add(Diagnostic.error("gltf.buffer",
                        "Buffer " + index + " enthält ungültiges Base64: " + exc.getMessage()));
                return null;
            }
            MemorySegment segment = arena.allocate(Math.max(decoded.length, 1));
            segment.asByteBuffer().put(decoded);
            return segment;
        }

        /** Resolves a buffer uri against the document's directory; {@code null} when not a local file. */
        private Path resolve(String uri) {
            if (uri.isEmpty() || uri.startsWith("/") || uri.contains("://")) {
                return null;
            }
            String name = uri;
            int query = name.indexOf('?');
            if (query >= 0) {
                name = name.substring(0, query);
            }
            int fragment = name.indexOf('#');
            if (fragment >= 0) {
                name = name.substring(0, fragment);
            }
            try {
                Path directory = source.toAbsolutePath().getParent();
                Path resolved = directory == null
                        ? Path.of(name)
                        : directory.resolve(name.replace('/', java.io.File.separatorChar)).normalize();
                return Files.isRegularFile(resolved) ? resolved : null;
            } catch (InvalidPathException exc) {
                return null;
            }
        }

        private void views() {
            List<Object> declared = list(document().get("bufferViews"));
            for (int index = 0; index < declared.size(); index++) {
                Map<String, Object> entry = object(declared.get(index), "bufferViews[" + index + "]");
                String where = "bufferViews[" + index + "]";
                int bufferIndex = integer(entry, "buffer", where);
                long byteOffset = longValue(entry, "byteOffset", where);
                long byteLength = longValue(entry, "byteLength", where);
                int byteStride = entry.containsKey("byteStride") ? integer(entry, "byteStride", where) : 0;
                int target = entry.containsKey("target") ? integer(entry, "target", where) : 0;

                if (bufferIndex < 0 || bufferIndex >= buffers.size()) {
                    diagnostics.add(Diagnostic.error("gltf.bufferView",
                            where + " zeigt auf Buffer " + bufferIndex + ", den es nicht gibt"));
                    views.add(emptyView(index));
                    continue;
                }
                Buffer buffer = buffers.get(bufferIndex);
                long capacity = buffer.data() == MemorySegment.NULL ? 0 : buffer.data().byteSize();
                if (byteOffset < 0 || byteOffset + byteLength > capacity) {
                    diagnostics.add(Diagnostic.error("gltf.bufferView",
                            where + " (Offset " + byteOffset + ", Länge " + byteLength + ") liegt außerhalb von "
                                    + "Buffer " + bufferIndex + " mit " + capacity + " Bytes"));
                    views.add(emptyView(index));
                    continue;
                }
                if (byteStride < 0 || byteStride > 255) {
                    diagnostics.add(Diagnostic.error("gltf.bufferView",
                            where + " hat einen unzulässigen byteStride von " + byteStride));
                    views.add(emptyView(index));
                    continue;
                }
                views.add(new BufferView(index, bufferIndex, byteOffset, byteLength, byteStride, target));
            }
        }

        /**
         * A view that failed validation. It keeps its document number and is empty, so every accessor
         * that names it is dropped by the count check in {@link Accessor#channel(SceneGraph)}.
         */
        private BufferView emptyView(int index) {
            return new BufferView(index, 0, 0, 0, 0, 0);
        }

        private void accessors() {
            List<Object> declared = list(document().get("accessors"));
            for (int index = 0; index < declared.size(); index++) {
                Map<String, Object> entry = object(declared.get(index), "accessors[" + index + "]");
                String where = "accessors[" + index + "]";
                String name = string(entry, "name");
                if (entry.containsKey("sparse")) {
                    diagnostics.add(Diagnostic.warning("gltf.accessor",
                            where + " ist ein sparse Accessor; sparse wird nicht gelesen"));
                    accessors.add(emptyAccessor(index, name));
                    continue;
                }
                int viewIndex = entry.containsKey("bufferView") ? integer(entry, "bufferView", where) : -1;
                // byteOffset is optional and defaults to 0, which is common in hand-written documents.
                long byteOffset = entry.containsKey("byteOffset") ? longValue(entry, "byteOffset", where) : 0;
                int code = integer(entry, "componentType", where);
                ComponentType componentType = ComponentType.fromCode(code);
                if (componentType == null) {
                    diagnostics.add(Diagnostic.error("gltf.accessor",
                            where + " hat componentType " + code + ", kein glTF-Wert"));
                    accessors.add(emptyAccessor(index, name));
                    continue;
                }
                ElementType elementType = ElementType.fromName(string(entry, "type"));
                if (elementType == null) {
                    diagnostics.add(Diagnostic.error("gltf.accessor",
                            where + " hat type '" + string(entry, "type") + "', kein glTF-Wert"));
                    accessors.add(emptyAccessor(index, name));
                    continue;
                }
                long count = longValue(entry, "count", where);
                if (count < 0 || count > Integer.MAX_VALUE) {
                    diagnostics.add(Diagnostic.error("gltf.accessor",
                            where + " hat count " + count + ", das nicht darstellbar ist"));
                    accessors.add(emptyAccessor(index, name));
                    continue;
                }
                if (byteOffset < 0 || byteOffset > Integer.MAX_VALUE) {
                    diagnostics.add(Diagnostic.error("gltf.accessor",
                            where + " hat byteOffset " + byteOffset + ", das nicht darstellbar ist"));
                    accessors.add(emptyAccessor(index, name));
                    continue;
                }
                if (viewIndex >= views.size()) {
                    diagnostics.add(Diagnostic.error("gltf.accessor",
                            where + " zeigt auf bufferView " + viewIndex + ", den es nicht gibt"));
                    accessors.add(emptyAccessor(index, name));
                    continue;
                }
                boolean normalized = bool(entry, "normalized");
                accessors.add(new Accessor(index, name, viewIndex, (int) byteOffset, componentType,
                        (int) count, elementType, normalized,
                        floatArray(entry, "min", -1), floatArray(entry, "max", -1)));
            }
        }

        /**
         * An accessor that could not be read. It keeps its document number so the primitives and nodes
         * that name it still resolve, and it has no elements, so the primitive holding it is dropped.
         */
        private Accessor emptyAccessor(int index, String name) {
            return new Accessor(index, name, -1, 0, ComponentType.FLOAT, 0, ElementType.SCALAR, false, null, null);
        }

        private void materials() {
            List<Object> declared = list(document().get("materials"));
            for (int index = 0; index < declared.size(); index++) {
                Map<String, Object> entry = object(declared.get(index), "materials[" + index + "]");
                String name = string(entry, "name");
                Map<String, Object> pbr = objectOrNull(entry.get("pbrMetallicRoughness"));
                float[] baseColor = pbr == null ? null : floatArray(pbr, "baseColorFactor", 4);
                float metallic = pbr == null || !pbr.containsKey("metallicFactor")
                        ? 1.0f
                        : (float) number(pbr, "metallicFactor", "materials[" + index + "]");
                float roughness = pbr == null || !pbr.containsKey("roughnessFactor")
                        ? 1.0f
                        : (float) number(pbr, "roughnessFactor", "materials[" + index + "]");
                float[] emissive = floatArray(entry, "emissiveFactor", 3);
                boolean doubleSided = bool(entry, "doubleSided");
                materials.add(new Material(index, name, baseColor, metallic, roughness, emissive, doubleSided));
            }
        }

        private void meshes() {
            List<Object> declared = list(document().get("meshes"));
            for (int index = 0; index < declared.size(); index++) {
                Map<String, Object> entry = object(declared.get(index), "meshes[" + index + "]");
                String name = string(entry, "name");
                List<Primitive> primitives = new ArrayList<>();
                for (Object raw : list(entry.get("primitives"))) {
                    Map<String, Object> primitive = object(raw, "meshes[" + index + "].primitives");
                    Map<String, Object> attributes = objectOrNull(primitive.get("attributes"));
                    Accessor positions = attributes == null ? null
                            : accessor(integer(attributes, "POSITION",
                                    "meshes[" + index + "].primitives.attributes"));
                    Accessor normals = attributes == null || !attributes.containsKey("NORMAL")
                            ? null
                            : accessor(integer(attributes, "NORMAL", "meshes[" + index + "].primitives.attributes"));
                    Accessor indices = primitive.containsKey("indices")
                            ? accessor(integer(primitive, "indices", "meshes[" + index + "]"))
                            : null;
                    int materialIndex = primitive.containsKey("material")
                            ? integer(primitive, "material", "meshes[" + index + "]")
                            : -1;
                    int mode = primitive.containsKey("mode")
                            ? integer(primitive, "mode", "meshes[" + index + "]")
                            : PrimitiveTopology.TRIANGLES.gltfMode();
                    PrimitiveTopology topology = PrimitiveTopology.fromGltfMode(mode);
                    if (topology == null) {
                        diagnostics.add(Diagnostic.warning("gltf.topology",
                                "Primitive in Mesh " + index + " hat Modus " + mode
                                        + "; es werden Dreiecke angenommen"));
                        topology = PrimitiveTopology.TRIANGLES;
                    }
                    if (attributes != null) {
                        noteUnmodelled(attributes);
                    }
                    if (!isUsable(positions)) {
                        // A primitive without readable positions has no vertex count, so nothing can be
                        // drawn from it. The mesh keeps its number and simply ends up with fewer
                        // primitives.
                        diagnostics.add(Diagnostic.error("gltf.primitive",
                                "Primitive in Mesh " + index + " hat keine lesbaren POSITION-Werte; sie wird "
                                        + "übersprungen"));
                        continue;
                    }
                    if (indices != null && !isUsable(indices)) {
                        diagnostics.add(Diagnostic.warning("gltf.primitive",
                                "Primitive in Mesh " + index + " hat unlesbare Indizes; sie wird ohne Indizes "
                                        + "gelesen"));
                        indices = null;
                    }
                    if (normals != null && !isUsable(normals)) {
                        diagnostics.add(Diagnostic.warning("gltf.primitive",
                                "Primitive in Mesh " + index + " hat unlesbare NORMAL-Werte; sie werden "
                                        + "übergangen"));
                        normals = null;
                    }
                    primitives.add(new Primitive(topology, positions, normals, indices, materialIndex));
                }
                meshes.add(new Mesh(index, name, primitives));
            }
        }

        /** True when an accessor exists, draws from a buffer view, and has at least one element. */
        private static boolean isUsable(Accessor accessor) {
            return accessor != null && accessor.isBufferBacked() && accessor.count() > 0;
        }

        private void nodes() {
            List<Object> declared = list(document().get("nodes"));
            for (int index = 0; index < declared.size(); index++) {
                Map<String, Object> entry = object(declared.get(index), "nodes[" + index + "]");
                String where = "nodes[" + index + "]";
                String name = string(entry, "name");
                int meshIndex = entry.containsKey("mesh") ? integer(entry, "mesh", where) : -1;
                float[] translation = floatArray(entry, "translation", 3);
                float[] rotation = floatArray(entry, "rotation", 4);
                float[] scale = floatArray(entry, "scale", 3);
                float[] flat = floatArray(entry, "matrix", 16);
                Matrix4x4f matrix = null;
                if (flat != null) {
                    // glTF stores matrices column-major, which is Matrix4x4f's declaration order.
                    matrix = new Matrix4x4f(flat[0], flat[1], flat[2], flat[3], flat[4], flat[5], flat[6], flat[7],
                            flat[8], flat[9], flat[10], flat[11], flat[12], flat[13], flat[14], flat[15]);
                }
                List<Object> children = list(entry.get("children"));
                int[] childIndices = new int[children.size()];
                for (int i = 0; i < children.size(); i++) {
                    childIndices[i] = intValue(children.get(i), where + ".children");
                }
                for (String unsupported : List.of("skin", "camera", "weights")) {
                    if (entry.containsKey(unsupported)) {
                        diagnostics.add(Diagnostic.info("gltf.node",
                                where + " verwendet '" + unsupported + "', was nicht modelliert wird"));
                    }
                }
                nodes.add(new Node(index, name, meshIndex, translation, rotation, scale, matrix, childIndices));
            }
        }

        private void scenes(Map<String, Object> document) {
            if (document.containsKey("scene")) {
                sceneIndex = integer(document, "scene", "scene");
            }
            for (Object raw : list(document.get("scenes"))) {
                Map<String, Object> entry = object(raw, "scenes");
                List<Object> declared = list(entry.get("nodes"));
                int[] roots = new int[declared.size()];
                for (int i = 0; i < declared.size(); i++) {
                    roots[i] = intValue(declared.get(i), "scenes.nodes");
                }
                scenes.add(roots);
            }
        }

        private void skipped(Map<String, Object> document) {
            for (String feature : List.of("skins", "animations", "cameras", "samplers", "textures", "images")) {
                if (!list(document.get(feature)).isEmpty()) {
                    diagnostics.add(Diagnostic.info("gltf.unmodelled",
                            "Das Dokument verwendet '" + feature + "' (" + list(document.get(feature)).size()
                                    + " Einträge); diese Elemente werden nicht modelliert"));
                }
            }
            if (!unmodelledAttributes.isEmpty()) {
                diagnostics.add(Diagnostic.info("gltf.unmodelled",
                        "Weitere Attributnamen werden nicht modelliert: " + String.join(", ", unmodelledAttributes)));
            }
        }

        private final Set<String> unmodelledAttributes = new LinkedHashSet<>();

        private void noteUnmodelled(Map<String, Object> attributes) {
            for (String key : attributes.keySet()) {
                if (!"POSITION".equals(key) && !"NORMAL".equals(key)) {
                    unmodelledAttributes.add(key);
                }
            }
        }

        // ------------------------------------------------------- lookups

        private Accessor accessor(int index) {
            if (index < 0 || index >= accessors.size()) {
                return null;
            }
            return accessors.get(index);
        }

        private Map<String, Object> document() {
            return document;
        }
    }

    // ------------------------------------------------------- JSON accessors

    private static List<Object> list(Object value) {
        return value instanceof List<?> items ? cast(items) : List.of();
    }

    private static Map<String, Object> objectOrNull(Object value) {
        return value instanceof Map<?, ?> map ? cast(map) : null;
    }

    private static Map<String, Object> object(Object value, String where) {
        Map<String, Object> map = objectOrNull(value);
        if (map == null) {
            throw new GltfParseException(where + " ist kein Objekt");
        }
        return map;
    }

    private static String string(Map<String, Object> map, String key) {
        Object value = map.get(key);
        return value == null ? null : value.toString();
    }

    private static boolean bool(Map<String, Object> map, String key) {
        return Boolean.TRUE.equals(map.get(key));
    }

    private static double number(Map<String, Object> map, String key, String where) {
        Object value = map.get(key);
        if (value == null) {
            throw new GltfParseException(where + " fehlt '" + key + "'");
        }
        if (value instanceof Number numeric) {
            return numeric.doubleValue();
        }
        throw new GltfParseException(where + ": '" + key + "' ist keine Zahl, sondern " + value);
    }

    /**
     * Reads a whole-number field as a {@code long}. Byte lengths and offsets are {@code long} in the
     * model, so going through {@code double} would lose precision past 2^53.
     */
    private static long longValue(Map<String, Object> map, String key, String where) {
        Object value = map.get(key);
        if (value == null) {
            throw new GltfParseException(where + " fehlt '" + key + "'");
        }
        if (value instanceof Integer || value instanceof Long) {
            return ((Number) value).longValue();
        }
        if (value instanceof Number numeric) {
            double asDouble = numeric.doubleValue();
            if (asDouble == Math.rint(asDouble) && asDouble >= Long.MIN_VALUE && asDouble <= Long.MAX_VALUE) {
                return (long) asDouble;
            }
        }
        throw new GltfParseException(where + ": '" + key + "' erwartet eine Ganzzahl, gefunden " + value);
    }

    private static int integer(Map<String, Object> map, String key, String where) {
        return intValue(map.get(key), where + "." + key);
    }

    private static int intValue(Object value, String where) {
        if (value == null) {
            throw new GltfParseException(where + " fehlt");
        }
        if (value instanceof Integer index) {
            return index;
        }
        if (value instanceof Number numeric) {
            double asDouble = numeric.doubleValue();
            if (asDouble == Math.rint(asDouble) && asDouble >= Integer.MIN_VALUE && asDouble <= Integer.MAX_VALUE) {
                return (int) asDouble;
            }
        }
        throw new GltfParseException(where + " erwartet eine Ganzzahl, gefunden " + value);
    }

    private static List<String> stringList(Object value) {
        List<Object> items = list(value);
        if (items.isEmpty()) {
            return List.of();
        }
        List<String> names = new ArrayList<>(items.size());
        for (Object item : items) {
            names.add(item == null ? "" : item.toString());
        }
        return names;
    }

    /**
     * Reads an array of exactly {@code expected} numbers, or {@code null} when it is absent. A wrong
     * length is treated as absent rather than truncated, so a malformed triple cannot quietly become
     * a two-component one. Pass a negative {@code expected} to accept any length.
     */
    private static float[] floatArray(Map<String, Object> map, String key, int expected) {
        Object value = map.get(key);
        if (value == null) {
            return null;
        }
        List<Object> items = list(value);
        if (items.isEmpty() || (expected > 0 && items.size() != expected)) {
            return null;
        }
        float[] components = new float[items.size()];
        for (int i = 0; i < components.length; i++) {
            if (!(items.get(i) instanceof Number numeric)) {
                return null;
            }
            components[i] = numeric.floatValue();
        }
        return components;
    }

    @SuppressWarnings("unchecked")
    private static <T> T cast(Object value) {
        return (T) value;
    }
}
