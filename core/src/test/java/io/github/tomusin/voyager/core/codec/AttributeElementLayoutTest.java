package io.github.tomusin.voyager.core.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.Matrix4x4f;
import io.github.tomusin.voyager.utils.BitByteBuffer;

/**
 * Attribute elements store their version numbers as I16 (2 bytes) in JT 9.x and below and as U8
 * (1 byte) from JT 10.0 on, and their tails are version dependent: the shared base only carries
 * the final-flags word from JT 10.0 on, materials switch their scalar tail between the JT 9.x and
 * JT 10.x shapes, and the shared palette-index fields are written by both materials and transforms
 * only once the element declares base attribute version 2. Reading any of these with a fixed layout
 * silently misaligns every following field.
 *
 * <p>The layouts asserted here are the ones observed byte-for-byte in real JT 9.5 and JT 10.x
 * logical segments.</p>
 */
class AttributeElementLayoutTest {

	/** Size of the logical element header that precedes an element body. */
	private static final int ELEMENT_HEADER_BYTES = 25;

	/** GUID of the geometric transform attribute element. */
	private static final String TRANSFORM_GUID = "{10DD1083-2AC8-11D1-9B-6B-00-80-C7-BB-59-97}";

	/**
	 * Wraps an element body in a logical element header so that records which derive the element
	 * end from the header see a consistent length.
	 */
	private static BitByteBuffer elementBuffer(byte[] body, String guid, int majorVersion) {
		ByteBuffer buf = ByteBuffer.allocate(ELEMENT_HEADER_BYTES + body.length).order(ByteOrder.LITTLE_ENDIAN);
		buf.putInt(body.length + ELEMENT_HEADER_BYTES - 4);
		putGuid(buf, guid);
		buf.put((byte) 2);
		buf.putInt(1);
		buf.put(body);
		BitByteBuffer b = new BitByteBuffer(ByteBuffer.wrap(buf.array()).order(ByteOrder.LITTLE_ENDIAN));
		b.setMajorVersion(majorVersion);
		return b;
	}

	/** Writes a GUID the way the logical element header stores it: four-byte int, two shorts, eight bytes. */
	private static void putGuid(ByteBuffer buf, String guid) {
		String[] parts = guid.replace("{", "").replace("}", "").split("-");
		buf.putInt(Integer.parseUnsignedInt(parts[0], 16));
		buf.putShort((short) Integer.parseUnsignedInt(parts[1], 16));
		buf.putShort((short) Integer.parseUnsignedInt(parts[2], 16));
		for (int i = 3; i < parts.length; i++) {
			buf.put((byte) Integer.parseUnsignedInt(parts[i], 16));
		}
	}

	private static ByteBuffer body(int capacity) {
		return ByteBuffer.allocate(capacity).order(ByteOrder.LITTLE_ENDIAN);
	}

	@Test
	void transformAttributeDecodesInJt95() {
		// ver(I16) | state(u8) | inhibit(u32) | ver2(I16) | mask(u16) | f64 slots
		ByteBuffer buf = body(35);
		buf.putShort((short) 1);
		buf.put((byte) 0);
		buf.putInt(0);
		buf.putShort((short) 1);
		buf.putShort((short) 0x000E);            // slots 12, 13 and 14: the translation column
		buf.putDouble(0.0);                      // slot 12: m03
		buf.putDouble(-9.0);                     // slot 13: m13
		buf.putDouble(3.299811);                 // slot 14: m23
		BitByteBuffer b = elementBuffer(buf.array(), TRANSFORM_GUID, 9);

		GeometricTransformAttributeElementRecord record =
				GeometricTransformAttributeElementRecord.fromByteBuffer(b, ELEMENT_HEADER_BYTES);

		assertEquals(1, record.versionNumber());
		assertEquals(0x000E, record.storedFlags());
		assertEquals(0f, record.transform().m03());
		assertEquals(-9f, record.transform().m13());
		assertEquals(3.299811f, record.transform().m23());
		assertEquals(1f, record.transform().m00());
		assertTrue(record.transform().isIdentity() == false);
		// 2 + 1 + 4 + 2 + 2 (prefix) + 3 * 8 (slots) = 35
		assertEquals(ELEMENT_HEADER_BYTES + 35, record.jtEndIndex());
	}

	@Test
	void transformAttributeWithEmptyMaskIsIdentityInJt95() {
		ByteBuffer buf = body(11);
		buf.putShort((short) 1);
		buf.put((byte) 0);
		buf.putInt(0);
		buf.putShort((short) 1);
		buf.putShort((short) 0);
		BitByteBuffer b = elementBuffer(buf.array(), TRANSFORM_GUID, 9);

		GeometricTransformAttributeElementRecord record =
				GeometricTransformAttributeElementRecord.fromByteBuffer(b, ELEMENT_HEADER_BYTES);

		assertTrue(record.transform().isIdentity());
		assertEquals(ELEMENT_HEADER_BYTES + 11, record.jtEndIndex());
	}

