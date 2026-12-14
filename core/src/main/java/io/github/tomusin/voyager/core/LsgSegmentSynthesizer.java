package io.github.tomusin.voyager.core;

import io.github.tomusin.voyager.core.model.NodeElementType;
import io.github.tomusin.voyager.fileRecords.FileHeaderRecord;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;
import io.github.tomusin.voyager.utils.SegmentCompression;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Rebuilds a JT logical scene graph segment from the hub tables instead of copying the source
 * segment byte for byte.
 *
 * <p>The graph itself &mdash; which node owns which children, and which node is ignored &mdash; is
 * written from {@link JtSnapshot}'s child and flag tables, so an edit made in a session (hide a
 * node, move a node) survives the export. Everything the hub only stores as an opaque string is
 * carried through untouched: attribute and property-atom elements keep their original bytes, and so
 * do the end-of-elements signifier and the property table that follows it. That matters more than it
 * looks: the property table is what attaches typed metadata to a node, and a shape node's
 * late-load property atom is what attaches its geometry segment. Dropping either would silently
 * lose materials, colours and meshes.
 *
 * <p><b>Authoring limitation.</b> Because attributes and atoms are carried rather than modelled, a
 * material, colour or typed property created in a renderer cannot be saved back out; only graph
 * edits (visibility, placement) round-trip. Full hub synthesis &mdash; a typed model for every
 * attribute and atom element, written from the hub like the graph is &mdash; is the follow-up step
 * that would lift the limitation. Shape segments are the exception: {@link ShapeSegmentSynthesizer}
 * rebuilds those from a decoded mesh, so geometry edits survive an export too. A scene that never was
 * a JT file has no original bytes to carry, and is written by {@link JtSceneWriter}, which authors
 * every element from the hub instead.
 *
 * <p>Not a public API. {@link JtWriter} calls it when asked to write the hub rather than reproduce
 * the source file.
 */
final class LsgSegmentSynthesizer {

    /** The rebuilt segment bytes, plus edits the writer could not honour. */
    record Result(byte[] segment, List<String> warnings) {
    }

    /** The element GUID that closes the element stream and opens the property table. */
    private static final String END_OF_ELEMENTS = "{FFFFFFFF-FFFF-FFFF-FF-FF-FF-FF-FF-FF-FF-FF}";

    private static final String TRANSFORM_GUID =
            NodeElementType.GEOMETRIC_TRANSFORM_ATTRIBUTE_ELEMENT.guid();

    /** Logical element header: i32 length, 16-byte GUID, u8 base type, i32 object id. */
    private static final int HEADER_BYTES = 25;
    /** How much of an element the length field counts, i.e. everything after the length itself. */
    private static final int LENGTH_OVER_HEADER = HEADER_BYTES - 4;
    /** Size of a GUID in its on-disk form. */
    private static final int GUID_BYTES = 16;

    /** Bit 0 of the node flags: ignore this node and its whole subtree. */
    private static final long IGNORE_FLAG = 0x1L;
    /** Base type byte of an attribute element, needed when appending a transform. */
    private static final int BASE_TYPE_ATTRIBUTE = 3;
    /** Presence mask that says all sixteen matrix slots are written. */
    private static final int FULL_MATRIX_MASK = 0xFFFF;

    /** Segment envelope: compression flag at 24, packed payload at 33. */
    private static final int ENVELOPE_OFFSET = 24;
    private static final int ENVELOPED_PAYLOAD_OFFSET = 33;
    private static final int COMPRESSION_FLAG = 2;
    private static final int COMPRESSION_ALGORITHM = 2;

    /**
     * Element types whose child list the reader actually links into the graph. Only for these is the
     * hub authoritative about the children; a switch or plain LOD node carries a child list in the
     * file that the reader never reads, so rewriting it from the (empty) hub table would erase the
     * subtree.
     */
    private static final Set<NodeElementType> LINKED_CHILD_LIST_TYPES = EnumSet.of(
            NodeElementType.GROUP_NODE_ELEMENT,
            NodeElementType.PARTITION_NODE,
            NodeElementType.PART_NODE_ELEMENT,
            NodeElementType.META_DATA_NODE_ELEMENT,
            NodeElementType.RANGE_LOD_NODE_ELEMENT);

