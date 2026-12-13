package io.github.tomusin.voyager.core;

import io.github.tomusin.voyager.core.codec.DualVFMeshTopologyEncoder;
import io.github.tomusin.voyager.core.codec.Int32CdpWriter;
import io.github.tomusin.voyager.core.codec.JtHash;
import io.github.tomusin.voyager.core.geometry.MeshView;
import io.github.tomusin.voyager.core.geometry.PrimitiveTopology;

import java.io.ByteArrayOutputStream;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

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
 * encoded shape the reader links to the scene graph. A mesh the coder refuses (an open or
 * non-manifold surface, or a vertex with fewer than three faces around it) is reported as a warning
 * rather than written as a corrupt shape.
 *
 * <p>Coordinates are stored as raw IEEE-754 words, which is what a JT 10.x writer does when it has
 * no quantization grid to offer: the quantizer's bit count is zero and the reader hands the bits
 * straight back as floats, so a round trip through the hub is exact.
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

    /** A synthesized segment; {@code segment} is null when the mesh could not be encoded. */
    record Result(byte[] segment, int objectId, List<String> warnings) {
    }

    /**
     * Synthesizes one shape segment, segment header included.
     *
     * @param mesh        the decoded hub mesh to write
     * @param segmentGuid identity for the segment; the reader links a shape to its node through it
     * @param objectId    the object id the owning node must reference as a child
     * @param order       the file's byte order
     */
    static Result synthesize(MeshView mesh, String segmentGuid, int objectId, ByteOrder order) {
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

        float[] cornerNormals = null;
        if (mesh.hasNormals()) {
            int corners = indexCount;
            // A mesh can bind a normal to each corner or to each vertex. The coder works per corner,
            // so a per-vertex binding is expanded through the corner's own vertex index.
            boolean perCorner = mesh.cornerCount() == corners && everyCornerHasANormal(mesh, corners);
            boolean perVertex = mesh.normalCount() == vertexCount;
            if (!perCorner && !perVertex) {
                return refused(warnings, "its " + mesh.normalCount() + " normals bind to neither the "
                        + corners + " corners nor the " + vertexCount + " vertices");
            }
            cornerNormals = new float[COMPONENTS * corners];
            for (int corner = 0; corner < corners; corner++) {
                int normal = perCorner ? mesh.cornerNormal(corner) : mesh.triangle(corner);
                if (normal < 0 || normal >= mesh.normalCount()) {
                    return refused(warnings, "corner " + corner + " has no normal to bind");
                }
                for (int component = 0; component < COMPONENTS; component++) {
                    cornerNormals[component * corners + corner] = mesh.normalComponent(normal, component);
                }
            }
        }

        DualVFMeshTopologyEncoder.Result encoded;
        try {
            encoded = DualVFMeshTopologyEncoder.encode(vertexCount, coords, triangles, cornerNormals);
        } catch (IllegalArgumentException refusedMesh) {
            return refused(warnings, refusedMesh.getMessage());
        }
        return new Result(writeSegment(encoded, segmentGuid, objectId, order, warnings), objectId, warnings);
    }

    private static boolean everyCornerHasANormal(MeshView mesh, int corners) {
        for (int corner = 0; corner < corners; corner++) {
            if (mesh.cornerNormal(corner) < 0) {
                return false;
            }
        }
        return true;
    }

    private static Result refused(List<String> warnings, String reason) {
        warnings.add("Skipped a shape that cannot be encoded: " + reason);
        return new Result(null, 0, warnings);
    }

    /**
     * Assembles the segment: header, outer element, the embedded topology element, the symbol
     * streams, the attribute arrays, the outer element's trailing version byte, and the terminator
     * that closes the element list.
     */
    private static byte[] writeSegment(DualVFMeshTopologyEncoder.Result encoded, String segmentGuid,
                                       int objectId, ByteOrder order, List<String> warnings) {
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

        out.u8(1);
        out.u8(1);
        writeBindings(out);

        int embeddedLengthField = out.position();
        out.i32(0);
        out.guid(TOPOLOGY_ELEMENT_GUID);
        out.u8(TOPOLOGY_BASE_TYPE);
        out.i32(TOPOLOGY_OBJECT_ID);

        out.u8(1);
        out.i32(1);
        out.u8(1);

        int coordinateCount = encoded.positions().length / COMPONENTS;
        int attributeCount = normalValues / COMPONENTS;
        writeRepData(out, encoded.streams());
        writeVertexRecords(out, encoded, coordinateCount, attributeCount);

        // The embedded element stops exactly one byte before the element holding it: the byte after
        // it is the outer element's trailing version number, not part of the topology.
        out.patchI32(embeddedLengthField, out.position() - embeddedLengthField - 4);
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
    private static void writeRepData(LsgSegmentSynthesizer.Out out, DualVFMeshTopologyEncoder.Streams streams) {
        ByteArrayOutputStream rep = new ByteArrayOutputStream(1024);
        for (int context = 0; context < STREAM_CONTEXTS; context++) {
            Int32CdpWriter.write(rep, streams.faceDegrees()[context], Int32CdpWriter.PREDICTOR_NULL);
        }
        Int32CdpWriter.write(rep, streams.vertexValences(), Int32CdpWriter.PREDICTOR_NULL);
        Int32CdpWriter.write(rep, streams.vertexGroups(), Int32CdpWriter.PREDICTOR_NULL);
        Int32CdpWriter.write(rep, streams.vertexFlags(), Int32CdpWriter.PREDICTOR_LAG1);
        for (int context = 0; context < STREAM_CONTEXTS; context++) {
            Int32CdpWriter.write(rep, streams.faceAttributeMasks()[context], Int32CdpWriter.PREDICTOR_NULL);
        }
        Int32CdpWriter.write(rep, streams.faceAttributeMaskHigh(), Int32CdpWriter.PREDICTOR_NULL);
        Int32CdpWriter.writeRawWords(rep, streams.highDegreeFaceAttributeMasks());
        Int32CdpWriter.write(rep, streams.splitFaceSyms(), Int32CdpWriter.PREDICTOR_LAG1);
        Int32CdpWriter.write(rep, streams.splitFacePositions(), Int32CdpWriter.PREDICTOR_NULL);
        writeUnsignedInt(rep, compositeHash(streams));
        out.bytes(rep.toByteArray(), 0, rep.size());
    }

    /**
     * The check value over the symbol stream. The chain runs once per stored stream, in storage
     * order, seeded from zero; the vertex-flag stream is the only one hashed two values per word.
     * A strict reader refuses to draw a shape whose stored word disagrees with its streams, so the
     * chain has to match exactly. The auxiliary mask pair is hashed only before JT 10.x, and this
     * writer is JT 10.x.
     */
    private static int compositeHash(DualVFMeshTopologyEncoder.Streams streams) {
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
        hash = JtHash.hash32(streams.highDegreeFaceAttributeMasks(), hash);
        hash = JtHash.hash32(streams.splitFaceSyms(), hash);
        return JtHash.hash32(streams.splitFacePositions(), hash);
    }

    /**
     * The attribute arrays: coordinates, normals, and the vertex flags the binding promises. The
     * flag array is all zeros because the coder carries no flags, but the binding announces one per
     * face attribute, so the reader expects the array to be there.
     */
    private static void writeVertexRecords(LsgSegmentSynthesizer.Out out, DualVFMeshTopologyEncoder.Result encoded,
                                           int coordinateCount, int attributeCount) {
        ByteArrayOutputStream records = new ByteArrayOutputStream(512 + 4 * encoded.positions().length);
        writeBindings(records);
        records.write(new byte[4], 0, 4);
        writeUnsignedInt(records, coordinateCount);
        writeUnsignedInt(records, attributeCount);

        int coordinateHash = 0;
        writeUnsignedInt(records, coordinateCount);
        records.write(COMPONENTS);
        records.write(new byte[QUANTIZER_BYTES], 0, QUANTIZER_BYTES);
        for (int component = 0; component < COMPONENTS; component++) {
            int[] words = words(encoded.positions(), component, coordinateCount);
            coordinateHash = JtHash.hash32(words, coordinateHash);
            Int32CdpWriter.write(records, words, Int32CdpWriter.PREDICTOR_LAG1);
        }
        writeUnsignedInt(records, coordinateHash);

        int normalHash = 0;
        writeUnsignedInt(records, attributeCount);
        records.write(COMPONENTS);
        records.write(0);
        for (int component = 0; component < COMPONENTS; component++) {
            int[] words = words(encoded.normals(), component, attributeCount);
            normalHash = JtHash.hash32(words, normalHash);
            Int32CdpWriter.write(records, words, Int32CdpWriter.PREDICTOR_NULL);
        }
        writeUnsignedInt(records, normalHash);

        writeUnsignedInt(records, attributeCount);
        Int32CdpWriter.write(records, new int[attributeCount], Int32CdpWriter.PREDICTOR_LAG1);

        out.bytes(records.toByteArray(), 0, records.size());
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
