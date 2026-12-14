package io.github.tomusin.voyager.core;

import io.github.tomusin.voyager.core.codec.DualVFMeshTopologyDecoder;
import io.github.tomusin.voyager.core.codec.DualVFMeshTopologyEncoder;
import io.github.tomusin.voyager.core.codec.Int32CdpWriter;
import io.github.tomusin.voyager.core.codec.JtHash;
import io.github.tomusin.voyager.core.codec.TopologicallyCompressedRepDataRecord;
import io.github.tomusin.voyager.core.codec.TopologicallyCompressedVertexRecordsRecord;
import io.github.tomusin.voyager.core.geometry.MeshView;
import io.github.tomusin.voyager.core.geometry.PrimitiveTopology;
import io.github.tomusin.voyager.utils.BitByteBuffer;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Writes a shape segment from a decoded hub mesh.
 *
 * <p>The hub keeps a shape as positions, triangles and normals. A JT file keeps the same shape as a
 * dual vertex-face symbol stream plus compressed attribute arrays, and the reader rebuilds the
 * triangles from the symbols. So writing a shape means running the coder backwards: the encoder in
 * {@link DualVFMeshTopologyEncoder} produces the symbols, this class packages them the way a real
 * writer does, and the reader's own decoder is what proves the result.
 *
 * <p>Only the topologically compressed tri-strip set shape LOD is written, because that is the only
 * encoded shape the reader links to the scene graph. A mesh the coder refuses is reported as a
 * warning rather than written as a corrupt shape, and so is any symbol stream the reader's own
 * decoder cannot walk back.
 *
 * <p>From JT 10.x on, coordinates and normals are stored as raw IEEE-754 words, which is what a
 * writer does when it has no quantization grid to offer: the quantizer's bit count is zero and the
 * reader hands the bits straight back as floats, so a round trip through the hub is exact. Before
 * JT 10.x the same arrays are stored as the exponent and mantissa streams the older reader expects.
 */
final class ShapeSegmentSynthesizer {

    /** Marks the end of a segment's element list. */
    private static final String END_OF_ELEMENTS = "{FFFFFFFF-FFFF-FFFF-FF-FF-FF-FF-FF-FF-FF-FF}";
    /** The only encoded shape the reader links to the scene graph. */
    private static final String SHAPE_LOD_GUID = "{10DD10AB-2AC8-11D1-9B-6B-00-80-C7-BB-59-97}";
    /**
     * The embedded element that carries the topologically compressed representation. It is not in
     * the specification; the reader recognises it by these exact bytes, so they are reproduced.
     */
    private static final String TOPOLOGY_ELEMENT_GUID = "{F830A5AD-BE4C-4FBC-9B-5F-B9-26-92-78-D2-E1}";

    private static final int SHAPE_LOD_TYPE_ID = 7;
    private static final int SHAPE_BASE_TYPE = 4;
    private static final int TOPOLOGY_BASE_TYPE = 9;
    private static final int TOPOLOGY_OBJECT_ID = 1;
    /** Position components, normals and vertex flags. */
    private static final long VERTEX_BINDINGS = 0x4AL;
    private static final int STREAM_CONTEXTS = 8;
    private static final int COMPONENTS = 3;
    /** Three quantizers, each a minimum, a maximum and a bit count. */
    private static final int QUANTIZER_BYTES = 27;

    private ShapeSegmentSynthesizer() {
    }

    /**
     * A synthesized segment; {@code segment} is null when the mesh could not be encoded. The stored
     * counts are what the segment actually holds, which can be fewer than the mesh offered: the coder
     * welds identical positions, and an area-less triangle is dropped.
     */
    record Result(byte[] segment, int objectId, List<String> warnings, int storedVertexCount,
            int storedTriangleCount) {
    }

