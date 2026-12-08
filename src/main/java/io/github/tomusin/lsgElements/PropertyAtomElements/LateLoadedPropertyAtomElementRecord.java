package io.github.tomusin.lsgElements.PropertyAtomElements;


import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;
import io.github.tomusin.voyager.utils.ReadNodesFromBufferUtils;

public record LateLoadedPropertyAtomElementRecord(
		BasePropertyAtomDataRecord basePropertyAtomData,
		int versionNumber,
		String GUID,
		int segmentType,
		int payloadObjectID,
		int reserved,
		int jtEndIndex
		) implements BufferDeserializable {

	public static LateLoadedPropertyAtomElementRecord fromByteBuffer(BitByteBuffer buffer, int startIndex) {
		BasePropertyAtomDataRecord basePropertyAtomData = BasePropertyAtomDataRecord.fromByteBuffer(buffer, startIndex);
		// The LateLoaded property carries its own element version number after the base
		// property atom data. JT 9.x and below store it as I16 (2 bytes); JT 10.0+ as U8.
		// Mirrors FerroJT's LateLoaded::read (read_property_base then read_version).
		int versionWidth = ReadNodesFromBufferUtils.versionWidth(buffer);
		int versionNumber = ReadNodesFromBufferUtils.readElementVersion(buffer, basePropertyAtomData.jtEndIndex());
		int afterVersion = basePropertyAtomData.jtEndIndex() + versionWidth;
		String GUID = ReadFromBufferUtils.getGUID(buffer, afterVersion);
		int segmentType = buffer.getInt(afterVersion + 16);
		int payloadObjectID = buffer.getInt(afterVersion + 20);
		int reserved = buffer.getInt(afterVersion + 24);
		int jtEndIndex = afterVersion + 28;
		return new LateLoadedPropertyAtomElementRecord(basePropertyAtomData, versionNumber, GUID, segmentType, payloadObjectID, reserved, jtEndIndex);
	}

}
