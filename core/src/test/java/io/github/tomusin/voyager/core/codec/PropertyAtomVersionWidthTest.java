package io.github.tomusin.voyager.core.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.datastructures.DatePropertyValueRecord;
import io.github.tomusin.voyager.metaDataElements.PropertyProxyMetaDataElementRecord;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;

/**
 * Element and atom version numbers are I16 (2 bytes) in JT 9.x and below and U8 (1 byte) from
 * JT 10.0 on. Every property-atom record has to honour that width, otherwise the payload of a
 * JT 9.5 file starts one byte early: the string length is read across the version boundary and
 * the reader walks off the end of the segment.
 *
 * <p>The layouts asserted here are the ones observed byte-for-byte in real JT 9.5 and JT 10.3
 * logical segments.</p>
 */
class PropertyAtomVersionWidthTest {

	private static BitByteBuffer buffer(byte[] bytes, int majorVersion) {
		BitByteBuffer b = new BitByteBuffer(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN));
		b.setMajorVersion(majorVersion);
		return b;
	}

	/** Appends an mbString: I32 char count followed by that many UTF-16LE code units. */
	private static void putMbString(ByteBuffer buf, String value) {
		buf.putInt(value.length());
		buf.put(value.getBytes(StandardCharsets.UTF_16LE));
	}

	private static ByteBuffer allocate(int capacity) {
		return ByteBuffer.allocate(capacity).order(ByteOrder.LITTLE_ENDIAN);
	}

	@Test
	void stringPropertyAtomDecodesInJt95() {
		ByteBuffer buf = allocate(64);
		buf.putShort((short) 1);                 // base property atom version (I16 in 9.x)
		buf.putInt(0x4000_0000);                 // state flags
		buf.putShort((short) 1);                 // atom version (I16 in 9.x)
		putMbString(buf, "LODLab");
		BitByteBuffer b = buffer(buf.array(), 9);

		StringPropertyAtomElementRecord record = StringPropertyAtomElementRecord.fromByteBuffer(b, 0);

		assertEquals(1, record.versionNumber());
		assertEquals("LODLab", record.mbString());
		// 2 + 4 (base) + 2 (atom version) + 4 (char count) + 12 (chars)
		assertEquals(24, record.jtEndIndex());
	}

	@Test
	void stringPropertyAtomDecodesInJt10() {
		ByteBuffer buf = allocate(64);
		buf.put((byte) 2);                       // base property atom version (U8 in 10+)
		buf.putInt(0x4000_0040);                 // state flags
		buf.put((byte) 2);                       // atom version (U8 in 10+)
		putMbString(buf, "SUBNODE");
		BitByteBuffer b = buffer(buf.array(), 10);

		StringPropertyAtomElementRecord record = StringPropertyAtomElementRecord.fromByteBuffer(b, 0);

		assertEquals(2, record.versionNumber());
		assertEquals("SUBNODE", record.mbString());
		// 1 + 4 (base) + 1 (atom version) + 4 (char count) + 14 (chars)
		assertEquals(24, record.jtEndIndex());
	}

	@Test
	void integerAndFloatingPointPropertyAtomsDecodeInJt95() {
		ByteBuffer buf = allocate(32);
		buf.putShort((short) 1);
		buf.putInt(0x4000_0000);
		buf.putShort((short) 1);
		buf.putInt(-17);
		BitByteBuffer b = buffer(buf.array(), 9);

		IntegerPropertyAtomElementRecord intRecord = IntegerPropertyAtomElementRecord.fromByteBuffer(b, 0);
		assertEquals(1, intRecord.versionNumber());
		assertEquals(-17, intRecord.value());
		assertEquals(12, intRecord.jtEndIndex());

		buf.clear();
		buf.putShort((short) 1);
		buf.putInt(0x4000_0000);
		buf.putShort((short) 1);
		buf.putFloat(2.5f);
		b = buffer(buf.array(), 9);

		FloatingPointPropertyAtomElementRecord floatRecord = FloatingPointPropertyAtomElementRecord.fromByteBuffer(b, 0);
		assertEquals(1, floatRecord.versionNumber());
		assertEquals(2.5f, floatRecord.value());
		assertEquals(12, floatRecord.jtEndIndex());
	}

	@Test
	void datePropertyAtomDecodesInJt95() {
		ByteBuffer buf = allocate(32);
		buf.putShort((short) 1);
		buf.putInt(0x4000_0000);
		buf.putShort((short) 1);
		for (short v : new short[]{2024, 5, 17, 9, 30, 45}) {
			buf.putShort(v);
		}
		BitByteBuffer b = buffer(buf.array(), 9);

		DatePropertyAtomElementRecord record = DatePropertyAtomElementRecord.fromByteBuffer(b, 0);

		assertEquals(1, record.versionNumber());
		DatePropertyValueRecord date = record.datePropertyValueRecord();
		assertEquals(2024, date.year());
		// 2 + 4 (base) + 2 (atom version) + 12 (date)
		assertEquals(20, record.jtEndIndex());
	}

	@Test
	void propertyProxyMetaDataElementDecodesInJt95() {
		ByteBuffer buf = allocate(128);
		buf.putShort((short) 1);                 // element version (I16 in 9.x)
		putMbString(buf, "CAD_SURFACE_AREA::");
		buf.put((byte) 1);                       // propertyValueType = string
		putMbString(buf, "471.23");
		BitByteBuffer b = buffer(buf.array(), 9);

		PropertyProxyMetaDataElementRecord record = PropertyProxyMetaDataElementRecord.fromByteBuffer(b, 0);

		assertEquals(1, record.versionNumber());
		assertEquals("CAD_SURFACE_AREA::", record.mbString());
		assertEquals(1, record.propertyValueType());
		assertEquals("471.23", record.stringPropertyValue());
	}

	@Test
	void propertyProxyMetaDataElementDecodesInJt10() {
		ByteBuffer buf = allocate(128);
		buf.put((byte) 1);                       // element version (U8 in 10+)
		putMbString(buf, "CAD_SURFACE_AREA::");
		buf.put((byte) 2);                       // propertyValueType = integer
		buf.putInt(42);
		BitByteBuffer b = buffer(buf.array(), 10);

		PropertyProxyMetaDataElementRecord record = PropertyProxyMetaDataElementRecord.fromByteBuffer(b, 0);

		assertEquals("CAD_SURFACE_AREA::", record.mbString());
		assertEquals(2, record.propertyValueType());
		assertEquals(42, record.intPropertyValue());
	}

	@Test
	void propertyProxyReadsFollowingPairsWithoutRepeatingTheVersion() {
		for (int version : new int[] {9, 10}) {
			ByteBuffer buf = allocate(128);
			if (version == 9) {
				buf.putShort((short) 1);
			} else {
				buf.put((byte) 1);
			}
			putMbString(buf, "Count");
			buf.put((byte) 2).putInt(7);
			putMbString(buf, "LAYER::");
			buf.put((byte) 1);
			putMbString(buf, "1,42");
			putMbString(buf, "");
			var properties = PropertyProxyMetaDataElementRecord.readProperties(
					buffer(buf.array(), version), 0, buf.position());
			assertEquals(2, properties.size());
			assertEquals("LAYER::", properties.get(1).mbString());
			assertEquals("1,42", properties.get(1).stringPropertyValue());
		}
	}

	@Test
	void readMbStringReportsOffsetsInsteadOfWalkingOffTheBuffer() {
		ByteBuffer buf = allocate(16);
		buf.putInt(0, 256); // a length that cannot fit in a 16 byte segment
		BitByteBuffer b = buffer(buf.array(), 9);

		IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
				() -> ReadFromBufferUtils.readMbString(b, 0));

		assertTrue(e.getMessage().contains("256 chars"), e.getMessage());
		assertTrue(e.getMessage().contains("only 16 bytes"), e.getMessage());
	}
}
