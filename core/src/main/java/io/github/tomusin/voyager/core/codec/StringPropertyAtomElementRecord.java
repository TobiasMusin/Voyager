package io.github.tomusin.voyager.core.codec;


import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;
import io.github.tomusin.voyager.utils.ReadNodesFromBufferUtils;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils.MbStringResult;

public record StringPropertyAtomElementRecord(
		BasePropertyAtomDataRecord basePropertyAtomDataRecord,
		int versionNumber,
		String mbString,
		int jtEndIndex) implements BufferDeserializable {
	public static StringPropertyAtomElementRecord fromByteBuffer(BitByteBuffer buffer, int startIndex) {
		BasePropertyAtomDataRecord basePropertyAtomDataRecord = ReadNodesFromBufferUtils.readBasePropertyAtomData(startIndex, buffer);
		// The atom carries its own version number after the base property atom data. JT 9.x and
		// below store it as I16 (2 bytes); JT 10.0+ as U8 (1 byte).
		int versionWidth = ReadNodesFromBufferUtils.versionWidth(buffer);
		int versionNumber = ReadNodesFromBufferUtils.readElementVersion(buffer, basePropertyAtomDataRecord.jtEndIndex());
		MbStringResult mbString = ReadFromBufferUtils.readMbString(buffer, basePropertyAtomDataRecord.jtEndIndex() + versionWidth);
		return new StringPropertyAtomElementRecord(basePropertyAtomDataRecord, versionNumber, mbString.value(), mbString.nextIndex());
	}
	@Override
	public int jtEndIndex() {
		return jtEndIndex;
	}
}