	@Test
	void transformAttributeDecodesInJt10() {
		// ver(u8) | state(u8) | inhibit(u32) | final(u32) | ver2(u8) | mask(u16) | f64 slots | palette(u32)
		ByteBuffer buf = body(41);
		buf.put((byte) 2);
		buf.put((byte) 0);
		buf.putInt(0);
		buf.putInt(0);
		buf.put((byte) 2);
		buf.putShort((short) 0x000E);
		buf.putDouble(1.0);
		buf.putDouble(2.0);
		buf.putDouble(3.0);
		buf.putInt(0xFFFF_FFFF);                 // palette index -1: the fallback palette entry
		BitByteBuffer b = elementBuffer(buf.array(), TRANSFORM_GUID, 10);

		GeometricTransformAttributeElementRecord record =
				GeometricTransformAttributeElementRecord.fromByteBuffer(b, ELEMENT_HEADER_BYTES);

		assertEquals(2, record.versionNumber());
		assertEquals(1f, record.transform().m03());
		assertEquals(2f, record.transform().m13());
		assertEquals(3f, record.transform().m23());
		assertEquals(0xFFFF_FFFFL, record.baseAttributeDataFieldsV2Record().paletteIndex());
		// 1 + 1 + 4 + 4 + 1 + 2 (prefix) + 3 * 8 (slots) + 4 (palette) = 41
		assertEquals(ELEMENT_HEADER_BYTES + 41, record.jtEndIndex());
	}

	@Test
	void transformAttributeWithoutPaletteStopsAfterTheLastMatrixSlot() {
		// A JT 10.x element that declares base attribute version 1 has no final flags and no palette
		// index, so the matrix slots really are the end of the element.
		ByteBuffer buf = body(35);
		buf.put((byte) 1);
		buf.put((byte) 0);
		buf.putInt(0);
		buf.put((byte) 1);
		buf.putShort((short) 0x000E);
		buf.putDouble(1.0);
		buf.putDouble(2.0);
		buf.putDouble(3.0);
		BitByteBuffer b = elementBuffer(buf.array(), TRANSFORM_GUID, 10);

		GeometricTransformAttributeElementRecord record =
				GeometricTransformAttributeElementRecord.fromByteBuffer(b, ELEMENT_HEADER_BYTES);

		assertEquals(1, record.baseAttributeDataRecord().versionNumber());
		assertNull(record.baseAttributeDataFieldsV2Record());
		// 1 + 1 + 4 + 1 + 2 (prefix) + 3 * 8 (slots) = 35
		assertEquals(ELEMENT_HEADER_BYTES + 35, record.jtEndIndex());
	}

	@Test
	void materialAttributeTailIsVersionDependentInJt95() {
		// ver(I16) | state(u8) | inhibit(u32) | ver2(I16) | flags(u16) | 4 x RGBA | shininess | reflectivity
		ByteBuffer buf = body(83);
		buf.putShort((short) 2);
		buf.put((byte) 0);
		buf.putInt(0);
		buf.putShort((short) 2);
		buf.putShort((short) 0x3980);
		writeColour(buf, 0.2f, 0.2f, 0.2f, 1f);
		writeColour(buf, 0.8f, 0.1f, 0.1f, 1f);
		writeColour(buf, 0.5f, 0.5f, 0.5f, 1f);
		writeColour(buf, 0f, 0f, 0f, 1f);
		buf.putFloat(0.4f);                      // shininess
		buf.putFloat(0.6f);                      // reflectivity (version 2 only)
		BitByteBuffer b = elementBuffer(buf.array(), "{10dd1030-2ac8-11d1-9b-6b-00-80-c7-bb-59-97}", 9);

		MaterialAttributeElementRecord record =
				MaterialAttributeElementRecord.fromByteBuffer(b, ELEMENT_HEADER_BYTES);

		assertEquals(2, record.versionNumber());
		assertEquals(0x3980, record.dataFlags());
		assertEquals(0.8f, record.diffuseColorAndAlpha().r());
		assertEquals(0.1f, record.diffuseColorAndAlpha().g());
		assertEquals(0.4f, record.shininess());
		assertEquals(0.6f, record.reflectivity());
		assertEquals(0f, record.bumpiness());
		assertEquals(null, record.baseAttributeDataFieldsV2Record());
		// 2 + 1 + 4 + 2 + 2 (prefix) + 64 (colours) + 4 + 4 = 83
		assertEquals(ELEMENT_HEADER_BYTES + 83, record.jtEndIndex());
	}

