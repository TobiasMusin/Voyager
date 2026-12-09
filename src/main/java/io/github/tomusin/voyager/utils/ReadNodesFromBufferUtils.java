package io.github.tomusin.voyager.utils;

import java.nio.ByteBuffer;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;

import org.tinylog.Logger;

import io.github.tomusin.voyager.core.codec.BaseNodeDataRecord;
import io.github.tomusin.voyager.core.codec.BaseShapeDataRecord;
import io.github.tomusin.voyager.core.codec.GroupNodeDataRecord;
import io.github.tomusin.voyager.core.codec.PartitionNodeElementRecord;
import io.github.tomusin.voyager.core.codec.BasePropertyAtomDataRecord;
import io.github.tomusin.voyager.datastructures.BBoxF32;
import io.github.tomusin.voyager.datastructures.LogicalElementHeaderRecord;
import io.github.tomusin.voyager.datastructures.NodeCountRangeRecord;
import io.github.tomusin.voyager.datastructures.PolygonCountRangeRecord;
import io.github.tomusin.voyager.datastructures.VertexCountRangeRecord;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils.MbStringResult;

public class ReadNodesFromBufferUtils {

	/**
	 * Width in bytes of an element version number for the JT file this buffer belongs to.
	 * JT 9.x and below store element version numbers as I16 (2 bytes); JT 10.0 and up store
	 * them as U8 (1 byte). Mirrors FerroJT's {@code read_version}.
	 */
	public static int versionWidth(BitByteBuffer buffer) {
		return buffer.getMajorVersion() >= 10 ? 1 : 2;
	}

	/**
	 * Read an element version number at {@code startIndex}, honouring the file's major version.
	 * For JT 9.x and below the value is an I16; for JT 10.0 and up it is a U8.
	 */
	public static int readElementVersion(BitByteBuffer buffer, int startIndex) {
		if (buffer.getMajorVersion() >= 10) {
			return ReadFromBufferUtils.readUnsignedByte(buffer, startIndex);
		}
		return buffer.getShort(startIndex) & 0xFFFF;
	}

	public static PartitionNodeElementRecord readPartitionNode(BitByteBuffer buffer, int startIndex) {
	    // Read base node data
	    BaseNodeDataRecord baseNodeDataRecord = readBaseNodeData(startIndex, buffer);

	    // Read group node data
	    int groupNodeStart = baseNodeDataRecord.jtEndIndex();
	    GroupNodeDataRecord groupNodeDataRecord = readGroupNodeData(groupNodeStart, buffer, baseNodeDataRecord);

	    // Read partition flags
	    int partitionFlagsStart = groupNodeDataRecord.jtEndIndex();
	    int partitionFlags = buffer.getInt(partitionFlagsStart);

	    // Read MbString (file name)
	    int mbStringStart = partitionFlagsStart + 1;
	    MbStringResult mbStringResult = ReadFromBufferUtils.readMbString(buffer, mbStringStart);
	    String fileName = mbStringResult.value();
	    int afterString = mbStringResult.nextIndex();

	    // Read BBoxF32
	    BBoxF32 untransformedBBox = ReadFromBufferUtils.readBBoxF32(buffer, afterString);

	    // Read area
	    int areaIndex = afterString + 6 * 4;
	    float area = ReadFromBufferUtils.readF32(buffer, areaIndex);

	    // Read vertex, node, and polygon counts
	    int countsStart = areaIndex + 4;
	    int minVertexCount = buffer.getInt(countsStart);
	    int maxVertexCount = buffer.getInt(countsStart + 4);
	    int minNodeCount = buffer.getInt(countsStart + 8);
	    int maxNodeCount = buffer.getInt(countsStart + 12);
	    int minPolygonCount = buffer.getInt(countsStart + 16);
	    int maxPolygonCount = buffer.getInt(countsStart + 20);

	    // Final offset after all fields
	    int jtEndIndex = countsStart + 24;

	    return new PartitionNodeElementRecord(
	        baseNodeDataRecord,
	        groupNodeDataRecord,
	        partitionFlags,
	        fileName,
	        untransformedBBox,
	        area,
	        minVertexCount,
	        maxVertexCount,
	        minNodeCount,
	        maxNodeCount,
	        minPolygonCount,
	        maxPolygonCount,
	        jtEndIndex
	    );
	}
	
