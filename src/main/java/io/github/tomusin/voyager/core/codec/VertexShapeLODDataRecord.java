package io.github.tomusin.voyager.core.codec;

import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;
import io.github.tomusin.voyager.utils.ReadNodesFromBufferUtils;

// Page 90, Figure 85
public record VertexShapeLODDataRecord(
		BaseShapeLODDataRecord baseShapeLODData, 
		int versionNumber, 
		long vertexBindings, 
		TopoMeshCompressedLODDataRecord topoMeshCompressedLODDataRecord,
		TopoMeshTopologicallyCompressedLODDataRecord topoMeshTopologicallyCompressedLODDataRecord
		) implements BufferDeserializable {

	public static VertexShapeLODDataRecord fromByteBuffer(BitByteBuffer buffer, int startIndex, boolean shapeIsTriStripSetShapeNodeElement) {
		BaseShapeLODDataRecord baseShapeLODData = BaseShapeLODDataRecord.fromByteBuffer(buffer, startIndex);
		int baseEndIndex = baseShapeLODData.jtEndIndex();
		// The shape LOD version is I16 for JT 9.x and below, U8 for JT 10.0 and up
		// (FerroJT read_shape_lod_data: read_version() after the LOD base version).
		int versionWidth = ReadNodesFromBufferUtils.versionWidth(buffer);
		int versionByteOffset = baseEndIndex;
		int vertexBindingsOffset = baseEndIndex + versionWidth;
		int topoStartOffset = vertexBindingsOffset + 8;
		
		int versionNumber = ReadNodesFromBufferUtils.readElementVersion(buffer, versionByteOffset);	
		long vertexBindings = ReadFromBufferUtils.readUnsignedLong(buffer, vertexBindingsOffset);
		
		TopoMeshTopologicallyCompressedLODDataRecord topoMeshTopologicallyCompressedLODDataRecord = null;
		TopoMeshCompressedLODDataRecord topoMeshCompressedLODDataRecord = null;
	
		if (shapeIsTriStripSetShapeNodeElement) {
			topoMeshTopologicallyCompressedLODDataRecord = TopoMeshTopologicallyCompressedLODDataRecord.fromByteBuffer(buffer, topoStartOffset);
		} else {
			topoMeshCompressedLODDataRecord = TopoMeshCompressedLODDataRecord.fromByteBuffer(buffer, topoStartOffset);
		}
		
		return new VertexShapeLODDataRecord(baseShapeLODData, versionNumber, vertexBindings, topoMeshCompressedLODDataRecord, topoMeshTopologicallyCompressedLODDataRecord);
	}
	
	@Override
	public int jtEndIndex() {
		if (topoMeshTopologicallyCompressedLODDataRecord != null)
	        return topoMeshTopologicallyCompressedLODDataRecord.jtEndIndex();
	    if (topoMeshCompressedLODDataRecord != null)
	        return topoMeshCompressedLODDataRecord.jtEndIndex();
	    return baseShapeLODData.jtEndIndex() + 1 + 8;
	}
	
}