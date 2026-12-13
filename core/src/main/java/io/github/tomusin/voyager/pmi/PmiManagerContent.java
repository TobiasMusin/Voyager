package io.github.tomusin.voyager.pmi;

import java.util.ArrayList;
import java.util.List;

import io.github.tomusin.voyager.core.model.NodeElementType;
import io.github.tomusin.voyager.datastructures.CoordF32;
import io.github.tomusin.voyager.datastructures.LogicalElementHeaderRecord;
import io.github.tomusin.voyager.metaDataElements.PmiManagerMetaDataElementRecord;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;
import io.github.tomusin.voyager.utils.ReadNodesFromBufferUtils;

/**
 * The decoded content of a PMI Manager meta data element (PSI 14 Part 1 section 9.2). The element
 * is one long, tightly packed collection, so a single unread byte desynchronises everything after
 * it. {@link #decode(BitByteBuffer, PmiManagerMetaDataElementRecord)} therefore never throws: the
 * first section that cannot be framed stops the walk and the reason is reported in
 * {@link #failure()}, which keeps a malformed or not-yet-supported element from failing a whole
 * file. {@link #consumedBytes()} is {@code -1} unless the walk ended exactly on the element
 * boundary, which is how a caller can tell a complete decode from a partial one.
 *
 * @param version          PMI Manager version number, {@code -1} for the common JT 9.x/10.x layout
 * @param pmiVersion       PMI version number of the writing application (spec Table 53)
 * @param designGroups     design groups, empty unless {@code version} is at least 1
 * @param associations     entity associations (section 9.2.2)
 * @param userAttributes   user attributes (section 9.2.3)
 * @param strings          the PMI string table every string id in this record indexes
 * @param modelViews       named camera states (section 9.2.5)
 * @param genericEntities  generic PMI entities such as notes and model view styles (9.2.6)
 * @param polygonData      polygon geometry of the element (section 9.2.8)
 * @param cadTagIndices    CAD tag index per entity, in the fixed order of section 9.2.7
 * @param cadTagData       the opaque compressed CAD tag collection, {@code null} when absent
 * @param fonts            fonts with glyph outlines (section 9.2.8)
 * @param properties       properties attached to the PMI segment as a whole
 * @param sortOrders       model view sort orders, empty unless {@code version} is at least 2
 * @param v102Associations JT 10.2 association additions (section 9.2.11)
 * @param v102Additions    JT 10.2 generic entity display additions (section 9.2.12)
 * @param v102TailCount    trailing count stored by element version 3 writers, {@code -1} when the
 *                         element stores no such field. The specification documents nothing after
 *                         section 9.2.12, so the value is kept verbatim rather than interpreted;
 *                         it has been zero in every file read so far.
 * @param pmiV1Count       first of two counts stored by PMI version 1 writers between the element
 *                         header and the association collection, {@code -1} when absent. Neither the
 *                         core specification nor its annexs documents a PMI version 1 element, and
 *                         the count is never followed by a collection, so it is kept verbatim.
 * @param pmiV1Flag        second of those two counts, {@code -1} when absent; zero in every file
 *                         read so far
 * @param consumedBytes    payload offset the element ends at, {@code -1} when incomplete
 * @param failure          why the walk stopped, {@code null} when it did not
 */