    /**
     * Synthesizes one shape segment, segment header included.
     *
     * @param mesh         the decoded hub mesh to write
     * @param segmentGuid  identity for the segment; the reader links a shape to its node through it
     * @param objectId     the object id the owning node must reference as a child
     * @param order        the file's byte order
     * @param majorVersion the file's JT major version, which decides how the attribute masks are
     *                     packed and therefore how the streams must be laid out to read back
     */
    static Result synthesize(MeshView mesh, String segmentGuid, int objectId, ByteOrder order, int majorVersion) {
        List<String> warnings = new ArrayList<>();
        if (mesh.topology() != PrimitiveTopology.TRIANGLES) {
            return refused(warnings, "its topology is " + mesh.topology() + ", not triangles");
        }
        int indexCount = mesh.triangleCount();
        if (!mesh.hasPositions() || indexCount == 0 || indexCount % 3 != 0) {
            return refused(warnings, "it has no positions or no whole triangles");
        }

        int vertexCount = mesh.vertexCount();
        float[] coords = new float[COMPONENTS * vertexCount];
        for (int i = 0; i < vertexCount; i++) {
            coords[i] = mesh.x(i);
            coords[vertexCount + i] = mesh.y(i);
            coords[2 * vertexCount + i] = mesh.z(i);
        }
        // `triangleCount` counts indices, not triangles: three per triangle, and one per corner.
        int[] triangles = new int[indexCount];
        for (int i = 0; i < indexCount; i++) {
            triangles[i] = mesh.triangle(i);
        }
        // Exporters routinely emit a triangle whose three corners land on two distinct positions.
        // It covers no area, and the coder cannot fold it into a fan, so it is dropped rather than
        // costing the whole shape. `kept` names the surviving corners in the mesh's own index space,
        // which is where the normals are read from.
        int[] kept = new int[indexCount];
        int keptLength = 0;
        int[] weld = weldOfVertex(vertexCount, coords);
        for (int corner = 0; corner < indexCount; corner += 3) {
            int a = weld[triangles[corner]], b = weld[triangles[corner + 1]], c = weld[triangles[corner + 2]];
            if (a == b || b == c || a == c) {
                continue;
            }
            kept[keptLength++] = corner;
            kept[keptLength++] = corner + 1;
            kept[keptLength++] = corner + 2;
        }
        int dropped = indexCount - keptLength;
        if (dropped > 0) {
            warnings.add("Dropped " + dropped / 3 + " triangles that cover no area.");
            if (keptLength == 0) {
                return refused(warnings, "all " + indexCount / 3 + " of its triangles cover no area");
            }
            int[] survivors = new int[keptLength];
            for (int i = 0; i < keptLength; i++) {
                survivors[i] = triangles[kept[i]];
            }
            triangles = survivors;
            indexCount = keptLength;
        }

        float[] cornerNormals = null;
        if (mesh.hasNormals()) {
            int corners = indexCount;
            // A mesh can bind a normal to each corner or to each vertex. The coder works per corner,
            // so a per-vertex binding is expanded through the corner's own vertex index. The binding
            // is judged on the mesh as authored, before the area-less triangles were dropped.
            int authoredCorners = mesh.triangleCount();
            boolean perCorner = mesh.cornerCount() == authoredCorners && everyCornerHasANormal(mesh, authoredCorners);
            boolean perVertex = mesh.normalCount() == vertexCount;
            if (!perCorner && !perVertex) {
                return refused(warnings, "its " + mesh.normalCount() + " normals bind to neither the "
                        + authoredCorners + " corners nor the " + vertexCount + " vertices");
            }
            cornerNormals = new float[COMPONENTS * corners];
            for (int corner = 0; corner < corners; corner++) {
                int source = kept[corner];
                int normal = perCorner ? mesh.cornerNormal(source) : mesh.triangle(source);
                if (normal < 0 || normal >= mesh.normalCount()) {
                    return refused(warnings, "corner " + source + " has no normal to bind");
                }
                for (int component = 0; component < COMPONENTS; component++) {
                    cornerNormals[component * corners + corner] = mesh.normalComponent(normal, component);
                }
            }
        }

        DualVFMeshTopologyEncoder.Result encoded;
        try {
            encoded = DualVFMeshTopologyEncoder.encode(vertexCount, coords, triangles, cornerNormals, majorVersion);
        } catch (IllegalArgumentException | IllegalStateException refusedMesh) {
            return refused(warnings, refusedMesh.getMessage());
        }
        String undecodable = undecodable(encoded, triangles.length, order, majorVersion);
        if (undecodable != null) {
            return refused(warnings, undecodable);
        }
        return new Result(writeSegment(encoded, segmentGuid, objectId, order, warnings, majorVersion),
                objectId, warnings, encoded.positions().length / COMPONENTS, triangles.length / 3);
    }

