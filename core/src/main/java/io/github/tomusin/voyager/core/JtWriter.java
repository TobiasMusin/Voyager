package io.github.tomusin.voyager.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.tinylog.Logger;

import io.github.tomusin.voyager.core.geometry.GeometryRef;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.fileRecords.FileHeaderRecord;
import io.github.tomusin.voyager.segments.DataSegmentType;

/**
 * Writes a JT file from a {@link JtSnapshot}.
 *
 * <p>This is the inverse of {@link JtReader} at the container level: the file header, the table of
 * contents and every segment are reproduced, so {@code JT -> snapshot -> JT -> snapshot} yields the
 * same snapshot. By default segments are copied byte for byte rather than re-encoded, which is what
 * keeps the round trip exact. Producers compress most segments, so re-encoding a payload with
 * different settings would change its length and its bytes even when the decoded content is
 * identical.
 *
 * <p>{@link #writeHub(SceneSession, Path)} is the export path: it rebuilds the logical scene graph
 * segment from the hub's own tables, so graph edits made in a {@link SceneSession} (hide a node,
 * move a node) reach the file, and it re-encodes each shape LOD segment from the decoded mesh the
 * hub holds. Segments the encoder refuses stay byte copies. See {@link LsgSegmentSynthesizer} for
 * what synthesis means for authoring materials and typed properties.
 *
 * <p>Usage:
 * <pre>{@code
 * try (JtSnapshot snapshot = JtFile.open(source)) {
 *     JtWriter.write(snapshot, target);
 * }
 * }</pre>
 *
 * <p>The layout written is the one every producer studied uses: header, then table of contents,
 * then the segments laid back to back with no gaps, ending at end of file. The table of contents
 * keeps the source row order, which is not the order the segments appear in the file.
 */
public final class JtWriter {

    /** Length of the ASCII version line at the start of every JT file. */
    private static final int VERSION_LENGTH = 80;
    /** Byte offset of the byte order flag, right after the version line. */
    private static final int BYTE_ORDER_OFFSET = 80;
    /** Byte offset of the reserved field that follows the byte order flag. */
    private static final int RESERVED_OFFSET = 81;
    /** Byte offset of the table of contents offset, whose width depends on the format version. */
    private static final int TOC_OFFSET_FIELD = 85;
    /** Byte offset of the logical scene graph segment GUID in versions before 10.0. */
    private static final int GUID_OFFSET_BEFORE_10 = 89;
    /** Byte offset of the logical scene graph segment GUID in version 10.0 and later. */
    private static final int GUID_OFFSET_10_AND_UP = 93;
    /** Length of one table of contents row in versions before 10.0. */
    private static final int TOC_ROW_BEFORE_10 = 28;
    /** Length of one table of contents row in version 10.0 and later. */
    private static final int TOC_ROW_10_AND_UP = 32;

    /**
     * Object id of the shape element inside a shape LOD segment. Every file in the corpus numbers it
     * zero and numbers the topology element nested inside it one, so the synthesizer keeps to that.
     * The id is segment-local and the reader never links a shape through it, so reusing it for every
     * shape is safe.
     */
    private static final int SHAPE_ELEMENT_OBJECT_ID = 0;

    private JtWriter() {
    }

    /**
     * Writes {@code snapshot} to {@code target}, replacing an existing file and keeping the segment
     * offsets of the source file.
     *
     * @param snapshot the file to reproduce, which must still be open
     * @param target the file to write
     * @throws JtParseException if the snapshot cannot be reproduced
     */
    public static void write(JtSnapshot snapshot, Path target) {
        write(snapshot, target, false);
    }

