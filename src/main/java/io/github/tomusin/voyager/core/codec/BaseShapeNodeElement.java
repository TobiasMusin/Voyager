package io.github.tomusin.voyager.core.codec;


import io.github.tomusin.voyager.core.codec.BaseShapeDataRecord;
import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadNodesFromBufferUtils;

public record BaseShapeNodeElement(BaseShapeDataRecord baseShapeDataRecord) implements BufferDeserializable {
	public static BaseShapeNodeElement fromByteBuffer(BitByteBuffer buffer, int startIndex) {
//		BaseShapeDataRecord baseShapeDataRecord = ReadNodesFromBufferUtils.readBaseShapeDataFromOlderVersionsOrShittyWriters(startIndex, buffer);
		BaseShapeDataRecord baseShapeDataRecord = ReadNodesFromBufferUtils.readBaseShapeData(startIndex, buffer);
		return new BaseShapeNodeElement(baseShapeDataRecord);
	}

	@Override
	public int jtEndIndex() {
		return baseShapeDataRecord.jtEndIndex();
	}
}
