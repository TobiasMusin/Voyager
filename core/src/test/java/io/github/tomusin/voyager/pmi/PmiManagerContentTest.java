package io.github.tomusin.voyager.pmi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.SegmentInfo;
import io.github.tomusin.voyager.metaDataElements.PmiManagerMetaDataElementRecord;
import io.github.tomusin.voyager.segments.DataSegmentType;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.SegmentCompression;

/**
 * The PMI Manager element of the bundled JT 10.3 example file. Every expectation here was read off
 * the file's own bytes: the element declares 6880 content bytes and the walk has to land exactly on
 * the end of them, which is what makes the framing assertions meaningful.
 */
class PmiManagerContentTest {

    private static final Path EXAMPLE =
            Path.of("src", "main", "resources", "example_block_jt10.3.jt").toAbsolutePath();

    private static PmiManagerContent onlyElement() throws Exception {
        try (JtSnapshot snapshot = JtFile.open(EXAMPLE)) {
            List<PmiManagerContent> content = snapshot.pmiContent();
            assertEquals(1, content.size(), "expected one PMI Manager element");
            return content.get(0);
        }
    }

    @Test
    void walkEndsExactlyOnTheElementBoundary() throws Exception {
        PmiManagerContent content = onlyElement();
        assertTrue(content.isComplete(), () -> "incomplete: " + content.failure());
        assertNull(content.failure());
        assertEquals(6884, content.consumedBytes());
        assertEquals(-1, content.version());
        assertEquals(0, content.pmiVersion());
    }

    @Test
    void stringTableAndAssociations() throws Exception {
        PmiManagerContent content = onlyElement();
        assertEquals(10, content.strings().size());
        assertEquals(List.of("\"Top\"", "MVStyle", "PMI", "\"Front\"", "\"Right\"", "\"Back\"",
                "\"Bottom\"", "\"Left\"", "\"Isometric\"", "\"Trimetric\""), content.strings());
        assertNull(content.string(-1));
        assertNull(content.string(10));

        assertEquals(0, content.userAttributes().size());
        assertEquals(9, content.associations().size());
        // Eight model views are associated indirectly, the part instance directly.
        for (PmiAssociation association : content.associations()) {
            assertEquals(0x92000001, association.sourceData());
            assertEquals(10, association.reasonCode());
            assertEquals(-1, association.sourceOwnerId());
            assertEquals(-1, association.destinationOwnerId());
        }
        assertEquals(17, PmiAssociation.entityType(content.associations().get(0).destinationData()));
        assertTrue(PmiAssociation.isIndirect(content.associations().get(0).destinationData()));
        assertEquals(21, PmiAssociation.entityType(content.associations().get(8).destinationData()));
        assertFalse(PmiAssociation.isIndirect(content.associations().get(8).destinationData()));
    }

    @Test
    void modelViewsCarryTheirProperties() throws Exception {
        PmiManagerContent content = onlyElement();
        assertEquals(8, content.modelViews().size());
        assertEquals(List.of("\"Top\"", "\"Front\"", "\"Right\"", "\"Back\"", "\"Bottom\"",
                "\"Left\"", "\"Isometric\"", "\"Trimetric\""),
                content.modelViews().stream().map(view -> content.string(view.nameStringId())).toList());

        PmiModelView top = content.modelView("\"Top\"");
        assertNotNull(top);
        assertFalse(top.active());
        assertEquals(9, top.properties().size());
        assertEquals("  1.894320", top.property("AspectRatio").value());
        assertEquals("Orthographic", top.property("ModelViewCameraType").value());
        assertEquals("ShadedWithEdges", top.property("modelViewStyle").value());
        assertFalse(top.property("GeneralAttribute[0]").keyHidden());
        assertTrue(top.property("GeneralAttribute[0]").valueHidden());
        assertFalse(top.property("AspectRatio").keyHidden());
        for (PmiModelView view : content.modelViews()) {
            assertEquals(9, view.properties().size(), "view " + content.string(view.nameStringId()));
        }
    }

