package io.github.tomusin.voyager.core.codec;


import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadNodesFromBufferUtils;

public record BaseAttributeDataRecord(int versionNumber, BaseAttributeDataFieldsV1Record baseAttributeDataFieldsV1Record, int jtEndIndex) {

	public static BaseAttributeDataRecord fromByteBuffer(BitByteBuffer buffer, int startIndex) {
		int versionNumber = ReadNodesFromBufferUtils.readElementVersion(buffer, startIndex);
		BaseAttributeDataFieldsV1Record baseAttributeDataFieldsV1Record =
				BaseAttributeDataFieldsV1Record.fromByteBuffer(buffer, startIndex + ReadNodesFromBufferUtils.versionWidth(buffer));
		return new BaseAttributeDataRecord(versionNumber, baseAttributeDataFieldsV1Record, baseAttributeDataFieldsV1Record.jtEndIndex());
	}
}
