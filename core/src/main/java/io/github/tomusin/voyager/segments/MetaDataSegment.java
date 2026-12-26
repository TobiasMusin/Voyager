package io.github.tomusin.voyager.segments;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

import org.tinylog.Logger;

import io.github.tomusin.voyager.core.model.NodeElementType;
import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.datastructures.LogicalElementHeaderRecord;
import io.github.tomusin.voyager.fileRecords.SegmentHeaderRecord;
import io.github.tomusin.voyager.metaDataElements.PropertyProxyMetaDataElementRecord;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;
import io.github.tomusin.voyager.utils.ReadNodesFromBufferUtils;
import io.github.tomusin.voyager.utils.SegmentCompression;

/**
 * A Meta Data segment: a compressed payload holding a flat list of logical elements
 * (typically {@code PropertyProxyMetaDataElement} key/value pairs).
 *
 * <p>Elements are kept in segment order. They must not be keyed by {@code objectID}: that
 * field is zero for every element in a Meta Data segment, so a map keyed by it would
 * collapse the whole segment to a single entry.
 *
 * <p>Decoding is best effort. A malformed or unregistered element is recorded in
 * {@link #getFailures()} and the walk continues with the next element, so one bad record
 * cannot discard the metadata of an otherwise readable file.
 */
public class MetaDataSegment extends DataSegment {

    /** The end-of-elements signifier GUID that terminates the element list. */
    private static final String END_OF_ELEMENTS = "{FFFFFFFF-FFFF-FFFF-FF-FF-FF-FF-FF-FF-FF-FF}";

    private final List<BufferDeserializable> elements = new ArrayList<>();
    private final List<String> failures = new ArrayList<>();

    public MetaDataSegment(SegmentHeaderRecord segmentHeaderRecord, ByteBuffer buffer, int segmentStartIndex,
            ByteOrder fileByteOrder, int majorVersion) {
        super(segmentHeaderRecord);

        // The envelope is read straight out of the mapped file, so the view handed to us has to be
        // in the file's byte order before anything is read from it.
        buffer.order(fileByteOrder);
        byte[] payload = SegmentCompression.readSegmentPayload(buffer, segmentStartIndex,
                segmentHeaderRecord.segmentLength(), DataSegmentType.META_DATA.getTypeId());
        if (payload == null) {
            failures.add("Unable to decompress meta data segment");
            return;
        }

        BitByteBuffer decompressed = new BitByteBuffer(ByteBuffer.wrap(payload).order(fileByteOrder));
        decompressed.setMajorVersion(majorVersion);

        // Pass 1: collect the element headers in walk order.
        List<LogicalElementHeaderRecord> headers = new ArrayList<>();
        int startIndex = 0;
        while (startIndex + 25 <= decompressed.capacity()) {
            LogicalElementHeaderRecord header = ReadNodesFromBufferUtils.readLogicalElementHeader(decompressed,
                    startIndex);
            if (END_OF_ELEMENTS.equalsIgnoreCase(header.objectTypeID())) {
                break;
            }
            if (header.elementLength() <= 0 || startIndex + header.elementLength() + 4 > decompressed.capacity()) {
                failures.add("Malformed element header at offset " + startIndex + " (length "
                        + header.elementLength() + ", capacity " + decompressed.capacity() + ")");
                break;
            }
            headers.add(header);
            startIndex += header.elementLength() + 4;
        }

        // Pass 2: deserialize each known element; never let one failure abort the segment.
        for (LogicalElementHeaderRecord header : headers) {
            String guid = header.objectTypeID();
            if (!ReadFromBufferUtils.formatGUIDs().contains(guid.toLowerCase())) {
                failures.add("No deserializer registered for " + guid);
                continue;
            }
            NodeElementType.fromGuid(guid).ifPresentOrElse(elementType -> {
                try {
                    if (elementType == NodeElementType.PROPERTY_PROXY_META_DATA_ELEMENT) {
                        int end = header.jtEndIndex() + header.elementLength() - 21; // GUID, base type, object ID
                        elements.addAll(PropertyProxyMetaDataElementRecord.readProperties(
                                decompressed, header.jtEndIndex(), end));
                    } else {
                        elements.add(elementType.deserialize(decompressed, header.jtEndIndex()));
                    }
                } catch (RuntimeException e) {
                    String message = "Failed to deserialize " + guid + " at offset " + header.jtEndIndex() + ": " + e;
                    failures.add(message);
                    Logger.warn(message);
                }
            }, () -> failures.add("No deserializer registered for " + guid));
        }
    }

    public List<BufferDeserializable> getElements() {
        return elements;
    }

    /** Human readable reasons for elements that could not be decoded, in segment order. */
    public List<String> getFailures() {
        return failures;
    }
}