    @Test
    void genericEntityIsTheModelViewStyle() throws Exception {
        PmiManagerContent content = onlyElement();
        assertEquals(1, content.genericEntities().size());
        PmiGenericEntity entity = content.genericEntities().get(0);

        assertEquals(0x0310, entity.entityType());
        assertEquals(0x0001, entity.parentType());
        assertEquals(0, entity.userFlags());
        assertFalse(entity.isFlatToScreen());
        assertEquals("MVStyle", content.string(entity.entityTypeNameStringId()));
        assertEquals("PMI", content.string(entity.parentTypeNameStringId()));

        PmiBaseData base = entity.baseData();
        assertEquals(2, base.frameFlag());
        assertTrue(base.hasFrame());
        assertEquals(0.0f, base.origin().x());
        assertEquals(0.0f, base.textHeight());

        assertEquals(0, entity.textEntities().size());
        assertTrue(entity.polylines().isEmpty());
        assertEquals(1, entity.properties().size());
        assertEquals("style", entity.properties().get(0).key());
        assertEquals("ShadedWithEdges", entity.properties().get(0).value());
    }

    @Test
    void polygonDataCadTagsAndEmptyTail() throws Exception {
        PmiManagerContent content = onlyElement();

        assertEquals(List.of(0), content.polygonData().numVerts());
        assertEquals(1, content.polygonData().version());
        // The single element declares zero vertices, so it carries no data at all.
        assertTrue(content.polygonData().isEmpty());
        assertTrue(content.polygonData().elements().isEmpty());

        // Nine entities: the eight model views plus the generic entity, in the fixed order of 9.2.7.
        assertEquals(List.of(0, 2, 3, 4, 5, 6, 7, 8, 1), content.cadTagIndices());
        assertNotNull(content.cadTagData());
        assertEquals(54, content.cadTagData().length);

        assertTrue(content.fonts().isEmpty());
        assertTrue(content.properties().isEmpty());
        assertTrue(content.sortOrders().isEmpty());
        assertTrue(content.v102Associations().isEmpty());
        assertTrue(content.v102Additions().isEmpty());
        assertTrue(content.designGroups().isEmpty());
    }

    @Test
    void decodingIsCached() throws Exception {
        try (JtSnapshot snapshot = JtFile.open(EXAMPLE)) {
            List<PmiManagerContent> first = snapshot.pmiContent();
            assertSame(first, snapshot.pmiContent());
            assertEquals(1, first.size());
        }
    }

    @Test
    void unknownElementGuidIsSkippedInsteadOfThrowing() {
        byte[] garbage = new byte[256];
        ByteBuffer raw = ByteBuffer.wrap(garbage).order(ByteOrder.LITTLE_ENDIAN);
        raw.putInt(0, 200);
        BitByteBuffer buffer = new BitByteBuffer(raw);
        buffer.setMajorVersion(10);
        assertTrue(PmiManagerContent.decodeSegment(buffer).isEmpty());
    }

    @Test
    void fileWithoutPmiYieldsNothing() throws Exception {
        try (JtSnapshot snapshot = JtFile.open(
                Path.of("src", "main", "resources", "9.5", "CoffeeMaker.jt").toAbsolutePath())) {
            assertTrue(snapshot.pmi().isEmpty());
            assertTrue(snapshot.pmiContent().isEmpty());
        }
    }

    /**
     * The PMI Polygon Data collection with no elements: a version byte, a zero element count and the
     * three count-prefixed vectors that are present even then. Both polygon data collections of the
     * synthetic element below are empty.
     */
    private static void emptyPolygonData(ByteBuffer buffer) {
        buffer.put((byte) 1)                 // Polygon Data version
                .putInt(0)                   // Element Count
                .putInt(0)                   // VecI32 Number of Vertices
                .putInt(0)                   // VecI32 Bindings
                .putInt(0);                  // VecI32 Polygon Dimensions
    }

    /**
     * The bundled example only uses the oldest PMI Manager layout, so the writer extensions that no
     * version of the specification documents are exercised here instead: the two extra counters when
     * the PMI version is non-zero, the trailing counter of a version 3 element, the {@code VecU16}
     * character set of a font, and the V102 generic PMI additions.
     */
    @Test
    void undocumentedWriterExtensionsFrameExactly() {
        ByteBuffer buffer = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN);
        BitByteBuffer bit = new BitByteBuffer(buffer);
        bit.setMajorVersion(10);

