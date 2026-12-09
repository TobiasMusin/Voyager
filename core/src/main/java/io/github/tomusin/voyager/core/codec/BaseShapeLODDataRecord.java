package io.github.tomusin.voyager.core.codec;

import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadNodesFromBufferUtils;

// Page 92, Figure 86
public record BaseShapeLODDataRecord(int versionNumber, int jtEndIndex) {
	public static BaseShapeLODDataRecord fromByteBuffer(BitByteBuffer buffer, int startIndex) {
		// The LOD base version is I16 for JT 9.x and below, U8 for JT 10.0 and up
		// (mirrors FerroJT's read_version in read_shape_lod_data).
		int version = ReadNodesFromBufferUtils.readElementVersion(buffer, startIndex);
		int width = ReadNodesFromBufferUtils.versionWidth(buffer);
		return new BaseShapeLODDataRecord(version, startIndex + width);
	}
}