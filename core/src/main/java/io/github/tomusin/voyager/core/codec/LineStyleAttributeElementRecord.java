package io.github.tomusin.voyager.core.codec;

import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadNodesFromBufferUtils;

/** JT 10.6 section 5.4.5 Line Style Attribute Element. */
public record LineStyleAttributeElementRecord(
        BaseAttributeDataRecord baseAttributeDataRecord,
        int versionNumber,
        int dataFlags,
        float lineWidth,
        BaseAttributeDataFieldsV2Record baseAttributeDataFieldsV2Record,
        int jtEndIndex) implements BufferDeserializable {

    public static LineStyleAttributeElementRecord fromByteBuffer(BitByteBuffer buffer, int startIndex) {
        BaseAttributeDataRecord baseAttribute = BaseAttributeDataRecord.fromByteBuffer(buffer, startIndex);
        int dataStart = baseAttribute.jtEndIndex();
        int version = ReadNodesFromBufferUtils.readElementVersion(buffer, dataStart);
        int flags = buffer.getUnsignedByte(dataStart + ReadNodesFromBufferUtils.versionWidth(buffer));
        float width = buffer.getFloat(dataStart + ReadNodesFromBufferUtils.versionWidth(buffer) + 1);
        int endIndex = dataStart + ReadNodesFromBufferUtils.versionWidth(buffer) + 5;
        BaseAttributeDataFieldsV2Record v2Fields = null;
        if (baseAttribute.versionNumber() >= 2) {
            v2Fields = BaseAttributeDataFieldsV2Record.fromByteBuffer(buffer, endIndex);
            endIndex = v2Fields.jtEndIndex();
        }
        return new LineStyleAttributeElementRecord(baseAttribute, version, flags, width, v2Fields, endIndex);
    }
}