    /**
     * Element types whose body starts with base node data, i.e. the element whose flags and attribute
     * list can be patched. Anything else (atoms, attributes, unknown GUIDs) is carried verbatim.
     */
    private static final Set<NodeElementType> NODE_BASE_DATA_TYPES = EnumSet.of(
            NodeElementType.GROUP_NODE_ELEMENT,
            NodeElementType.SWITCH_NODE_ELEMENT,
            NodeElementType.PARTITION_NODE,
            NodeElementType.PART_NODE_ELEMENT,
            NodeElementType.META_DATA_NODE_ELEMENT,
            NodeElementType.RANGE_LOD_NODE_ELEMENT,
            NodeElementType.LOD_NODE_ELEMENT,
            NodeElementType.INSTANCE_NODE_ELEMENT,
            NodeElementType.BASE_NODE_ELEMENT,
            NodeElementType.TRI_STRIP_SET_SHAPE_NODE_ELEMENT,
            NodeElementType.LINE_STRIP_SET_SHAPE_NODE_ELEMENT,
            NodeElementType.POINT_SET_SHAPE_NODE_ELEMENT,
            NodeElementType.POLYGON_SET_SHAPE_NODE_ELEMENT);

    private LsgSegmentSynthesizer() {
    }

    /**
     * Rebuilds the logical scene graph segment of {@code snapshot}.
     *
     * @param edits edits to bake in, keyed by JT object id rather than hub index, because the
     *              segment addresses nodes by object id
     * @return the complete segment bytes, envelope included, and one warning per edit that could not
     *         be written
     */
    static Result synthesize(JtSnapshot snapshot, SegmentInfo segment, Map<Integer, NodeEditPatch> edits) {
        FileHeaderRecord fileHeader = snapshot.fileHeader();
        ByteOrder order = fileHeader.fileByteOrder();
        int major = fileHeader.majorVersion();
        int versionWidth = major >= 10 ? 1 : 2;
        boolean wideMatrix = major > 8;

        byte[] payload = decode(snapshot, segment, order);
        ByteBuffer in = ByteBuffer.wrap(payload).order(order);

        int elementEnd = findElementEnd(in, payload.length);

        // Pass 1: where the transform elements are. Object ids are sparse and never reused, so a new
        // element takes the highest id in the segment plus one. The property table rows carry ids too,
        // so the high-water mark is measured over the whole payload, not just the element stream.
        Map<Integer, Integer> transformElementStart = new HashMap<>();
        int highestObjectId = 0;
        int cursor = 0;
        while (cursor + HEADER_BYTES <= elementEnd) {
            int length = in.getInt(cursor);
            if (length < LENGTH_OVER_HEADER || (long) cursor + length + 4 > elementEnd) {
                break;
            }
            int objectId = in.getInt(cursor + 21);
            if (TRANSFORM_GUID.equalsIgnoreCase(ReadFromBufferUtils.getGUID(in, cursor + 4))) {
                transformElementStart.put(objectId, cursor);
            }
            if (objectId > highestObjectId) {
                highestObjectId = objectId;
            }
            cursor += length + 4;
        }
        int row = elementEnd;
        while (row + HEADER_BYTES <= payload.length) {
            int length = in.getInt(row);
            if (length < LENGTH_OVER_HEADER) {
                // Only the end-of-elements signifier is shorter than a header plus its fixed fields.
                // The reader steps over it and keeps going, so the property table rows follow it.
                if (length >= GUID_BYTES
                        && END_OF_ELEMENTS.equalsIgnoreCase(ReadFromBufferUtils.getGUID(in, row + 4))) {
                    row += length + 4;
                    continue;
                }
                break;
            }
            int objectId = in.getInt(row + 21);
            if (objectId > highestObjectId && objectId > 0) {
                highestObjectId = objectId;
            }
            row += length + 4;
        }

        // Pass 2: resolve the edits against the elements that exist. A moved node either already owns
        // a transform element, which gets rewritten, or does not, which means appending one and
        // listing it in the node's attribute ids.
        List<String> warnings = new ArrayList<>();
        // Keyed by the object id of the transform attribute element to rewrite, because that is the
        // element pass 3 has to recognise; the node listing it keeps its attribute ids unchanged.
        Map<Integer, Matrix4x4f> rewriteByAttribute = new LinkedHashMap<>();
        // Keyed by the object id of the node that needs a transform of its own, with the id the new
        // element will get allocated here so the node's attribute list and the element header agree.
        Map<Integer, Matrix4x4f> appendTransform = new LinkedHashMap<>();
        Map<Integer, Integer> appendedId = new LinkedHashMap<>();
        Set<Integer> hideNode = new HashSet<>();
        Set<Integer> patchedNodes = new HashSet<>();
        int nextObjectId = highestObjectId + 1;

        cursor = 0;
        while (cursor + HEADER_BYTES <= elementEnd) {
            int length = in.getInt(cursor);
            if (length < LENGTH_OVER_HEADER || (long) cursor + length + 4 > elementEnd) {
                break;
            }
            int objectId = in.getInt(cursor + 21);
            NodeEditPatch patch = edits.get(objectId);
            if (patch != null) {
                String guid = ReadFromBufferUtils.getGUID(in, cursor + 4);
                NodeElementType type = NodeElementType.fromGuid(guid).orElse(null);
                if (type == null || !NODE_BASE_DATA_TYPES.contains(type)) {
                    warnings.add("Skipped the edit of node " + objectId + ": its element type "
                            + guid + " is carried verbatim, "
                            + "so the hub cannot rewrite it yet");
                } else {
                    patchedNodes.add(objectId);
                    if (patch.hide()) {
                        hideNode.add(objectId);
                    }
                    if (patch.localTransform() != null) {
                        Matrix4x4f baked = patch.localTransform();
                        int attributeId = findTransformAttribute(in, cursor, length, versionWidth,
                                transformElementStart);
                        if (attributeId >= 0) {
                            if (rewriteByAttribute.put(attributeId, baked) != null) {
                                warnings.add("Transform attribute " + attributeId
                                        + " is listed by more than one edited node, so only the last"
                                        + " edit of it is written");
                            }
                        } else {
                            appendedId.put(objectId, nextObjectId++);
                            appendTransform.put(objectId, baked);
                        }
                    }
                }
            }
            cursor += length + 4;
        }
        for (Integer objectId : edits.keySet()) {
            if (!patchedNodes.contains(objectId) && warnings.stream()
                    .noneMatch(w -> w.startsWith("Skipped the edit of node " + objectId + ":"))) {
                warnings.add("Skipped the edit of node " + objectId + ": no element of that object id"
                        + " was found in the segment");
            }
        }

        // Pass 3: emit. Node elements are patched, edited transform elements are rewritten, new
        // transform elements are appended just before the signifier, and everything else is copied.
        Out out = new Out(payload.length + 1024 + 64 * edits.size(), order);
        cursor = 0;
        while (cursor + HEADER_BYTES <= elementEnd) {
            int length = in.getInt(cursor);
            if (length < LENGTH_OVER_HEADER || (long) cursor + length + 4 > elementEnd) {
                break;
            }
            int objectId = in.getInt(cursor + 21);
            String guid = ReadFromBufferUtils.getGUID(in, cursor + 4);

            if (TRANSFORM_GUID.equalsIgnoreCase(guid) && rewriteByAttribute.containsKey(objectId)) {
                writeTransformElement(out, payload, cursor, length, objectId,
                        rewriteByAttribute.get(objectId), versionWidth, wideMatrix, major);
            } else if (hideNode.contains(objectId) || appendTransform.containsKey(objectId)) {
                NodeElementType type = NodeElementType.fromGuid(guid).orElse(null);
                writeNodeElement(out, snapshot, payload, cursor, length, objectId, type,
                        hideNode.contains(objectId), appendTransform.get(objectId),
                        appendedId.get(objectId), versionWidth);
            } else {
                out.bytes(payload, cursor, length + 4);
            }
            cursor += length + 4;
        }

        for (Map.Entry<Integer, Matrix4x4f> entry : appendTransform.entrySet()) {
            writeTransformElement(out, null, 0, 0, appendedId.get(entry.getKey()),
                    entry.getValue(), versionWidth, wideMatrix, major);
        }

        // Everything from where the walk stopped to the end of the payload is carried verbatim: the
        // end-of-elements signifier where a file has one, and the property table in every file.
        // Copying from the walk's own cursor rather than from elementEnd keeps the copy lossless
        // even if the walk gave up early on an implausible element length.
        out.bytes(payload, cursor, payload.length - cursor);

        return new Result(assemble(out.toByteArray(), segment, order), warnings);
    }

