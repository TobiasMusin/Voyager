package io.github.tomusin.voyager.core.codec;


import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;

public record BaseAttributeDataFieldsV1Record(int stateFlags, long fieldInhibitFlags, long fieldFinalFlags, int jtEndIndex) {
	public static BaseAttributeDataFieldsV1Record fromByteBuffer(BitByteBuffer buffer, int startIndex) {
		int stateFlags = ReadFromBufferUtils.readUnsignedByte(buffer, startIndex);
		long fieldInhibitFlags = ReadFromBufferUtils.readUnsignedInt(buffer, startIndex + 1);
		// fieldFinalFlags only exists from JT 10.0 on.
		long fieldFinalFlags = 0;
		int jtEndIndex = startIndex + 5;
		if (buffer.getMajorVersion() >= 10) {
			fieldFinalFlags = ReadFromBufferUtils.readUnsignedInt(buffer, startIndex + 5);
			jtEndIndex = startIndex + 9;
		}
		return new BaseAttributeDataFieldsV1Record(stateFlags, fieldInhibitFlags, fieldFinalFlags, jtEndIndex);
	}
}