        // Logical element header: length, GUID, base type, object id, version 3.
        buffer.position(4).put(new byte[16]);
        buffer.position(20).put((byte) 2).putInt(7);
        buffer.position(25).put((byte) 3);

        buffer.position(26);
        buffer.putShort((short) -1)          // Version
                .putShort((short) 1)         // PMI Version Number
                .putShort((short) 0);        // Empty Field
        buffer.putInt(5).putInt(0);          // the two undocumented PMI version 1 counters
        buffer.putInt(0);                    // PMI Associations
        buffer.putInt(0);                    // PMI User Attributes
        buffer.putInt(1)                     // PMI String Table: one string
                .putInt(4).put("View".getBytes(StandardCharsets.UTF_16LE));
        buffer.putInt(0);                    // PMI Model Views
        buffer.putInt(1);                    // Generic PMI Entities
        buffer.putInt(0).put((byte) 0).putFloat(1f).put((byte) 0);   // Base Data
        buffer.putInt(0);                    // 2D Text Data collection
        buffer.putInt(0).putInt(0).putInt(0).putInt(0);              // Non-Text Polyline Data
        buffer.putInt(0);                    // entity Property Count
        buffer.putInt(-1).putInt(-1).putShort((short) 9).putShort((short) 0).putShort((short) 0);
        emptyPolygonData(buffer);            // PMI Polygon Data
        buffer.putInt(0);                    // CAD Tags Flag
        buffer.putInt(1);                    // Font Count
        buffer.putInt(2).put("F1".getBytes(StandardCharsets.UTF_16LE));  // MbString Font Name
        buffer.putInt(1).putShort((short) 97);                        // VecU16 Character Set
        emptyPolygonData(buffer);            // the font's glyph Polygon Data
        buffer.putInt(0);                    // element Property Count
        buffer.putInt(0);                    // PMI Model View Sort Orders
        buffer.putInt(0);                    // V102 PMI Association Properties
        buffer.putInt(1).putInt(0);          // V102 additions: one index, the first generic entity
        buffer.putInt(0);                    // U32 2D Text Entity Index
        buffer.putLong(0);                   // U64 Polyline Bindings
        buffer.putInt(0).putInt(0).putInt(0).putInt(0);               // starts, widths, styles, colors
        buffer.putInt(0);                    // the undocumented version 3 trailing counter

        int contentEnd = buffer.position();
        buffer.putInt(0, contentEnd - 4);    // elementLength counts from the length field itself

        PmiManagerContent content = PmiManagerContent.decode(bit,
                PmiManagerMetaDataElementRecord.fromByteBuffer(bit, 25));
        assertTrue(content.isComplete(), content.failure());
        assertNull(content.failure());
        assertEquals(contentEnd, content.consumedBytes());
        assertEquals(1, content.pmiVersion());
        assertEquals(5, content.pmiV1Count());
        assertEquals(0, content.pmiV1Flag());
        assertEquals(1, content.fonts().size());
        assertEquals(List.of(97), content.fonts().get(0).charSet());
        assertEquals(1, content.v102Additions().size());
        assertEquals(0, content.v102Additions().get(0).entityId());
        assertTrue(content.v102Additions().get(0).texts().isEmpty(),
                "the text record count derives from the entity's text entities");
        assertEquals(0, content.v102TailCount());
    }

    @Test
    void pmiSegmentsAreAddressableFromTheStore() throws Exception {
        try (JtSnapshot snapshot = JtFile.open(EXAMPLE)) {
            List<SegmentInfo> segments = snapshot.pmi().pmiSegments();
            assertEquals(1, segments.size());
            assertEquals(DataSegmentType.PMI_DATA, segments.get(0).type());
            ByteBuffer raw = snapshot.rawSegment(segments.get(0)).asByteBuffer()
                    .order(snapshot.fileHeader().fileByteOrder());
            byte[] payload = SegmentCompression.readSegmentPayload(raw, 0, segments.get(0).length(),
                    DataSegmentType.PMI_DATA.getTypeId());
            assertNotNull(payload);
            assertEquals(6910, payload.length);
        }
    }
}