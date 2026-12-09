package io.github.tomusin.voyager.core.codec;


import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;
import io.github.tomusin.voyager.utils.ReadNodesFromBufferUtils;

public record TopoMeshLODDataRecord(
		int versionNumber,
		long vertexRecordsObjectID, int jtEndIndex) implements BufferDeserializable {

	// Page 93, Figure 88
	public static TopoMeshLODDataRecord fromByteBuffer(BitByteBuffer buffer, int startIndex) {
		// The TopoMesh LOD version is I16 for JT 9.x and below, U8 for JT 10.0 and up
		// (FerroJT read_shape_lod_data: the fields between the binding and the coder
		// input are read with read_version(), so their width tracks the major version).
		int versionWidth = ReadNodesFromBufferUtils.versionWidth(buffer);
		int versionNumber = ReadNodesFromBufferUtils.readElementVersion(buffer, startIndex);
		long vertexRecordsObjectID = ReadFromBufferUtils.readUnsignedInt(buffer, startIndex + versionWidth);
		return new TopoMeshLODDataRecord(versionNumber, vertexRecordsObjectID, startIndex + versionWidth + 4);
	}
}