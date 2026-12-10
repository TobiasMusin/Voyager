package io.github.tomusin.voyager.core.codec;

import java.util.HashSet;
import java.util.Set;

import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;

public record BaseNodeDataRecord(
	    int versionNumber,
	    long nodeFlags,
	    int attributeCount,
	    Set<Integer> attributeObjectIds,
	    int jtStartIndex,
	    int jtEndIndex
	) implements BufferDeserializable {

    /**
     * Bit 0 of the node flags: the ignore flag. The format describes it as "if set, the node and
     * its children should be ignored", so a set bit hides the whole subtree rather than one node.
     * Every other bit is reserved.
     */
    public static final long IGNORE_FLAG = 0x1L;

    /** True when these flags mark the node (and so its subtree) as ignored. */
    public static boolean isIgnored(long nodeFlags) {
        return (nodeFlags & IGNORE_FLAG) != 0;
    }

    public static BaseNodeDataRecord fromByteBuffer(BitByteBuffer buffer, int startIndex) {
        int attributeAmount = buffer.getInt(startIndex + 1 + 4);
        Set<Integer> attributeIDSet = new HashSet<>();
        for (int i = 0; i < attributeAmount; i++) {
            attributeIDSet.add(buffer.getInt(startIndex + 1 + 4 + 4 + i * 4));
        }
        return new BaseNodeDataRecord(
            ReadFromBufferUtils.readUnsignedByte(buffer, startIndex),
            ReadFromBufferUtils.readUnsignedInt(buffer, startIndex + 1),
            attributeAmount,
            attributeIDSet,
            startIndex,
            startIndex + 1 + 4 + 4 + attributeAmount * 4
        );
    }

    @Override
    public int jtEndIndex() {
        return jtEndIndex;
    }
}

