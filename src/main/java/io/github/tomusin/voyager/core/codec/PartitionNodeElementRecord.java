package io.github.tomusin.voyager.core.codec;


import io.github.tomusin.voyager.core.codec.BaseNodeDataRecord;
import io.github.tomusin.voyager.core.codec.GroupNodeDataRecord;
import io.github.tomusin.voyager.datastructures.BBoxF32;
import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;
import io.github.tomusin.voyager.utils.ReadNodesFromBufferUtils;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils.MbStringResult;

public record PartitionNodeElementRecord(
	    BaseNodeDataRecord baseNodeDataRecord,
	    GroupNodeDataRecord groupNodeDataRecord,
	    int partitionFlags,
	    String fileName,
	    BBoxF32 untransformedBBox,
	    float area,
	    int minVertexCount,
	    int maxVertexCount,
	    int minNodeCount,
	    int maxNodeCount,
	    int minPolygonCount,
	    int maxPolygonCount,
	    int jtEndIndex
	) implements BufferDeserializable {
	
    public static PartitionNodeElementRecord fromByteBuffer(BitByteBuffer buffer, int startIndex) {
        // all the logic you already have
        BaseNodeDataRecord baseNodeDataRecord = ReadNodesFromBufferUtils.readBaseNodeData(startIndex, buffer);
        int groupNodeStart = baseNodeDataRecord.jtEndIndex();
        GroupNodeDataRecord groupNodeDataRecord = ReadNodesFromBufferUtils.readGroupNodeData(groupNodeStart, buffer, baseNodeDataRecord);
        int partitionFlagsStart = groupNodeDataRecord.jtEndIndex();
        // JT 10.x stores a version number before the flags; JT 9.x and below do not
        // (FerroJT Partition::read: "if major >= 10 { read_version }").
        if (buffer.getMajorVersion() >= 10) {
            partitionFlagsStart += ReadNodesFromBufferUtils.versionWidth(buffer);
        }
        // The partition flags are an I32, not a single byte (FerroJT: read_i32).
        int partitionFlags = buffer.getInt(partitionFlagsStart);
        int mbStringStart = partitionFlagsStart + 4;
        MbStringResult mbStringResult = ReadFromBufferUtils.readMbString(buffer, mbStringStart);
        String fileName = mbStringResult.value();
        int afterString = mbStringResult.nextIndex();
        // The main (always-present) bounds box follows the file name.
        BBoxF32 untransformedBBox = ReadFromBufferUtils.readBBoxF32(buffer, afterString);
        int areaIndex = afterString + 6 * 4;
        float area = ReadFromBufferUtils.readF32(buffer, areaIndex);
        int countsStart = areaIndex + 4;
        int minVertexCount = buffer.getInt(countsStart);
        int maxVertexCount = buffer.getInt(countsStart + 4);
        int minNodeCount = buffer.getInt(countsStart + 8);
        int maxNodeCount = buffer.getInt(countsStart + 12);
        int minPolygonCount = buffer.getInt(countsStart + 16);
        int maxPolygonCount = buffer.getInt(countsStart + 20);
        int jtEndIndex = countsStart + 24;
        // JT 9.x and below store an extra untransformed box when flag bit 0 is set
        // (FerroJT: has_untransformed && major < 10). JT 10.x sets the flag but omits it.
        boolean hasUntransformed = (partitionFlags & 1) != 0;
        if (hasUntransformed && buffer.getMajorVersion() < 10) {
            jtEndIndex += 6 * 4;
        }

        return new PartitionNodeElementRecord(
            baseNodeDataRecord, groupNodeDataRecord, partitionFlags, fileName,
            untransformedBBox, area,
            minVertexCount, maxVertexCount,
            minNodeCount, maxNodeCount,
            minPolygonCount, maxPolygonCount,
            jtEndIndex
        );
    }
}

