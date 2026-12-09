package io.github.tomusin.voyager.core.codec;


import io.github.tomusin.voyager.core.codec.BaseNodeDataRecord;
import io.github.tomusin.voyager.core.codec.GroupNodeDataRecord;
import io.github.tomusin.voyager.core.codec.MetaDataNodeDataRecord;
import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;
import io.github.tomusin.voyager.utils.ReadNodesFromBufferUtils;

public record PartNodeElementRecord(
		MetaDataNodeDataRecord metaDataNodeDataRecord,
		int versionNumber,
		int emptyField,
		int jtEndIndex) implements BufferDeserializable {

	public static PartNodeElementRecord fromByteBuffer(BitByteBuffer buffer, int startIndex) {
		BaseNodeDataRecord baseNodeDataRecord = ReadNodesFromBufferUtils.readBaseNodeData(startIndex, buffer);
		GroupNodeDataRecord groupNodeDataRecord = ReadNodesFromBufferUtils.readGroupNodeData(baseNodeDataRecord.jtEndIndex(), buffer, baseNodeDataRecord);
		int versionWidth = ReadNodesFromBufferUtils.versionWidth(buffer);
		int metaDataVersionNumber = ReadNodesFromBufferUtils.readElementVersion(buffer, groupNodeDataRecord.jtEndIndex());
		MetaDataNodeElementRecord metaDataElementRecord = new MetaDataNodeElementRecord(new MetaDataNodeDataRecord(groupNodeDataRecord, metaDataVersionNumber), groupNodeDataRecord.jtEndIndex() + versionWidth);
		int versionNumber = ReadNodesFromBufferUtils.readElementVersion(buffer, metaDataElementRecord.jtEndIndex());
		int emptyField = buffer.getInt(metaDataElementRecord.jtEndIndex() + versionWidth);
		int jtEndIndex = metaDataElementRecord.jtEndIndex() + versionWidth + 4;
		return new PartNodeElementRecord(metaDataElementRecord.metaDataNodeDataRecord(), versionNumber, emptyField, jtEndIndex);
	}

}