	public static BaseShapeDataRecord readBaseShapeDataFromOlderVersionsOrShittyWriters(int startIndex, BitByteBuffer buffer) {
		BaseNodeDataRecord baseNodeDataRecord = readBaseNodeData(startIndex, buffer);
//		int versionNumber = buffer.getShort(baseNodeDataRecord.jtEndIndex());
		int versionNumber = ReadFromBufferUtils.readUnsignedByte(buffer,  baseNodeDataRecord.jtEndIndex());
		BBoxF32 bboxF32 = ReadFromBufferUtils.readBBoxF32(buffer, baseNodeDataRecord.jtEndIndex() + 2);
		float area = buffer.getFloat(baseNodeDataRecord.jtEndIndex() + 1 + 6 * 8);
		VertexCountRangeRecord vertexCountRangeRecord = VertexCountRangeRecord.fromByteBuffer(buffer, baseNodeDataRecord.jtEndIndex() + 1 + 6 * 8 + 4);
		NodeCountRangeRecord nodeCountRangeRecord = NodeCountRangeRecord.fromByteBuffer(buffer, vertexCountRangeRecord.jtEndIndex());
		PolygonCountRangeRecord polygonCountRangeRecord = PolygonCountRangeRecord.fromByteBuffer(buffer, nodeCountRangeRecord.jtEndIndex());
		long size = buffer.getInt(polygonCountRangeRecord.jtEndIndex());
		float compressionLevel = buffer.getFloat(polygonCountRangeRecord.jtEndIndex() + 4);
		return new BaseShapeDataRecord(baseNodeDataRecord, versionNumber, bboxF32, area, vertexCountRangeRecord, nodeCountRangeRecord, polygonCountRangeRecord, size, compressionLevel, polygonCountRangeRecord.jtEndIndex() + 8);
	}
	
	public static BaseShapeDataRecord readBaseShapeData(int startIndex, BitByteBuffer buffer) {
		BaseNodeDataRecord baseNodeDataRecord = readBaseNodeData(startIndex , buffer);
		int versionWidth = versionWidth(buffer);
		int versionNumber = readElementVersion(buffer, baseNodeDataRecord.jtEndIndex());
		BBoxF32 bboxF32 = ReadFromBufferUtils.readBBoxF32(buffer, baseNodeDataRecord.jtEndIndex() + versionWidth);
		float area = buffer.getFloat(baseNodeDataRecord.jtEndIndex() + versionWidth + 6 * 4);
		VertexCountRangeRecord vertexCountRangeRecord = VertexCountRangeRecord.fromByteBuffer(buffer, baseNodeDataRecord.jtEndIndex() + versionWidth + 6 * 4 + 4);
		NodeCountRangeRecord nodeCountRangeRecord = NodeCountRangeRecord.fromByteBuffer(buffer, vertexCountRangeRecord.jtEndIndex());
		PolygonCountRangeRecord polygonCountRangeRecord = PolygonCountRangeRecord.fromByteBuffer(buffer, nodeCountRangeRecord.jtEndIndex());
		long size = ReadFromBufferUtils.readUnsignedInt(buffer, polygonCountRangeRecord.jtEndIndex());
		float compressionLevel = buffer.getFloat(polygonCountRangeRecord.jtEndIndex() + 4);
		return new BaseShapeDataRecord(baseNodeDataRecord, versionNumber, bboxF32, area, vertexCountRangeRecord, nodeCountRangeRecord, polygonCountRangeRecord, size, compressionLevel, polygonCountRangeRecord.jtEndIndex() + 8);
	}
	
