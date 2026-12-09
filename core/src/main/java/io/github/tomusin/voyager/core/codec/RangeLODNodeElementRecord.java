package io.github.tomusin.voyager.core.codec;


import io.github.tomusin.voyager.core.codec.LODNodeDataRecord;
import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.datastructures.VecF32;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;
import io.github.tomusin.voyager.utils.ReadNodesFromBufferUtils;

public record RangeLODNodeElementRecord(
		LODNodeDataRecord lodNodeDataRecord,
		int versionNumber,
		VecF32 rangeLimits) implements BufferDeserializable {

	public static RangeLODNodeElementRecord fromByteBuffer(BitByteBuffer buffer, int startIndex) {
		LODNodeDataRecord lodNodeDataRecord = LODNodeDataRecord.fromByteBuffer(buffer, startIndex);
		int versionWidth = ReadNodesFromBufferUtils.versionWidth(buffer);
		int versionNumber = ReadNodesFromBufferUtils.readElementVersion(buffer, lodNodeDataRecord.jtEndIndex());
		int count = buffer.getInt(lodNodeDataRecord.jtEndIndex() + versionWidth);
		float[] valueArray = new float[count]; 
		for (int i = 0; i < count; i++) {
			valueArray[i] = buffer.getFloat(lodNodeDataRecord.jtEndIndex() + versionWidth + 4 + i * 4);
		}
		return new RangeLODNodeElementRecord(lodNodeDataRecord, versionNumber, new VecF32(count, valueArray));
	}
	@Override
	public int jtEndIndex() {
		return lodNodeDataRecord.jtEndIndex() + 4 + rangeLimits.count() * 4;
	}
}