    /**
     * Writes {@code snapshot} to {@code target}.
     *
     * @param snapshot the file to reproduce, which must still be open
     * @param target the file to write
     * @param recomputeOffsets lay the segments out back to back in table of contents order and
     *        recompute their offsets, instead of keeping the offsets of the source file. Either
     *        result is a valid JT file; recomputing is what a writer that builds or edits segments
     *        needs, and it is how a file with gaps or overlapping rows is repaired.
     * @throws JtParseException if the snapshot cannot be reproduced
     */
    public static void write(JtSnapshot snapshot, Path target, boolean recomputeOffsets) {
        write(snapshot, target, recomputeOffsets, Map.of());
    }

    /**
     * Writes the hub to {@code target}: the logical scene graph segment is rebuilt from the
     * snapshot's node tables with {@code session}'s edits baked in, and every shape LOD segment whose
     * mesh the topological coder can hold is re-encoded from the hub's decoded geometry. The rest
     * stays a byte copy.
     *
     * <p>Unlike {@link #write(JtSnapshot, Path)} this is not a byte reproduction. A rebuilt segment
     * almost never has the length the source segment had, so the segments are laid out back to back
     * and the table of contents follows. Reading the result back yields the edited scene.
     *
     * @param session the scene to export, whose snapshot must still be open and must come from a JT
     *                file
     * @param target the file to write
     * @throws JtParseException if the scene cannot be exported
     */
    public static void writeHub(SceneSession session, Path target) {
        JtSnapshot snapshot = session.snapshot();
        if (!snapshot.isJtBacked()) {
            throw new JtParseException(snapshot.path()
                    + " was imported, not read as a JT file, so it has no JT segments to write",
                    -1, null);
        }
        Map<Integer, NodeEditPatch> edits = session.nodeEditPatches();
        Map<String, byte[]> overrides = new HashMap<>();
        for (SegmentInfo segment : snapshot.segments()) {
            if (segment.type() != DataSegmentType.LOGICAL_SCENE_GRAPH) {
                continue;
            }
            LsgSegmentSynthesizer.Result result =
                    LsgSegmentSynthesizer.synthesize(snapshot, segment, edits);
            overrides.put(segment.guid(), result.segment());
            for (String warning : result.warnings()) {
                Logger.warn("{}", warning);
            }
        }
        for (NodeHandle node : snapshot.nodes()) {
            GeometryRef geometry = node.geometry();
            if (geometry == null) {
                continue;
            }
            String guid = geometry.guid();
            if (guid == null || overrides.containsKey(guid)) {
                continue;
            }
            ShapeSegmentSynthesizer.Result result = ShapeSegmentSynthesizer.synthesize(
                    geometry.mesh(), guid, SHAPE_ELEMENT_OBJECT_ID,
                    snapshot.fileHeader().fileByteOrder(), snapshot.fileHeader().majorVersion());
            if (result.segment() == null) {
                for (String warning : result.warnings()) {
                    Logger.warn("{}", warning);
                }
                continue;
            }
            overrides.put(guid, result.segment());
            for (String warning : result.warnings()) {
                Logger.warn("{}", warning);
            }
        }
        write(snapshot, target, true, overrides);
    }