    /**
     * Reads back the representation the coder produced and names the defect when the production
     * decoder cannot walk it. The coder's own invariants are not enough on their own: a stream the
     * coder believes is well formed can still leave the decoder's ring walk short of a face, and
     * such a segment would be unreadable in the written file. The attribute arrays are parsed too,
     * because the reader reaches them by chaining offsets out of the symbol streams, so a miscounted
     * stream there corrupts the read of everything after it. Returning {@code null} means the
     * representation decodes.
     */
    private static String undecodable(DualVFMeshTopologyEncoder.Result encoded, int triangleCount,
            ByteOrder order, int majorVersion) {
        // A coder face is a welded position, not an input vertex: a mesh that repeats a position per
        // corner (every glTF mesh does) stores each distinct one once. The counts the reader checks
        // against are therefore the coder's, never the caller's.
        int coordinateCount = encoded.positions().length / COMPONENTS;
        ByteArrayOutputStream body = new ByteArrayOutputStream(1024 + 4 * encoded.positions().length);
        byte[] rep = repBytes(encoded.streams(), majorVersion);
        body.write(rep, 0, rep.length);
        int vertexRecordsOffset = body.size();
        byte[] records = vertexRecordBytes(encoded, coordinateCount,
                (encoded.normals() == null ? 0 : encoded.normals().length) / COMPONENTS, majorVersion);
        body.write(records, 0, records.length);
        rep = body.toByteArray();

        ByteBuffer buffer = ByteBuffer.allocate(rep.length).order(order);
        buffer.put(rep);
        buffer.flip();
        BitByteBuffer bitBuffer = new BitByteBuffer(buffer);
        bitBuffer.setMajorVersion(majorVersion);
        try {
            TopologicallyCompressedRepDataRecord record =
                    TopologicallyCompressedRepDataRecord.fromByteBuffer(bitBuffer, 0);
            int[] decoded = DualVFMeshTopologyDecoder.decodeTriangleIndices(record, coordinateCount);
            if (decoded.length != triangleCount) {
                return "the decoder recovered " + decoded.length + " triangle indices where the coder wrote "
                        + triangleCount;
            }
            TopologicallyCompressedVertexRecordsRecord vertexRecords =
                    TopologicallyCompressedVertexRecordsRecord.fromByteBuffer(bitBuffer, vertexRecordsOffset);
            if (vertexRecords.numberOfTopologicalVertices() != coordinateCount) {
                return "the reader found " + vertexRecords.numberOfTopologicalVertices()
                        + " topological vertices where the coder wrote " + coordinateCount;
            }
            if (vertexRecords.jtEndIndex() != rep.length) {
                return "the attribute arrays end at " + vertexRecords.jtEndIndex() + " of " + rep.length
                        + " bytes, so a stored array is miscounted";
            }
            return null;
        } catch (IllegalArgumentException | IllegalStateException | IndexOutOfBoundsException defect) {
            return "its symbol streams did not decode: " + defect.getMessage();
        }
    }

