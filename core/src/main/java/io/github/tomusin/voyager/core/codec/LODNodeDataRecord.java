package io.github.tomusin.voyager.core.codec;


import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;
import io.github.tomusin.voyager.utils.ReadNodesFromBufferUtils;

public record LODNodeDataRecord(
		GroupNodeDataRecord groupNodeDataRecord,
		int versionNumber,
		int jtEndIndex) {
	
	public static LODNodeDataRecord fromByteBuffer(BitByteBuffer buffer, int startIndex) {
		BaseNodeDataRecord baseNodeDataRecord = ReadNodesFromBufferUtils.readBaseNodeData(startIndex, buffer);
		GroupNodeDataRecord groupNodeDataRecord = ReadNodesFromBufferUtils.readGroupNodeData(baseNodeDataRecord.jtEndIndex(), buffer, baseNodeDataRecord);
		int versionWidth = ReadNodesFromBufferUtils.versionWidth(buffer);
		return new LODNodeDataRecord(groupNodeDataRecord, ReadNodesFromBufferUtils.readElementVersion(buffer, groupNodeDataRecord.jtEndIndex()), groupNodeDataRecord.jtEndIndex() + versionWidth);
	}
}