	@Test
	void materialAttributeDecodesJt10ScalarsAndPalette() {
		// ver(u8) | state(u8) | inhibit(u32) | final(u32) | ver2(u8) | flags(u16) | 4 x RGBA
		// | shininess | reflectivity | bumpiness | palette(u32)
		ByteBuffer buf = body(93);
		buf.put((byte) 2);
		buf.put((byte) 0);
		buf.putInt(0);
		buf.putInt(0);
		buf.put((byte) 2);
		buf.putShort((short) 0x3990);
		writeColour(buf, 0.2f, 0.2f, 0.2f, 1f);
		writeColour(buf, 0.8f, 0.1f, 0.1f, 1f);
		writeColour(buf, 0.5f, 0.5f, 0.5f, 1f);
		writeColour(buf, 0f, 0f, 0f, 1f);
		buf.putFloat(0.4f);
		buf.putFloat(0.6f);
		buf.putFloat(0.7f);
		buf.putInt(7);
		BitByteBuffer b = elementBuffer(buf.array(), "{10dd1030-2ac8-11d1-9b-6b-00-80-c7-bb-59-97}", 10);

		MaterialAttributeElementRecord record =
				MaterialAttributeElementRecord.fromByteBuffer(b, ELEMENT_HEADER_BYTES);

		assertEquals(2, record.versionNumber());
		assertEquals(0.4f, record.shininess());
		assertEquals(0.6f, record.reflectivity());
		assertEquals(0.7f, record.bumpiness());
		assertEquals(7L, record.baseAttributeDataFieldsV2Record().paletteIndex());
		// 1 + 1 + 4 + 4 + 1 + 2 (prefix) + 64 (colours) + 12 (scalars) + 4 (palette) = 93
		assertEquals(ELEMENT_HEADER_BYTES + 93, record.jtEndIndex());
	}

	@Test
	void materialAttributeExpandsGreyColourBlocks() {
		// flags & 3 == 3: ambient is a single grey value; flags & 5 == 5: specular likewise.
		ByteBuffer buf = body(55);
		buf.putShort((short) 1);
		buf.put((byte) 0);
		buf.putInt(0);
		buf.putShort((short) 1);
		buf.putShort((short) 0x0007);
		buf.putFloat(0.3f);                      // ambient grey
		writeColour(buf, 0.8f, 0.1f, 0.1f, 1f);  // diffuse is always four components
		buf.putFloat(0.9f);                      // specular grey
		writeColour(buf, 0f, 0f, 0f, 1f);        // emission
		buf.putFloat(0.4f);                      // shininess
		BitByteBuffer b = elementBuffer(buf.array(), "{10dd1030-2ac8-11d1-9b-6b-00-80-c7-bb-59-97}", 9);

		MaterialAttributeElementRecord record =
				MaterialAttributeElementRecord.fromByteBuffer(b, ELEMENT_HEADER_BYTES);

		assertEquals(0.3f, record.ambientColor().r());
		assertEquals(0.3f, record.ambientColor().g());
		assertEquals(0.3f, record.ambientColor().b());
		assertEquals(1f, record.ambientColor().a());
		assertEquals(0.9f, record.specularColor().r());
		assertEquals(0.8f, record.diffuseColorAndAlpha().r());
		// 2 + 1 + 4 + 2 + 2 (prefix) + 4 + 16 + 4 + 16 (colours) + 4 (shininess) = 55
		assertEquals(ELEMENT_HEADER_BYTES + 55, record.jtEndIndex());
	}

	@Test
	void lineStyleAttributeHonoursVersionWidth() {
		// JT 9.x: ver(I16) | flags(u8) | lineWidth(f32)
		ByteBuffer buf = body(14);
		buf.putShort((short) 1);
		buf.put((byte) 0);
		buf.putInt(0);
		buf.putShort((short) 1);                 // attribute's own version (I16 in 9.x)
		buf.put((byte) 1);                       // flags
		buf.putFloat(2.5f);                      // line width
		BitByteBuffer b = elementBuffer(buf.array(), "{10DD10C4-2AC8-11D1-9B-6B-00-80-C7-BB-59-97}", 9);

		LineStyleAttributeElementRecord record =
				LineStyleAttributeElementRecord.fromByteBuffer(b, ELEMENT_HEADER_BYTES);

		assertEquals(1, record.versionNumber());
		assertEquals(1, record.dataFlags());
		assertEquals(2.5f, record.lineWidth());
		// 2 + 1 + 4 (base) + 2 (own version) + 1 (flags) + 4 (line width) = 14
		assertEquals(ELEMENT_HEADER_BYTES + 14, record.jtEndIndex());
	}

	@Test
	void matrixSlotsAreColumnMajor() {
		// Slot 12 is the translation X component, i.e. row 0 of the last column.
		ByteBuffer buf = body(19);
		buf.putShort((short) 1);
		buf.put((byte) 0);
		buf.putInt(0);
		buf.putShort((short) 1);
		buf.putShort((short) 0x0008);            // slot 12 = 0x8000 >>> 12
		buf.putDouble(5.0);
		BitByteBuffer b = elementBuffer(buf.array(), TRANSFORM_GUID, 9);

		GeometricTransformAttributeElementRecord record =
				GeometricTransformAttributeElementRecord.fromByteBuffer(b, ELEMENT_HEADER_BYTES);

		Matrix4x4f matrix = record.transform();
		assertEquals(5f, matrix.m03());
		assertEquals(0f, matrix.m13());
	}

	private static void writeColour(ByteBuffer buf, float r, float g, float b, float a) {
		buf.putFloat(r);
		buf.putFloat(g);
		buf.putFloat(b);
		buf.putFloat(a);
	}
}