public record PmiManagerContent(int version, int pmiVersion, List<PmiDesignGroup> designGroups,
                                List<PmiAssociation> associations, List<PmiUserAttribute> userAttributes,
                                List<String> strings, List<PmiModelView> modelViews,
                                List<PmiGenericEntity> genericEntities, PmiPolygonData polygonData,
                                List<Integer> cadTagIndices, byte[] cadTagData, List<PmiFont> fonts,
                                List<PmiProperty> properties, List<PmiSortOrder> sortOrders,
                                List<PmiAssociation> v102Associations, List<PmiV102Addition> v102Additions,
                                int v102TailCount, int pmiV1Count, int pmiV1Flag,
                                int consumedBytes, String failure) {

    /**
     * GUID of the PMI Manager meta data element, in the dashed spelling
     * {@link ReadFromBufferUtils#getGUID(BitByteBuffer, int)} produces.
     */
    public static final String ELEMENT_GUID = NodeElementType.PMI_MANAGER_META_DATA_ELEMENT.guid();

    public PmiManagerContent {
        designGroups = List.copyOf(designGroups);
        associations = List.copyOf(associations);
        userAttributes = List.copyOf(userAttributes);
        strings = List.copyOf(strings);
        modelViews = List.copyOf(modelViews);
        genericEntities = List.copyOf(genericEntities);
        cadTagIndices = List.copyOf(cadTagIndices);
        fonts = List.copyOf(fonts);
        properties = List.copyOf(properties);
        sortOrders = List.copyOf(sortOrders);
        v102Associations = List.copyOf(v102Associations);
        v102Additions = List.copyOf(v102Additions);
    }

    /**
     * Decodes the body of one PMI Manager element. The buffer must hold the decompressed segment
     * payload with the element header still in front of the body.
     */
    public static PmiManagerContent decode(BitByteBuffer buffer, PmiManagerMetaDataElementRecord header) {
        return new Reader(buffer, header).read();
    }

    /**
     * Decodes every PMI Manager element in one decompressed PMI Data segment payload, in walk order.
     * Elements of other types are skipped and a body that cannot be framed yields an
     * {@link #isComplete() incomplete} result, so neither can fail the whole file.
     */
    public static List<PmiManagerContent> decodeSegment(BitByteBuffer buffer) {
        List<PmiManagerContent> contents = new ArrayList<>();
        int startIndex = 0;
        while (startIndex + PmiManagerMetaDataElementRecord.HEADER_LENGTH <= buffer.capacity()) {
            LogicalElementHeaderRecord header = ReadNodesFromBufferUtils.readLogicalElementHeader(buffer, startIndex);
            if (END_OF_ELEMENTS.equalsIgnoreCase(header.objectTypeID())) {
                break;
            }
            if (header.elementLength() <= 0 || startIndex + header.elementLength() + 4 > buffer.capacity()) {
                break;
            }
            if (ELEMENT_GUID.equalsIgnoreCase(header.objectTypeID())) {
                contents.add(decode(buffer, PmiManagerMetaDataElementRecord.fromByteBuffer(buffer,
                        header.jtEndIndex())));
            }
            startIndex += header.elementLength() + 4;
        }
        return List.copyOf(contents);
    }

    private static final String END_OF_ELEMENTS = "{FFFFFFFF-FFFF-FFFF-FF-FF-FF-FF-FF-FF-FF-FF}";

    /** Whether every byte of the element was accounted for. */
    public boolean isComplete() {
        return failure == null && consumedBytes >= 0;
    }

    /** The string at {@code id} in the PMI string table, or {@code null} for the "no string" id. */
    public String string(int id) {
        return id < 0 || id >= strings.size() ? null : strings.get(id);
    }

    /** The model view named {@code name}, or {@code null}. */
    public PmiModelView modelView(String name) {
        for (PmiModelView view : modelViews) {
            if (name.equals(string(view.nameStringId()))) {
                return view;
            }
        }
        return null;
    }

    /**
     * Field-by-field walker. Sections are chosen by the counts in the stream rather than by the
     * declared PMI version: writers routinely declare {@code PMI Version Number = 0} while storing
     * the sections that version is supposed to introduce, so the version numbers are only trusted
     * where the layout is unambiguous.
     */
    private static final class Reader {

        private final BitByteBuffer buffer;
        private final int limit;
        private final int elementVersion;
        private int p;
        private String section = "header";
        private String failure;

        private int version;
        private int pmiVersion;
        private final List<PmiDesignGroup> designGroups = new ArrayList<>();
        private final List<PmiAssociation> associations = new ArrayList<>();
        private final List<PmiUserAttribute> userAttributes = new ArrayList<>();
        private final List<String> strings = new ArrayList<>();
        private final List<PmiModelView> modelViews = new ArrayList<>();
        private final List<PmiGenericEntity> genericEntities = new ArrayList<>();
        private PmiPolygonData polygonData;
        private final List<Integer> cadTagIndices = new ArrayList<>();
        private byte[] cadTagData;
        private final List<PmiFont> fonts = new ArrayList<>();
        private final List<PmiProperty> properties = new ArrayList<>();
        private final List<PmiSortOrder> sortOrders = new ArrayList<>();
        private final List<PmiAssociation> v102Associations = new ArrayList<>();
        private final List<PmiV102Addition> v102Additions = new ArrayList<>();
        private int v102TailCount = -1;
        private int pmiV1Count = -1;
        private int pmiV1Flag = -1;

        Reader(BitByteBuffer buffer, PmiManagerMetaDataElementRecord header) {
            this.buffer = buffer;
            this.p = header.jtEndIndex();
            this.elementVersion = header.version();
            // elementLength counts from the length field in front of the GUID, and the 25-byte
            // element header ends 22 bytes past that field.
            this.limit = header.jtEndIndex() + header.elementLength() - 22;
        }

        PmiManagerContent read() {
            try {
                walk();
            } catch (RuntimeException e) {
                fail(e.getClass().getSimpleName() + ": " + e.getMessage());
            }
            return new PmiManagerContent(version, pmiVersion, designGroups, associations, userAttributes,
                    strings, modelViews, genericEntities, polygonData, cadTagIndices, cadTagData, fonts,
                    properties, sortOrders, v102Associations, v102Additions, v102TailCount,
                    pmiV1Count, pmiV1Flag, failure == null ? p : -1, failure);
        }

        private void walk() {
            version = i16();
            pmiVersion = i16();
            i16();
            // Writers that stamp PMI version 1 store two counts here that no version of the
            // specification describes. Neither is ever followed by a collection in the files read
            // so far - the association count follows directly - so both are only consumed and kept.
            if (pmiVersion >= 1) {
                pmiV1Count = i32();
                pmiV1Flag = i32();
            }
            if (version >= 1) {
                designGroups();
            }
            associations();
            userAttributes();
            stringTable();
            modelViews();
            genericEntities();
            polygonData = polygonData();
            long cadFlag = u32();
            if (cadFlag == 1L) {
                cadTags();
            }
            fonts();
            section = "element properties";
            int propertyCount = i32();
            for (int i = 0; i < propertyCount; i++) {
                properties.add(property());
            }
            if (elementVersion >= 2) {
                sortOrders();
            }
            v102Associations();
            v102Additions();
            // Writers that stamp element version 3 store one more count after the V102 additions.
            // The specification has nothing there, so it is only consumed and kept.
            if (elementVersion >= 3) {
                section = "V102 tail";
                v102TailCount = i32();
            }
            if (failure == null && p != limit) {
                fail("ended at " + p + " but element ends at " + limit);
            }
        }

        private void designGroups() {
            section = "design groups";
            int count = i32();
            for (int i = 0; i < count; i++) {
                int nameStringId = i32();
                List<PmiDesignGroup.Attribute> attributes = new ArrayList<>();
                // The attribute collection is only stored from PMI version 3 on.
                int attributeCount = pmiVersion >= 3 ? i32() : 0;
                for (int k = 0; k < attributeCount; k++) {
                    int type = i32();
                    Integer integerValue = null;
                    Double doubleValue = null;
                    Integer valueStringId = null;
                    if (type == 1) {
                        integerValue = i32();
                    } else if (type == 2) {
                        doubleValue = f64();
                    } else if (type == 3) {
                        valueStringId = i32();
                    } else {
                        fail("unknown design group attribute type " + type);
                        return;
                    }
                    int labelStringId = i32();
                    int descriptionId = i32();
                    attributes.add(new PmiDesignGroup.Attribute(type, integerValue, doubleValue,
                            valueStringId, labelStringId, descriptionId));
                }
                designGroups.add(new PmiDesignGroup(nameStringId, attributes));
            }
        }

        private void associations() {
            section = "associations";
            int count = i32();
            for (int i = 0; i < count; i++) {
                associations.add(new PmiAssociation(i32(), i32(), i32(), i32(), i32()));
            }
        }

        private void userAttributes() {
            section = "user attributes";
            int count = i32();
            for (int i = 0; i < count; i++) {
                userAttributes.add(new PmiUserAttribute(i32(), i32()));
            }
        }

        private void stringTable() {
            section = "string table";
            int count = i32();
            for (int i = 0; i < count; i++) {
                strings.add(mbString());
            }
        }

        private void modelViews() {
            section = "model views";
            int count = i32();
            for (int i = 0; i < count; i++) {
                CoordF32 eyeDirection = direction();
                float angle = f32();
                CoordF32 eyePosition = coordinate();
                CoordF32 targetPoint = coordinate();
                CoordF32 viewAngle = coordinate();
                float viewportDiameter = f32();
                f32();
                i32();
                boolean active = i32() != 0;
                int viewId = i32();
                int nameStringId = i32();
                List<PmiProperty> viewProperties = new ArrayList<>();
                int propertyCount = i32();
                for (int k = 0; k < propertyCount; k++) {
                    viewProperties.add(property());
                }
                modelViews.add(new PmiModelView(eyeDirection, angle, eyePosition, targetPoint, viewAngle,
                        viewportDiameter, active, viewId, nameStringId, viewProperties));
            }
        }

        private void genericEntities() {
            section = "generic entities";
            int count = i32();
            for (int i = 0; i < count; i++) {
                PmiBaseData baseData = baseData();
                List<PmiTextEntity> textEntities = new ArrayList<>();
                int textCount = i32();
                for (int k = 0; k < textCount; k++) {
                    textEntities.add(textEntity());
                }
                // The entity's non-text polyline data collection follows the text entities and is
                // always present, even when the entity has neither text nor polylines. Each text
                // entity already carries its own text polyline data (Figure 118), read by
                // textEntity(); reading a further collection per text entity desynchronises the
                // rest of the element.
                PmiPolylineData polylines = polylineData();
                List<PmiProperty> entityProperties = new ArrayList<>();
                int entityPropertyCount = i32();
                for (int k = 0; k < entityPropertyCount; k++) {
                    entityProperties.add(property());
                }
                int entityTypeNameStringId = i32();
                int parentTypeNameStringId = i32();
                int entityType = u16();
                int parentType = u16();
                int userFlags = u16();
                genericEntities.add(new PmiGenericEntity(baseData, textEntities, polylines, entityProperties,
                        entityTypeNameStringId, parentTypeNameStringId, entityType, parentType, userFlags));
            }
        }

        private PmiBaseData baseData() {
            section = "base data";
            int labelStringId = i32();
            int frameFlag = u8();
            CoordF32 origin = new CoordF32(0, 0, 0);
            CoordF32 xAxis = new CoordF32(0, 0, 0);
            CoordF32 yAxis = new CoordF32(0, 0, 0);
            if (frameFlag != 0) {
                origin = coordinate();
                xAxis = coordinate();
                yAxis = coordinate();
            }
            float textHeight = f32();
            boolean symbolValid = u8() != 0;
            return new PmiBaseData(labelStringId, frameFlag, origin, xAxis, yAxis, textHeight, symbolValid);
        }

        private PmiTextEntity textEntity() {
            section = "text entity";
            int stringId = i32();
            int fontId = i32();
            i32();
            f32();
            List<Float> textBox = new ArrayList<>(6);
            for (int i = 0; i < 6; i++) {
                textBox.add(f32());
            }
            List<Integer> indices = new ArrayList<>();
            int indexCount = i32();
            for (int i = 0; i < indexCount; i++) {
                indices.add(i16());
            }
            return new PmiTextEntity(stringId, fontId, textBox, indices, floats());
        }

        /**
         * Figure 123: segment indices, then polyline types, then widths, then the packed vertex
         * coordinates. The segment indices are {@code I32} here, unlike the {@code I16} indices of
         * the Text Polyline Data collection read by {@link #textEntity()}. Annex R 101 contradicts
         * the core spec and declares {@code I16}, but every writer in the fixture corpus writes
         * {@code I32}; reading two bytes desynchronises the whole rest of the element. The vertex
         * coordinates are 2D for most entity types and 3D for generic entities, which needs no
         * special case because the field is a length-prefixed {@code VecF32}.
         */
        private PmiPolylineData polylineData() {
            section = "polyline data";
            List<Integer> indices = new ArrayList<>();
            int indexCount = i32();
            for (int i = 0; i < indexCount; i++) {
                indices.add(i32());
            }
            List<Integer> types = new ArrayList<>();
            int typeCount = i32();
            for (int i = 0; i < typeCount; i++) {
                types.add(i16());
            }
            List<Integer> widths = new ArrayList<>();
            int widthCount = i32();
            for (int i = 0; i < widthCount; i++) {
                widths.add(i16());
            }
            return new PmiPolylineData(true, indices, types, widths, floats());
        }

        private PmiPolygonData polygonData() {
            section = "polygon data";
            int polygonVersion = u8();
            int elementCount = i32();
            List<Integer> numVerts = intVector();
            List<Integer> bindings = intVector();
            List<Integer> dimensions = intVector();
            List<PmiPolygonData.Element> elements = new ArrayList<>();
            int sparse = 0;
            for (int i = 0; i < elementCount; i++) {
                int verts = i < numVerts.size() ? numVerts.get(i) : 0;
                if (verts <= 0) {
                    continue;
                }
                int base = sparse * 3;
                int colorBinding = base < bindings.size() ? bindings.get(base) : 0;
                int normalBinding = base + 1 < bindings.size() ? bindings.get(base + 1) : 0;
                int textureBinding = base + 2 < bindings.size() ? bindings.get(base + 2) : 0;
                int dimension = sparse < dimensions.size() ? dimensions.get(sparse) : 3;
                sparse++;
                List<Integer> primTypes = intVector();
                List<Integer> primIndices = intVector();
                List<Integer> vertIndices = intVector();
                List<Float> vertices = floats();
                List<Float> normals = normalBinding != 0 ? floats() : List.of();
                List<Float> colors = colorBinding != 0 ? floats() : List.of();
                List<Float> textureCoords = textureBinding != 0 ? floats() : List.of();
                elements.add(new PmiPolygonData.Element(verts, colorBinding, normalBinding, textureBinding,
                        dimension, primTypes, primIndices, vertIndices, vertices, normals, colors,
                        textureCoords));
            }
            return new PmiPolygonData(polygonVersion, numVerts, elements);
        }

        private void cadTags() {
            section = "CAD tags";
            int indexCount = i32();
            for (int i = 0; i < indexCount; i++) {
                cadTagIndices.add(i32());
            }
            u8();
            int lengthField = p;
            int length = i32();
            if (length < 4 || lengthField + length > limit) {
                fail("compressed CAD tag data length " + length + " at " + lengthField);
                return;
            }
            // The length counts from the start of the length field itself, so the stored
            // collection is length - 4 bytes long.
            cadTagData = new byte[length - 4];
            for (int i = 0; i < cadTagData.length; i++) {
                cadTagData[i] = buffer.get(p + i);
            }
            p = lengthField + length;
        }

        private void fonts() {
            section = "fonts";
            int fontCount = i32();
            for (int i = 0; i < fontCount; i++) {
                String name = mbString();
                // Figure 105 declares the character set as VecU16, not the VecI32 the annex claims.
                List<Integer> charSet = u16Vector();
                fonts.add(new PmiFont(name, charSet, polygonData()));
            }
        }

        private void sortOrders() {
            section = "sort orders";
            int count = i32();
            for (int i = 0; i < count; i++) {
                sortOrders.add(new PmiSortOrder(i32(), i32()));
            }
        }

        private void v102Associations() {
            section = "V102 associations";
            int count = i32();
            for (int i = 0; i < count; i++) {
                v102Associations.add(new PmiAssociation(i32(), i32(), i32(), i32(), i32()));
            }
        }

        private void v102Additions() {
            section = "V102 additions";
            // Figure 128's "Generic Entity Count" is a count-prefixed vector: the count is
            // followed by that many zero-based indices into the generic entities read earlier,
            // and only then come the per-entity records. Reading the records immediately after
            // the count desynchronises every element that carries more than one overlay.
            List<Integer> entityIndices = intVector();
            for (int entityIndex : entityIndices) {
                List<PmiV102Addition.Text> texts = new ArrayList<>();
                // Figure 130 opens each record with the index of the 2D text entity the overlay
                // starts at. The number of records is not stored: it is the owning generic
                // entity's text entity count minus this index.
                int textEntityIndex = i32();
                int textCount = derivedTextCount(entityIndex, textEntityIndex);
                for (int k = 0; k < textCount; k++) {
                    long textBinding = u64();
                    List<Float> color = floats();
                    float spacing = f32();
                    texts.add(new PmiV102Addition.Text(textEntityIndex + k, textBinding, color, spacing));
                }
                long bindings = u64();
                List<Integer> startAttributes = new ArrayList<>();
                int startCount = i32();
                for (int k = 0; k < startCount; k++) {
                    startAttributes.add(i32());
                }
                List<Integer> widths = new ArrayList<>();
                int widthCount = i32();
                for (int k = 0; k < widthCount; k++) {
                    widths.add(i16());
                }
                List<Integer> styles = new ArrayList<>();
                int styleCount = i32();
                for (int k = 0; k < styleCount; k++) {
                    styles.add(u8());
                }
                List<Float> v102Colors = floats();
                v102Additions.add(new PmiV102Addition(entityIndex, texts, bindings, startAttributes,
                        widths, styles, v102Colors));
            }
        }

        /**
         * Figure 130 does not store how many text display records follow: it derives the number
         * from the owning generic entity's text entity count minus the record's text entity index.
         * A writer that stores an out-of-range index would under- or overrun the element, so the
         * derived count is clamped to the entity's text entities.
         */
        private int derivedTextCount(int entityIndex, int textEntityIndex) {
            if (entityIndex < 0 || entityIndex >= genericEntities.size()) {
                fail("V102 addition refers to generic entity " + entityIndex
                        + " but only " + genericEntities.size() + " were read");
                return 0;
            }
            return Math.max(0, genericEntities.get(entityIndex).textEntities().size() - textEntityIndex);
        }

        private PmiProperty property() {
            section = "property";
            String key = mbString();
            int keyHidden = u8();
            String value = mbString();
            int valueHidden = u8();
            return new PmiProperty(key, keyHidden != 0, value, valueHidden != 0);
        }

        // ---- accessors ----------------------------------------------------

        private List<Integer> intVector() {
            List<Integer> values = new ArrayList<>();
            int count = i32();
            for (int i = 0; i < count; i++) {
                values.add(i32());
            }
            return values;
        }

        private List<Integer> u16Vector() {
            List<Integer> values = new ArrayList<>();
            int count = i32();
            for (int i = 0; i < count; i++) {
                values.add(u16());
            }
            return values;
        }

        private List<Float> floats() {
            List<Float> values = new ArrayList<>();
            int count = i32();
            for (int i = 0; i < count; i++) {
                values.add(f32());
            }
            return values;
        }

        private CoordF32 coordinate() {
            return new CoordF32(f32(), f32(), f32());
        }

        private CoordF32 direction() {
            return new CoordF32(f32(), f32(), f32());
        }

        private String mbString() {
            ReadFromBufferUtils.MbStringResult result = ReadFromBufferUtils.readMbString(buffer, p);
            p = result.nextIndex();
            return result.value();
        }

        private int u8() {
            int value = buffer.getUnsignedByte(p);
            p++;
            return value;
        }

        private int u16() {
            int value = buffer.getUnsignedShort(p);
            p += 2;
            return value;
        }

        private int i16() {
            short value = buffer.getShort(p);
            p += 2;
            return value;
        }

        private int i32() {
            int value = buffer.getInt(p);
            p += 4;
            return value;
        }

        private long u32() {
            long value = buffer.getUnsignedInt(p);
            p += 4;
            return value;
        }

        private long u64() {
            long value = buffer.getLong(p);
            p += 8;
            return value;
        }

        private float f32() {
            float value = buffer.getFloat(p);
            p += 4;
            return value;
        }

        private double f64() {
            double value = buffer.getDouble(p);
            p += 8;
            return value;
        }

        private void fail(String message) {
            if (failure == null) {
                failure = "[" + section + "] " + message + " (offset " + p + ")";
            }
        }
    }
}
