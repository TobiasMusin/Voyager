package io.github.tomusin.lsgElements;


import io.github.tomusin.lsgDataRecords.BaseNodeDataRecord;
import io.github.tomusin.lsgDataRecords.GroupNodeDataRecord;
import io.github.tomusin.lsgDataRecords.MetaDataNodeDataRecord;
import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;
import io.github.tomusin.voyager.utils.ReadNodesFromBufferUtils;

public record MetaDataNodeElementRecord(
		MetaDataNodeDataRecord metaDataNodeDataRecord,
		int jtEndIndex
		) implements BufferDeserializable {

	 public static MetaDataNodeElementRecord fromByteBuffer(BitByteBuffer buffer, int startIndex) {
		 BaseNodeDataRecord baseNodeDataRecord = ReadNodesFromBufferUtils.readBaseNodeData(startIndex, buffer);
		 GroupNodeDataRecord groupNodeDataRecord = ReadNodesFromBufferUtils.readGroupNodeData(baseNodeDataRecord.jtEndIndex(), buffer, baseNodeDataRecord);
		 int versionWidth = ReadNodesFromBufferUtils.versionWidth(buffer);
		 int versionNumber = ReadNodesFromBufferUtils.readElementVersion(buffer, groupNodeDataRecord.jtEndIndex());
		 return new MetaDataNodeElementRecord(new MetaDataNodeDataRecord(groupNodeDataRecord, versionNumber), groupNodeDataRecord.jtEndIndex() + versionWidth);
	 }
	@Override
	public int jtEndIndex() {
		return jtEndIndex;
	}

}
