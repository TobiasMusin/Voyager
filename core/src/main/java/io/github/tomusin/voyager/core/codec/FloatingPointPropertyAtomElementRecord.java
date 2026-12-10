package io.github.tomusin.voyager.core.codec;


import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadNodesFromBufferUtils;

public record FloatingPointPropertyAtomElementRecord(
		BasePropertyAtomDataRecord basePropertyAtomData,
		int versionNumber,
		float value,
		int jtEndIndex
		) implements BufferDeserializable {

	public static FloatingPointPropertyAtomElementRecord fromByteBuffer(BitByteBuffer buffer, int startIndex) {
		BasePropertyAtomDataRecord basePropertyAtomData = BasePropertyAtomDataRecord.fromByteBuffer(buffer, startIndex);
		// The atom's own version number is I16 (2 bytes) in JT 9.x and below, U8 (1 byte) in JT 10.0+.
		int versionWidth = ReadNodesFromBufferUtils.versionWidth(buffer);
		int versionNumber = ReadNodesFromBufferUtils.readElementVersion(buffer, basePropertyAtomData.jtEndIndex());
		float value = buffer.getFloat(basePropertyAtomData.jtEndIndex() + versionWidth);
		return new FloatingPointPropertyAtomElementRecord(basePropertyAtomData, versionNumber, value,
				basePropertyAtomData.jtEndIndex() + versionWidth + 4);
	}
	@Override
	public int jtEndIndex() {
		return jtEndIndex;
	}

}
