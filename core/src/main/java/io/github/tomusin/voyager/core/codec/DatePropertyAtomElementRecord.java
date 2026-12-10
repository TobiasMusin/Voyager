package io.github.tomusin.voyager.core.codec;


import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.datastructures.DatePropertyValueRecord;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadNodesFromBufferUtils;

public record DatePropertyAtomElementRecord(
		BasePropertyAtomDataRecord basePropertyAtomData,
		int versionNumber,
		DatePropertyValueRecord datePropertyValueRecord
		) implements BufferDeserializable {

	public static DatePropertyAtomElementRecord fromByteBuffer(BitByteBuffer buffer, int startIndex) {
		BasePropertyAtomDataRecord basePropertyAtomData = BasePropertyAtomDataRecord.fromByteBuffer(buffer, startIndex);
		// The atom's own version number is I16 (2 bytes) in JT 9.x and below, U8 (1 byte) in JT 10.0+.
		int versionWidth = ReadNodesFromBufferUtils.versionWidth(buffer);
		int versionNumber = ReadNodesFromBufferUtils.readElementVersion(buffer, basePropertyAtomData.jtEndIndex());
		DatePropertyValueRecord datePropertyValueRecord = DatePropertyValueRecord.fromBuffer(buffer, basePropertyAtomData.jtEndIndex() + versionWidth);
		return new DatePropertyAtomElementRecord(basePropertyAtomData, versionNumber, datePropertyValueRecord);
	}
	@Override
	public int jtEndIndex() {
		return datePropertyValueRecord.jtEndIndex();
	}

}