    private static byte[] decode(JtSnapshot snapshot, SegmentInfo segment, ByteOrder order) {
        ByteBuffer source = snapshot.rawSegment(segment).asByteBuffer().order(order);
        byte[] payload = SegmentCompression.readSegmentPayload(source, 0, segment.length(), segment.typeId());
        if (payload == null) {
            throw new JtParseException("Cannot decode the logical scene graph segment " + segment.guid()
                    + " of " + snapshot.path() + ", so it cannot be rebuilt from the hub",
                    segment.offset(), segment.guid());
        }
        return payload;
    }

    /**
     * The object id of the transform attribute already listed on the element at {@code start}, or -1
     * when the node owns none.
     */
    private static int findTransformAttribute(ByteBuffer in, int start, int length, int versionWidth,
                                              Map<Integer, Integer> transformElementStart) {
        int body = start + HEADER_BYTES;
        int attributeCount = in.getInt(body + versionWidth + 4);
        if (attributeCount < 0 || (long) body + versionWidth + 8 + attributeCount * 4L > start + 4L + in.getInt(start)) {
            return -1;
        }
        for (int i = 0; i < attributeCount; i++) {
            int attributeId = in.getInt(body + versionWidth + 8 + i * 4);
            if (transformElementStart.containsKey(attributeId)) {
                return attributeId;
            }
        }
        return -1;
    }

