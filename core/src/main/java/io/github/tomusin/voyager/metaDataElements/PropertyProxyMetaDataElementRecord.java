package io.github.tomusin.voyager.metaDataElements;


import java.util.ArrayList;
import java.util.List;

import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.datastructures.DatePropertyValueRecord;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils.MbStringResult;
import io.github.tomusin.voyager.utils.ReadNodesFromBufferUtils;

public record PropertyProxyMetaDataElementRecord(
		int versionNumber,
		String mbString,
		int propertyValueType,
		String stringPropertyValue,
		int intPropertyValue,
		float floatPropertyValue,
		DatePropertyValueRecord date,
		int jtEndIndex
		) implements BufferDeserializable {

	public static PropertyProxyMetaDataElementRecord fromByteBuffer(BitByteBuffer buffer, int startIndex) {
		return readPair(buffer, startIndex + ReadNodesFromBufferUtils.versionWidth(buffer),
				ReadNodesFromBufferUtils.readElementVersion(buffer, startIndex));
	}

	/** One version precedes the entire sequence of pairs; an empty key ends it. */
	public static List<PropertyProxyMetaDataElementRecord> readProperties(BitByteBuffer buffer, int start, int end) {
		var properties = new ArrayList<PropertyProxyMetaDataElementRecord>();
		int version = ReadNodesFromBufferUtils.readElementVersion(buffer, start);
		int offset = start + ReadNodesFromBufferUtils.versionWidth(buffer);
		while (offset < end) {
			var pair = readPair(buffer, offset, version);
			if (pair.jtEndIndex() > end) {
				throw new IllegalArgumentException("Metadata property crosses element boundary at " + offset);
			}
			if (pair.mbString().isEmpty()) {
				break;
			}
			properties.add(pair);
			offset = pair.jtEndIndex();
		}
		return properties;
	}

	private static PropertyProxyMetaDataElementRecord readPair(BitByteBuffer buffer, int offset, int versionNumber) {
		int propertyValueType = 0;
		
		String stringPropertyValue = null;
		int intPropertyValue = 0;
		float floatPropertyValue = 0;
		DatePropertyValueRecord date = null;
		
		MbStringResult mbStringResult = ReadFromBufferUtils.readMbString(buffer, offset);
		String mbString = mbStringResult.value();
		int jtEndIndex = mbStringResult.nextIndex();
		if (!mbString.isEmpty()) {
			propertyValueType = ReadFromBufferUtils.readUnsignedByte(buffer, jtEndIndex);
			switch (propertyValueType) {
			case 1:
				mbStringResult =  ReadFromBufferUtils.readMbString(buffer, jtEndIndex + 1);
				stringPropertyValue = mbStringResult.value();
				jtEndIndex = mbStringResult.nextIndex();
				break;
			case 2:
				intPropertyValue = buffer.getInt(jtEndIndex + 1);
				jtEndIndex += 5;
				break;
			case 3:
				floatPropertyValue = buffer.getFloat(jtEndIndex + 1);
				jtEndIndex += 5;
				break;
			case 4:
				date = DatePropertyValueRecord.fromBuffer(buffer, jtEndIndex + 1);
				jtEndIndex = date.jtEndIndex();
				break;
			default:
				throw new IllegalArgumentException("Unknown metadata property type " + propertyValueType + " at " + jtEndIndex);
			}
		}
		return new PropertyProxyMetaDataElementRecord(versionNumber, mbString, propertyValueType, stringPropertyValue, intPropertyValue, floatPropertyValue, date, jtEndIndex);
	}
}