	public static BaseNodeDataRecord readBaseNodeData(int startIndex, BitByteBuffer buffer) {
		int versionWidth = versionWidth(buffer);
		int versionNumber = readElementVersion(buffer, startIndex);
		long nodeFlags = ReadFromBufferUtils.readUnsignedInt(buffer, startIndex + versionWidth);
		int attributeAmount = buffer.getInt(startIndex + versionWidth + 4);
		Set<Integer> attributeIDSet = new HashSet<>();
		for (int i = 0; i < attributeAmount; i++) {
			attributeIDSet.add(buffer.getInt(startIndex + versionWidth + 8 + i * 4));
		}
		return new BaseNodeDataRecord(versionNumber, nodeFlags, attributeAmount, attributeIDSet, startIndex, startIndex + versionWidth + 4 + 4 + attributeAmount * 4);
	}
	
	public static BasePropertyAtomDataRecord readBasePropertyAtomData(int startIndex, BitByteBuffer buffer) {
		int versionWidth = versionWidth(buffer);
		int versionNumber = readElementVersion(buffer, startIndex);
		long stateFlags = ReadFromBufferUtils.readUnsignedInt(buffer, startIndex + versionWidth);
		return new BasePropertyAtomDataRecord(versionNumber, stateFlags, startIndex + versionWidth + 4);
	}
	
	public static GroupNodeDataRecord readGroupNodeData(int startIndex, BitByteBuffer buffer, BaseNodeDataRecord baseNodeData) {
		int versionWidth = versionWidth(buffer);
		int versionNumber = readElementVersion(buffer, startIndex);
		int childCount = buffer.getInt(startIndex + versionWidth);
		// Guard against corrupt/misread child counts that would read past the buffer end
		if (childCount < 0 || (long) startIndex + versionWidth + 4 + (long) childCount * 4 > buffer.capacity()) {
			throw new IllegalArgumentException("readGroupNodeData: unreasonable childCount=" + childCount
					+ " at startIndex=" + startIndex + " (buffer capacity=" + buffer.capacity() + ")");
		}
		// Preserve file order: a range LOD lists its children finest-first, and the
		// "finest LOD only" export rule depends on walking them in that order.
		// Mirrors FerroJT, which keeps the child list in file order.
		Set<Integer> childIDSet = new LinkedHashSet<>();
		for (int i = 0; i < childCount; i++) {
			childIDSet.add(buffer.getInt(startIndex + versionWidth + 4 + i * 4));
		}
		if (childCount != childIDSet.size()) {
			Logger.warn("Duplicate child IDs detected: declared count={}, unique count={} at startIndex={}", childCount, childIDSet.size(), startIndex);
		}
		GroupNodeDataRecord groupNodeDataRecord = new GroupNodeDataRecord(baseNodeData, versionNumber, childCount, childIDSet, startIndex, (startIndex + versionWidth + 4 + childCount * 4));
		return groupNodeDataRecord;
	}
	
	public static LogicalElementHeaderRecord readLogicalElementHeader(BitByteBuffer buffer, int startIndex) {
	    int elementLength = buffer.getInt(startIndex);
	    String objectTypeID = ReadFromBufferUtils.getGUID(buffer, startIndex + 4);

	    byte objectBaseTypeByte = buffer.get(startIndex + 16 + 4);
	    int objectBaseType = Byte.toUnsignedInt(objectBaseTypeByte);

	    int objectID = buffer.getInt(startIndex + 16 + 4 + 1);

	    return new LogicalElementHeaderRecord(elementLength, objectTypeID, objectBaseType, objectID, startIndex + 16 + 4 + 1 + 4);
	}
	
	public static LogicalElementHeaderRecord readLogicalElementHeader(ByteBuffer buffer, int startIndex) {
	    int elementLength = buffer.getInt(startIndex);
	    String objectTypeID = ReadFromBufferUtils.getGUID(buffer, startIndex + 4);

	    byte objectBaseTypeByte = buffer.get(startIndex + 16 + 4);
	    int objectBaseType = Byte.toUnsignedInt(objectBaseTypeByte);

	    int objectID = buffer.getInt(startIndex + 16 + 4 + 1);

	    return new LogicalElementHeaderRecord(elementLength, objectTypeID, objectBaseType, objectID, startIndex + 16 + 4 + 1 + 4);
	}

}
