package io.github.tomusin.voyager.core.codec;


import io.github.tomusin.voyager.core.codec.BaseNodeDataRecord;
import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;
import io.github.tomusin.voyager.utils.ReadNodesFromBufferUtils;

public record InstanceNodeElementRecord(
		BaseNodeDataRecord baseNodeDataRecord, 
		int versionNumber,
		int childNodeObjectID) implements BufferDeserializable {
	 
	public static InstanceNodeElementRecord fromByteBuffer(BitByteBuffer buffer, int startIndex) {
		BaseNodeDataRecord baseNodeDataRecord = ReadNodesFromBufferUtils.readBaseNodeData(startIndex, buffer);
		int versionWidth = ReadNodesFromBufferUtils.versionWidth(buffer);
		int versionNumber = ReadNodesFromBufferUtils.readElementVersion(buffer, baseNodeDataRecord.jtEndIndex());
		int childNodeObjectID = buffer.getInt(baseNodeDataRecord.jtEndIndex() + versionWidth);
		return new InstanceNodeElementRecord(baseNodeDataRecord, versionNumber, childNodeObjectID);
	 }

	@Override
	public int jtEndIndex() {
		return baseNodeDataRecord.jtEndIndex() + 4 + 4;
	}
}