    /**
     * Copies an element, patching only the parts the hub knows: the ignore flag, the attribute id
     * list, and &mdash; for the five types whose children the reader links &mdash; the child list.
     * Everything after the child list (trailing version fields, partition data, range LOD limits) is
     * carried verbatim.
     */
    private static void writeNodeElement(Out out, JtSnapshot snapshot, byte[] payload, int start, int length,
                                         int objectId, NodeElementType type, boolean hide,
                                         Matrix4x4f appendedTransform, Integer appendedId, int versionWidth) {
        ByteBuffer in = ByteBuffer.wrap(payload).order(out.order());
        int body = start + HEADER_BYTES;

        long flags = Integer.toUnsignedLong(in.getInt(body + versionWidth));
        int attributeCount = in.getInt(body + versionWidth + 4);
        int attributeIds = body + versionWidth + 8;
        int attributeEnd = attributeIds + attributeCount * 4;
        if (attributeCount < 0 || attributeEnd > start + 4 + length) {
            out.bytes(payload, start, length + 4);
            return;
        }

        int elementStart = out.position();
        out.i32(0);
        out.bytes(payload, start + 4, HEADER_BYTES - 4);
        out.bytes(payload, body, versionWidth);
        out.i32((int) (hide ? flags | IGNORE_FLAG : flags));
        out.i32(appendedTransform == null ? attributeCount : attributeCount + 1);
        out.bytes(payload, attributeIds, attributeCount * 4);
        if (appendedTransform != null) {
            out.i32(appendedId);
        }

        int tailStart = attributeEnd;
        if (type != null && LINKED_CHILD_LIST_TYPES.contains(type)) {
            int childCount = in.getInt(attributeEnd + versionWidth);
            int childIds = attributeEnd + versionWidth + 4;
            if (childCount >= 0 && (long) childIds + childCount * 4L <= start + 4L + length) {
                int[] children = snapshot.childObjectIdsOf(snapshot.indexOfObjectId(objectId));
                out.bytes(payload, attributeEnd, versionWidth);
                out.i32(children.length);
                for (int child : children) {
                    out.i32(child);
                }
                tailStart = childIds + childCount * 4;
            }
        }
        out.bytes(payload, tailStart, (start + 4 + length) - tailStart);
        out.patchI32(elementStart, out.position() - elementStart - 4);
    }