    /**
     * Writes {@code snapshot} to {@code target}, substituting the bytes of the segments keyed by GUID
     * in {@code overrides}. A replacement must carry its own segment header and compression envelope;
     * its length replaces the source length, which moves every segment laid after it, so overriding
     * a segment forces the layout to be recomputed.
     */
    private static void write(JtSnapshot snapshot, Path target, boolean recomputeOffsets,
            Map<String, byte[]> overrides) {
        if (!snapshot.isJtBacked()) {
            throw new JtParseException(snapshot.path()
                    + " was imported, not read as a JT file, so it has no JT segments to reproduce",
                    -1, null);
        }
        long startedAt = System.nanoTime();
        List<SegmentInfo> segments = snapshot.segments();
        FileHeaderRecord header = snapshot.fileHeader();
        boolean version10OrUp = header.version10OrUp();
        long tocOffset = version10OrUp ? 109 : 105;
        int rowLength = version10OrUp ? TOC_ROW_10_AND_UP : TOC_ROW_BEFORE_10;
        long dataStart = tocOffset + 4L + (long) segments.size() * rowLength;
        boolean relayout = recomputeOffsets || !overrides.isEmpty();

        long[] offsets = new long[segments.size()];
        long[] lengths = new long[segments.size()];
        for (int i = 0; i < segments.size(); i++) {
            SegmentInfo segment = segments.get(i);
            byte[] replacement = overrides.get(segment.guid());
            lengths[i] = replacement == null ? segment.length() : replacement.length;
            offsets[i] = relayout
                    ? (i == 0 ? dataStart : offsets[i - 1] + lengths[i - 1])
                    : segment.offset();
        }

        try {
            Path parent = target.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            try (FileChannel channel = FileChannel.open(target,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                writeHeader(channel, header, tocOffset);
                writeTableOfContents(channel, header, segments, offsets, lengths, tocOffset,
                        rowLength);
                writeSegments(channel, snapshot, segments, offsets, lengths, dataStart, overrides);
            }
        } catch (IOException e) {
            throw new JtParseException("Failed to write " + target + ": " + e.getMessage(), -1,
                    null, e);
        }
        Logger.debug("Wrote {} segments to {} in {} ms", segments.size(), target,
                (System.nanoTime() - startedAt) / 1_000_000);
    }

    /**
     * Writes the version line, byte order flag, reserved field, table of contents offset and the
     * logical scene graph segment GUID.
     */
    private static void writeHeader(FileChannel channel, FileHeaderRecord header, long tocOffset)
            throws IOException {
        byte[] version = header.version().getBytes(StandardCharsets.US_ASCII);
        if (version.length != VERSION_LENGTH) {
            throw new JtParseException("Version line is " + version.length
                    + " bytes, expected " + VERSION_LENGTH + ": " + header.version());
        }
        byte[] prefix = new byte[(int) tocOffset];
        System.arraycopy(version, 0, prefix, 0, VERSION_LENGTH);
        prefix[BYTE_ORDER_OFFSET] = (byte) (header.fileByteOrder() == ByteOrder.LITTLE_ENDIAN
                ? 0 : 1);
        writeGuid(prefix,
                header.version10OrUp() ? GUID_OFFSET_10_AND_UP : GUID_OFFSET_BEFORE_10,
                header.guid(), header.fileByteOrder());

        ByteBuffer buffer = ByteBuffer.wrap(prefix).order(header.fileByteOrder());
        buffer.putInt(RESERVED_OFFSET, header.emptyField());
        if (header.version10OrUp()) {
            buffer.putLong(TOC_OFFSET_FIELD, tocOffset);
        } else {
            buffer.putInt(TOC_OFFSET_FIELD, (int) tocOffset);
        }
        buffer.position(0);
        channel.write(buffer);
    }

    /**
     * Writes the row count and one row per segment, in the order the source file listed them. The
     * attribute word carries only the segment type, which is all the readers studied store there.
     */
    private static void writeTableOfContents(FileChannel channel, FileHeaderRecord header,
            List<SegmentInfo> segments, long[] offsets, long[] lengths, long tocOffset,
            int rowLength) throws IOException {
        ByteBuffer buffer = ByteBuffer
                .wrap(new byte[4 + segments.size() * rowLength])
                .order(header.fileByteOrder());
        buffer.putInt(0, segments.size());
        for (int i = 0; i < segments.size(); i++) {
            SegmentInfo segment = segments.get(i);
            int row = 4 + i * rowLength;
            writeGuid(buffer.array(), row, segment.guid(), header.fileByteOrder());
            if (header.version10OrUp()) {
                buffer.putLong(row + 16, offsets[i]);
                buffer.putInt(row + 24, (int) lengths[i]);
                buffer.putInt(row + 28, segment.typeId() << 24);
            } else {
                buffer.putInt(row + 16, (int) offsets[i]);
                buffer.putInt(row + 20, (int) lengths[i]);
                buffer.putInt(row + 24, segment.typeId() << 24);
            }
        }
        buffer.position(0);
        channel.position(tocOffset);
        channel.write(buffer);
    }

    /**
     * Copies each segment's bytes unchanged. A contiguous source file needs no seeking at all, so
     * that case is streamed straight from the mapping.
     */
    private static void writeSegments(FileChannel channel, JtSnapshot snapshot,
            List<SegmentInfo> segments, long[] offsets, long[] lengths, long dataStart,
            Map<String, byte[]> overrides)
            throws IOException {
        if (segments.isEmpty()) {
            return;
        }
        boolean contiguous = offsets[0] == dataStart;
        for (int i = 1; contiguous && i < segments.size(); i++) {
            contiguous = offsets[i] == offsets[i - 1] + lengths[i - 1];
        }
        for (int i = 0; i < segments.size(); i++) {
            SegmentInfo segment = segments.get(i);
            if (!contiguous) {
                if (offsets[i] > Integer.MAX_VALUE) {
                    throw new JtParseException("Segment " + segment.guid() + " offset "
                            + offsets[i] + " is beyond the range this writer can seek to",
                            offsets[i], segment.guid());
                }
                channel.position((int) offsets[i]);
            }
            byte[] replacement = overrides.get(segment.guid());
            ByteBuffer bytes = replacement != null
                    ? ByteBuffer.wrap(replacement)
                    : snapshot.rawSegment(segment).asByteBuffer();
            while (bytes.hasRemaining()) {
                channel.write(bytes);
            }
        }
    }

    /**
     * Writes a GUID as the sixteen bytes behind the {@code {XXXXXXXX-XXXX-XXXX-XX-XX-XX-XX-XX-XX-XX}}
     * text form, inverting what {@link io.github.tomusin.voyager.utils.ReadFromBufferUtils#getGUID}
     * produces. The first three components are numbers, so the file's byte order decides how they
     * lie on disk; the last eight are single bytes and are unaffected by it.
     */
    static void writeGuid(byte[] target, int offset, String guid, ByteOrder order) {
        String body = guid;
        if (body.startsWith("{")) {
            body = body.substring(1);
        }
        if (body.endsWith("}")) {
            body = body.substring(0, body.length() - 1);
        }
        String[] parts = body.split("-");
        if (parts.length != 11) {
            throw new JtParseException("Malformed GUID " + guid + ", expected the eleven fields"
                    + " the reader prints, as in {10DD101B-8B6C-11D1-8A-A8-00-00-00-00-00-00}", -1, guid);
        }
        long data1;
        int data2;
        int data3;
        try {
            data1 = Long.parseLong(parts[0], 16);
            data2 = Integer.parseInt(parts[1], 16);
            data3 = Integer.parseInt(parts[2], 16);
        } catch (NumberFormatException e) {
            throw new JtParseException("Malformed GUID " + guid + ", it has a non-hexadecimal"
                    + " component", -1, guid, e);
        }
        if (data1 > 0xFFFFFFFFL || data2 > 0xFFFF || data3 > 0xFFFF) {
            throw new JtParseException("Malformed GUID " + guid + ", it has a component outside"
                    + " its range", -1, guid);
        }
        for (int i = 0; i < 8; i++) {
            if (parts[3 + i].length() != 2) {
                throw new JtParseException("Malformed GUID " + guid + ", it has a trailing byte"
                        + " that is not two digits", -1, guid);
            }
        }
        ByteBuffer buffer = ByteBuffer.wrap(target, offset, 16).order(order);
        buffer.putInt((int) data1);
        buffer.putShort((short) data2);
        buffer.putShort((short) data3);
        for (int i = 0; i < 8; i++) {
            target[offset + 8 + i] = (byte) Integer.parseInt(parts[3 + i], 16);
        }
    }
}
