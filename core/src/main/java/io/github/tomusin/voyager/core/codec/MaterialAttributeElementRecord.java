package io.github.tomusin.voyager.core.codec;

import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.datastructures.RGBARecord;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;
import io.github.tomusin.voyager.utils.ReadNodesFromBufferUtils;

/**
 * JT Material Attribute Element (GUID {@code {10dd1030-2ac8-11d1-9b-6b-00-80-c7-bb-59-97}}).
 *
 * <p>The four colour blocks are variable length: a block is a single {@code f32} grey value
 * (expanded to an opaque RGB quadruple) when the matching data flag pair is set, and four
 * {@code f32} components otherwise. The scalar tail depends on the file version: JT 10.0 and up
 * always store shininess, reflectivity and bumpiness, plus a palette index from version 2 on;
 * JT 9.x stores shininess only, plus reflectivity for version 2 materials.
 */
public record MaterialAttributeElementRecord(
		BaseAttributeDataRecord baseAttributeDataRecord,
		int versionNumber,
		int dataFlags,
		RGBARecord ambientColor,
		RGBARecord diffuseColorAndAlpha,
		RGBARecord specularColor,
		RGBARecord emissionColor,
		float shininess,
		float reflectivity,
		float bumpiness,
		BaseAttributeDataFieldsV2Record baseAttributeDataFieldsV2Record,
		int jtEndIndex
		) implements BufferDeserializable {

	/** Data flag pattern saying the ambient colour is stored as a single grey value. */
	private static final int AMBIENT_GREY = 3;
	/** Data flag pattern saying the specular colour is stored as a single grey value. */
	private static final int SPECULAR_GREY = 5;
	/** Data flag pattern saying the emission colour is stored as a single grey value. */
	private static final int EMISSION_GREY = 9;

	public static MaterialAttributeElementRecord fromByteBuffer(BitByteBuffer buffer, int startIndex) {
		BaseAttributeDataRecord baseAttributeDataRecord = BaseAttributeDataRecord.fromByteBuffer(buffer, startIndex);
		int versionNumber = baseAttributeDataRecord.versionNumber();
		int cursor = baseAttributeDataRecord.jtEndIndex();

		// Attributes carry a second version number after the shared base fields.
		if (buffer.getMajorVersion() > 8) {
			cursor += ReadNodesFromBufferUtils.versionWidth(buffer);
		}

		int dataFlags = ReadFromBufferUtils.readUnsignedShort(buffer, cursor);
		cursor += 2;

		RGBARecord ambientColor = readColour(buffer, cursor, (dataFlags & AMBIENT_GREY) == AMBIENT_GREY);
		RGBARecord diffuseColorAndAlpha = readColour(buffer, ambientColor.jtEndIndex(), false);
		RGBARecord specularColor = readColour(buffer, diffuseColorAndAlpha.jtEndIndex(), (dataFlags & SPECULAR_GREY) == SPECULAR_GREY);
		RGBARecord emissionColor = readColour(buffer, specularColor.jtEndIndex(), (dataFlags & EMISSION_GREY) == EMISSION_GREY);
		cursor = emissionColor.jtEndIndex();

		float shininess = buffer.getFloat(cursor);
		cursor += 4;

		float reflectivity = 0f;
		float bumpiness = 0f;
		BaseAttributeDataFieldsV2Record baseAttributeDataFieldsV2Record = null;
		if (buffer.getMajorVersion() >= 10) {
			reflectivity = buffer.getFloat(cursor);
			bumpiness = buffer.getFloat(cursor + 4);
			cursor += 8;
			if (versionNumber >= 2) {
				baseAttributeDataFieldsV2Record = BaseAttributeDataFieldsV2Record.fromByteBuffer(buffer, cursor);
				cursor = baseAttributeDataFieldsV2Record.jtEndIndex();
			}
		} else if (versionNumber == 2) {
			reflectivity = buffer.getFloat(cursor);
			cursor += 4;
		}

		return new MaterialAttributeElementRecord(
				baseAttributeDataRecord,
				versionNumber,
				dataFlags,
				ambientColor,
				diffuseColorAndAlpha,
				specularColor,
				emissionColor,
				shininess,
				reflectivity,
				bumpiness,
				baseAttributeDataFieldsV2Record,
				cursor);
	}

	private static RGBARecord readColour(BitByteBuffer buffer, int startIndex, boolean singleGrey) {
		if (singleGrey) {
			float grey = buffer.getFloat(startIndex);
			return new RGBARecord(grey, grey, grey, 1f, startIndex + 4);
		}
		return RGBARecord.fromByteBuffer(buffer, startIndex);
	}
}