    /**
     * Writes a transform element holding all sixteen matrix slots. With {@code source} null the
     * element is new, so its header and attribute base fields are built from scratch; otherwise the
     * bytes up to the presence mask are copied from the original element, which keeps the state,
     * inhibit and final flags exactly as the file had them. A copied element that declares base
     * attribute version 2 also keeps its palette index, which closes the element after the slots.
     */
    static void writeTransformElement(Out out, byte[] source, int start, int length, int objectId,
                                      Matrix4x4f transform, int versionWidth, boolean wideMatrix, int major) {
        int elementStart = out.position();
        int slotBytes = wideMatrix ? 8 : 4;
        int paletteIndex = Integer.MIN_VALUE;
        out.i32(0);
        if (source == null) {
            out.guid(TRANSFORM_GUID);
            out.u8(BASE_TYPE_ATTRIBUTE);
            out.i32(objectId);
            out.version(versionWidth, 1);
            out.u8(0);
            out.i32(0);
            if (major >= 10) {
                out.i32(0);
            }
            out.version(versionWidth, 1);
        } else {
            ByteBuffer in = ByteBuffer.wrap(source).order(out.order());
            int body = start + HEADER_BYTES;
            int attributeFields = major >= 10 ? 9 : 5;
            int maskOffset = body + versionWidth + attributeFields + versionWidth;
            if (maskOffset > start + 4 + length) {
                out.bytes(source, start + 4, length);
                out.patchI32(elementStart, length);
                return;
            }
            // The length word at the element start is the placeholder already written above, so the
            // copy begins behind it; everything up to the presence mask is kept as the file had it.
            out.bytes(source, start + 4, maskOffset - start - 4);
            int baseVersion = versionWidth == 1 ? in.get(body) & 0xFF : in.getShort(body) & 0xFFFF;
            if (baseVersion >= 2) {
                // The copied header still declares base version 2, so a palette index has to follow
                // the slots. Find it behind the slots the original element actually wrote.
                int originalMask = in.getShort(maskOffset) & 0xFFFF;
                int paletteOffset = maskOffset + 2 + Integer.bitCount(originalMask) * slotBytes;
                paletteIndex = paletteOffset + 4 <= start + 4 + length
                        ? in.getInt(paletteOffset)
                        : -1;
            }
        }
        out.u16(FULL_MATRIX_MASK);
        float[] storage = transform.storage();
        for (float slot : storage) {
            if (wideMatrix) {
                out.f64(slot);
            } else {
                out.f32(slot);
            }
        }
        if (paletteIndex != Integer.MIN_VALUE) {
            out.i32(paletteIndex);
        }
        out.patchI32(elementStart, out.position() - elementStart - 4);
    }