    private static boolean everyCornerHasANormal(MeshView mesh, int corners) {
        for (int corner = 0; corner < corners; corner++) {
            if (mesh.cornerNormal(corner) < 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * Numbers the distinct positions of a mesh, using the same identity test the coder uses: the raw
     * bits of each coordinate. Two vertices that differ only in a sign of zero or in a NaN payload
     * are different positions there, so they have to be here too.
     */
    private static int[] weldOfVertex(int vertexCount, float[] coords) {
        Map<WeldPosition, Integer> welds = new HashMap<>();
        int[] weld = new int[vertexCount];
        int next = 0;
        for (int vertex = 0; vertex < vertexCount; vertex++) {
            WeldPosition key = new WeldPosition(
                    Float.floatToRawIntBits(coords[vertex]),
                    Float.floatToRawIntBits(coords[vertexCount + vertex]),
                    Float.floatToRawIntBits(coords[2 * vertexCount + vertex]));
            Integer got = welds.get(key);
            if (got == null) {
                got = next++;
                welds.put(key, got);
            }
            weld[vertex] = got;
        }
        return weld;
    }

    private record WeldPosition(int x, int y, int z) {
    }

    private static Result refused(List<String> warnings, String reason) {
        warnings.add("Skipped a shape that cannot be encoded: " + reason);
        return new Result(null, 0, warnings, 0, 0);
    }

    /**
     * Assembles the segment: header, outer element, the embedded topology element, the symbol
     * streams, the attribute arrays, the outer element's trailing version byte, and the terminator
     * that closes the element list.
     */
    private static byte[] writeSegment(DualVFMeshTopologyEncoder.Result encoded, String segmentGuid,
                                       int objectId, ByteOrder order, List<String> warnings, int majorVersion) {
        int normalValues = encoded.normals() == null ? 0 : encoded.normals().length;
        LsgSegmentSynthesizer.Out out =
                new LsgSegmentSynthesizer.Out(1024 + 8 * encoded.positions().length + 4 * normalValues, order);

        out.guid(segmentGuid);
        out.i32(SHAPE_LOD_TYPE_ID);
        int segmentLengthField = out.position();
        out.i32(0);

        int outerLengthField = out.position();
        out.i32(0);
        out.guid(SHAPE_LOD_GUID);
        out.u8(SHAPE_BASE_TYPE);
        out.i32(objectId);

        // Below JT 10.x every element version inside the shape is a signed 16-bit word, and the
        // topological representation is not wrapped in an embedded logical element.
        int versionWidth = majorVersion >= 10 ? 1 : 2;
        out.version(versionWidth, 1);
        out.version(versionWidth, 1);
        writeBindings(out);

        int embeddedLengthField = -1;
        if (majorVersion >= 10) {
            embeddedLengthField = out.position();
            out.i32(0);
            out.guid(TOPOLOGY_ELEMENT_GUID);
            out.u8(TOPOLOGY_BASE_TYPE);
            out.i32(TOPOLOGY_OBJECT_ID);

            out.u8(1);
            out.i32(1);
            out.u8(1);
        } else {
            // The 9.x layout has no embedded element: the reader just steps over a topological
            // mesh version pair and an object id it never validates.
            out.version(2, 2);
            out.i32(0);
            out.version(2, 2);
        }

        int coordinateCount = encoded.positions().length / COMPONENTS;
        int attributeCount = normalValues / COMPONENTS;
        byte[] rep = repBytes(encoded.streams(), majorVersion);
        out.bytes(rep, 0, rep.length);
        byte[] records = vertexRecordBytes(encoded, coordinateCount, attributeCount, majorVersion);
        out.bytes(records, 0, records.length);

        // The embedded element stops exactly one byte before the element holding it: the byte after
        // it is the outer element's trailing version number, not part of the topology.
        if (embeddedLengthField >= 0) {
            out.patchI32(embeddedLengthField, out.position() - embeddedLengthField - 4);
        }
        out.u8(1);
        out.patchI32(outerLengthField, out.position() - outerLengthField - 4);

        out.i32(16);
        out.guid(END_OF_ELEMENTS);
        out.bytes(new byte[]{1, 0, 0, 0, 0, 0}, 0, 6);

        // A segment's length word counts the segment header too, so it is the whole segment size.
        out.patchI32(segmentLengthField, out.position());
        if (encoded.streams().highDegreeFaceAttributeMasks().length > 0) {
            warnings.add("Wrote " + encoded.streams().highDegreeFaceAttributeMasks().length
                    + " wide attribute masks for faces of more than 64 sides");
        }
        return out.toByteArray();
    }

    /**
     * The symbol streams, in the order the reader walks them, each with the predictor the reader
     * assumes for it. Every stream is written even when empty, because the reader reads a package
     * for each slot unconditionally.
     */
    private static byte[] repBytes(DualVFMeshTopologyEncoder.Streams streams, int majorVersion) {
        ByteArrayOutputStream rep = new ByteArrayOutputStream(1024);
        for (int context = 0; context < STREAM_CONTEXTS; context++) {
            Int32CdpWriter.write(rep, streams.faceDegrees()[context], Int32CdpWriter.PREDICTOR_NULL, majorVersion);
        }
        Int32CdpWriter.write(rep, streams.vertexValences(), Int32CdpWriter.PREDICTOR_NULL, majorVersion);
        Int32CdpWriter.write(rep, streams.vertexGroups(), Int32CdpWriter.PREDICTOR_NULL, majorVersion);
        Int32CdpWriter.write(rep, streams.vertexFlags(), Int32CdpWriter.PREDICTOR_LAG1, majorVersion);
        for (int context = 0; context < STREAM_CONTEXTS; context++) {
            Int32CdpWriter.write(rep, streams.faceAttributeMasks()[context], Int32CdpWriter.PREDICTOR_NULL, majorVersion);
        }
        Int32CdpWriter.write(rep, streams.faceAttributeMaskHigh(), Int32CdpWriter.PREDICTOR_NULL, majorVersion);
        if (majorVersion < 10) {
            // A JT 9.x reader looks for a third mask stream carrying the top four bits of every
            // context-7 mask, because it splits each mask into three 30-bit pieces. JT 10.x uses
            // two 32-bit streams and has no room for the third.
            Int32CdpWriter.write(rep, streams.faceAttributeMaskAux(), Int32CdpWriter.PREDICTOR_NULL, majorVersion);
        }
        Int32CdpWriter.writeRawWords(rep, streams.highDegreeFaceAttributeMasks());
        Int32CdpWriter.write(rep, streams.splitFaceSyms(), Int32CdpWriter.PREDICTOR_LAG1, majorVersion);
        Int32CdpWriter.write(rep, streams.splitFacePositions(), Int32CdpWriter.PREDICTOR_NULL, majorVersion);
        writeUnsignedInt(rep, compositeHash(streams, majorVersion));
        return rep.toByteArray();
    }

    /**
     * The check value over the symbol stream. The chain runs once per stored stream, in storage
     * order, seeded from zero; the vertex-flag stream is the only one hashed two values per word.
     * A strict reader refuses to draw a shape whose stored word disagrees with its streams, so the
     * chain has to match exactly. The auxiliary mask pair is hashed only before JT 10.x, and
     * hashing an empty stream is not a no-op, so the term is skipped outright rather than fed
     * nothing.
     */
    private static int compositeHash(DualVFMeshTopologyEncoder.Streams streams, int majorVersion) {
        int hash = 0;
        for (int context = 0; context < STREAM_CONTEXTS; context++) {
            hash = JtHash.hash32(streams.faceDegrees()[context], hash);
        }
        hash = JtHash.hash32(streams.vertexValences(), hash);
        hash = JtHash.hash32(streams.vertexGroups(), hash);
        hash = JtHash.hash16(streams.vertexFlags(), hash);
        for (int context = 0; context < STREAM_CONTEXTS; context++) {
            hash = JtHash.hash32(streams.faceAttributeMasks()[context], hash);
        }
        hash = JtHash.hash32(streams.faceAttributeMaskHigh(), hash);
        if (majorVersion < 10) {
            hash = JtHash.hash32(streams.faceAttributeMaskAux(), hash);
        }
        hash = JtHash.hash32(streams.highDegreeFaceAttributeMasks(), hash);
        hash = JtHash.hash32(streams.splitFaceSyms(), hash);
        return JtHash.hash32(streams.splitFacePositions(), hash);
    }

    /**
     * The attribute arrays: coordinates, normals, and the vertex flags the binding promises. The
     * flag array is all zeros because the coder carries no flags, but the binding announces one per
     * face attribute, so the reader expects the array to be there.
     */
    private static byte[] vertexRecordBytes(DualVFMeshTopologyEncoder.Result encoded,
                                            int coordinateCount, int attributeCount, int majorVersion) {
        ByteArrayOutputStream records = new ByteArrayOutputStream(512 + 4 * encoded.positions().length);
        writeBindings(records);
        records.write(new byte[4], 0, 4);
        writeUnsignedInt(records, coordinateCount);
        writeUnsignedInt(records, attributeCount);

        writeUnsignedInt(records, coordinateCount);
        records.write(COMPONENTS);
        records.write(new byte[QUANTIZER_BYTES], 0, QUANTIZER_BYTES);
        int coordinateHash = 0;
        for (int component = 0; component < COMPONENTS; component++) {
            int[] raw = words(encoded.positions(), component, coordinateCount);
            coordinateHash = appendCoordinateAxis(records, raw, coordinateHash, majorVersion);
        }
        writeUnsignedInt(records, coordinateHash);

        writeUnsignedInt(records, attributeCount);
        records.write(COMPONENTS);
        records.write(0);
        int normalHash = 0;
        for (int component = 0; component < COMPONENTS; component++) {
            int[] raw = words(encoded.normals(), component, attributeCount);
            normalHash = appendNormalAxis(records, raw, normalHash, majorVersion);
        }
        writeUnsignedInt(records, normalHash);

        writeUnsignedInt(records, attributeCount);
        Int32CdpWriter.write(records, new int[attributeCount], Int32CdpWriter.PREDICTOR_LAG1, majorVersion);

        return records.toByteArray();
    }

    /**
     * One coordinate axis: three raw float words from JT 10.x on, an exponent stream and a mantissa
     * stream before that. Returns the running check value, which chains a whole axis array at
     * JT 10.x and one float at a time before it.
     */
    private static int appendCoordinateAxis(ByteArrayOutputStream records, int[] raw, int hash, int majorVersion) {
        if (majorVersion >= 10) {
            Int32CdpWriter.write(records, raw, Int32CdpWriter.PREDICTOR_LAG1, majorVersion);
            return JtHash.hash32(raw, hash);
        }
        Int32CdpWriter.write(records, exponents(raw), Int32CdpWriter.PREDICTOR_LAG1, majorVersion);
        Int32CdpWriter.write(records, mantissas(raw), Int32CdpWriter.PREDICTOR_LAG1, majorVersion);
        return chainFloatWords(raw, hash);
    }

    /** As {@link #appendCoordinateAxis}, with the NULL predictor the normal arrays use. */
    private static int appendNormalAxis(ByteArrayOutputStream records, int[] raw, int hash, int majorVersion) {
        if (majorVersion >= 10) {
            Int32CdpWriter.write(records, raw, Int32CdpWriter.PREDICTOR_NULL, majorVersion);
            return JtHash.hash32(raw, hash);
        }
        Int32CdpWriter.write(records, exponents(raw), Int32CdpWriter.PREDICTOR_NULL, majorVersion);
        Int32CdpWriter.write(records, mantissas(raw), Int32CdpWriter.PREDICTOR_NULL, majorVersion);
        return chainFloatWords(raw, hash);
    }

    /** The pre-JT 10.x attribute check value: one chained hash call per stored float. */
    private static int chainFloatWords(int[] raw, int hash) {
        int[] oneWord = new int[1];
        for (int value : raw) {
            oneWord[0] = value;
            hash = JtHash.hash32(oneWord, hash);
        }
        return hash;
    }

    /** The biased exponent byte of each float, the first of the two ExpMant streams. */
    private static int[] exponents(int[] raw) {
        int[] out = new int[raw.length];
        for (int i = 0; i < raw.length; i++) {
            out[i] = raw[i] >>> 23;
        }
        return out;
    }

    /**
     * The mantissa of each float. The coordinate reader masks the mantissa again when it puts the
     * float back together and the normal reader does not, so masking here keeps both exact.
     */
    private static int[] mantissas(int[] raw) {
        int[] out = new int[raw.length];
        for (int i = 0; i < raw.length; i++) {
            out[i] = raw[i] & 0x7FFFFF;
        }
        return out;
    }

    /** One axis of a planar array, as the raw bits the reader will hand back as floats. */
    private static int[] words(float[] planar, int component, int count) {
        int[] words = new int[count];
        if (planar == null) {
            return words;
        }
        for (int i = 0; i < count; i++) {
            words[i] = Float.floatToRawIntBits(planar[component * count + i]);
        }
        return words;
    }

    private static void writeBindings(LsgSegmentSynthesizer.Out out) {
        out.u8((int) (VERTEX_BINDINGS & 0xFF));
        out.i32(0);
        out.u8(0);
        out.u8(0);
        out.u8(0);
    }

    private static void writeBindings(ByteArrayOutputStream out) {
        out.write((int) (VERTEX_BINDINGS & 0xFF));
        out.write(new byte[7], 0, 7);
    }

    private static void writeUnsignedInt(ByteArrayOutputStream out, long value) {
        out.write((int) (value & 0xFF));
        out.write((int) ((value >>> 8) & 0xFF));
        out.write((int) ((value >>> 16) & 0xFF));
        out.write((int) ((value >>> 24) & 0xFF));
    }
}