    /**
     * Index where the element stream ends and the property table begins, or the payload length when
     * the stream runs to the end.
     *
     * <p>Mirrors the scan in {@code LSGDataSegment}: it walks element headers and stops at the first
     * header whose GUID it does not know, which is the first row of the property table. Files differ
     * about how they close the stream &mdash; some write one or more end-of-elements signifiers,
     * others just run out of known GUIDs &mdash; so the walk decides, not the signifier. Assuming a
     * signifier is there would drop the property table, and with it every typed property, every
     * material and every shape node's link to its geometry segment.
     */
    private static int findElementEnd(ByteBuffer in, int limit) {
        Set<String> known = ReadFromBufferUtils.formatGUIDs();
        int cursor = 0;
        String lastGUID = "";
        while (cursor + HEADER_BYTES <= limit) {
            int length = in.getInt(cursor);
            if (length < LENGTH_OVER_HEADER) {
                break;
            }
            String guid = ReadFromBufferUtils.getGUID(in, cursor + 4);
            if (END_OF_ELEMENTS.equals(guid)) {
                lastGUID = guid;
            } else if (known.contains(guid)) {
                lastGUID = guid;
            } else if (END_OF_ELEMENTS.equals(lastGUID)) {
                break;
            }
            cursor += length + 4;
        }
        return cursor;
    }

    /** Wraps the rebuilt payload in the segment header and a zlib compression envelope. */
    private static byte[] assemble(byte[] payload, SegmentInfo segment, ByteOrder order) {
        byte[] packed = SegmentCompression.deflate(payload);
        ByteBuffer out = ByteBuffer.allocate(ENVELOPED_PAYLOAD_OFFSET + packed.length).order(order);
        byte[] guid = new byte[GUID_BYTES];
        JtWriter.writeGuid(guid, 0, segment.guid(), order);
        out.put(guid);
        out.putInt(segment.typeId());
        out.putInt(ENVELOPE_OFFSET, COMPRESSION_FLAG);
        out.putInt(ENVELOPE_OFFSET + 4, packed.length + 1);
        out.put(ENVELOPED_PAYLOAD_OFFSET - 1, (byte) COMPRESSION_ALGORITHM);
        // The declared segment length counts the envelope but not itself: it is 32 + the stored
        // compressed length, where the stored length is one more than the packed bytes.
        out.putInt(20, packed.length + ENVELOPED_PAYLOAD_OFFSET);
        out.position(ENVELOPED_PAYLOAD_OFFSET);
        out.put(packed);
        return out.array();
    }

    /** A growable little- or big-endian byte sink. Element lengths are patched after writing. */
    static final class Out {
        private ByteBuffer buf;

        Out(int capacity, ByteOrder order) {
            buf = ByteBuffer.allocate(Math.max(capacity, 64)).order(order);
        }

        ByteOrder order() {
            return buf.order();
        }

        int position() {
            return buf.position();
        }

        private void need(int bytes) {
            if (buf.remaining() >= bytes) {
                return;
            }
            int capacity = Math.max(buf.capacity() * 2, buf.position() + bytes);
            ByteBuffer bigger = ByteBuffer.allocate(capacity).order(buf.order());
            buf.flip();
            bigger.put(buf);
            buf = bigger;
        }

        void i32(int value) {
            need(4);
            buf.putInt(value);
        }

        void u8(int value) {
            need(1);
            buf.put((byte) value);
        }

        void u16(int value) {
            need(2);
            buf.putShort((short) value);
        }

        void f32(float value) {
            need(4);
            buf.putFloat(value);
        }

        void f64(double value) {
            need(8);
            buf.putDouble(value);
        }

        void bytes(byte[] source, int offset, int length) {
            need(length);
            buf.put(source, offset, length);
        }

        void guid(String guid) {
            byte[] raw = new byte[GUID_BYTES];
            JtWriter.writeGuid(raw, 0, guid, buf.order());
            bytes(raw, 0, GUID_BYTES);
        }

        /** Writes an element version: one byte from JT 10.0 on, two bytes before. */
        void version(int versionWidth, int value) {
            if (versionWidth == 1) {
                u8(value);
            } else {
                u16(value);
            }
        }

        void patchI32(int offset, int value) {
            buf.putInt(offset, value);
        }

        byte[] toByteArray() {
            ByteBuffer copy = buf.duplicate();
            copy.flip();
            byte[] result = new byte[copy.remaining()];
            copy.get(result);
            return result;
        }
    }
}
