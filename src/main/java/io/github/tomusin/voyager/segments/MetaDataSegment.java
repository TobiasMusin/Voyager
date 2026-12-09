package io.github.tomusin.voyager.segments;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.tinylog.Logger;

import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.datastructures.LogicalElementHeaderRecord;
import io.github.tomusin.voyager.datastructures.NodeElementType;
import io.github.tomusin.voyager.fileRecords.SegmentHeaderRecord;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;
import io.github.tomusin.voyager.utils.ReadNodesFromBufferUtils;
import io.github.tomusin.voyager.utils.SegmentCompression;

public class MetaDataSegment extends DataSegment {
	ByteOrder fileByteOrder;

	/**
	 * Every logical element deserialized from this segment, in the order the element headers were
	 * walked. Callers need these to expose metadata through the snapshot; previously they were
	 * parsed and thrown away.
	 */
	private final List<BufferDeserializable> elements = new ArrayList<>();

	public List<BufferDeserializable> getElements() {
		return elements;
	}

	public MetaDataSegment(SegmentHeaderRecord segmentHeaderRecord, MappedByteBuffer buffer, int segmentStartIndex, ByteOrder fileByteOrder, int majorVersion) {
		super(segmentHeaderRecord);
		this.fileByteOrder = fileByteOrder;
		buffer.order(fileByteOrder);
		// The compression envelope of a Meta Data segment tells us how its logical elements are stored.
		byte[] decompressedLSGSegment = SegmentCompression.readSegmentPayload(
				buffer, segmentStartIndex, segmentHeaderRecord.segmentLength(),
				DataSegmentType.META_DATA.getTypeId());

		if (decompressedLSGSegment != null) {
			try {
				BitByteBuffer decompressedLSGSegmentBuffer = new BitByteBuffer(ByteBuffer.wrap(decompressedLSGSegment).order(fileByteOrder));
				decompressedLSGSegmentBuffer.setMajorVersion(majorVersion);
				Map<Integer ,LogicalElementHeaderRecord> logicalElementHeaderRecordMap = new HashMap<>();
				Set<String> validGUIDS = ReadFromBufferUtils.formatGUIDs();
				
				int startIndex = 0;
				Set<String> guidsUsed = new HashSet<>();
				while (startIndex < decompressedLSGSegmentBuffer.capacity()) {
					LogicalElementHeaderRecord logicalElementHeaderRecord = ReadNodesFromBufferUtils.readLogicalElementHeader(decompressedLSGSegmentBuffer, startIndex);
					if (!"{FFFFFFFF-FFFF-FFFF-FF-FF-FF-FF-FF-FF-FF-FF}".equals(logicalElementHeaderRecord.objectTypeID())){
						Logger.info("logicalElementHeaderRecord is: {}", logicalElementHeaderRecord);
						logicalElementHeaderRecordMap.put(logicalElementHeaderRecord.objectID(), logicalElementHeaderRecord);
						startIndex += logicalElementHeaderRecord.elementLength() + 4;
						if (validGUIDS.contains(logicalElementHeaderRecord.objectTypeID().toLowerCase())) {
							Logger.info("GUID is correct: {}", logicalElementHeaderRecord.objectTypeID());
							guidsUsed.add(logicalElementHeaderRecord.objectTypeID().toLowerCase());
						} 
					} else if ("{FFFFFFFF-FFFF-FFFF-FF-FF-FF-FF-FF-FF-FF-FF}".equals(logicalElementHeaderRecord.objectTypeID())) {
						Logger.info("Found identifier to signal End-Of-Elements");
						break;
					}
				}
				
				for (LogicalElementHeaderRecord logicalElementHeaderRecord : logicalElementHeaderRecordMap.values()) {
					Logger.info("LogicalElementHeader objectID is: {}", logicalElementHeaderRecord.objectID());
					if (validGUIDS.contains(logicalElementHeaderRecord.objectTypeID().toLowerCase())) {
						NodeElementType.fromGuid(logicalElementHeaderRecord.objectTypeID())
								.ifPresentOrElse(nodeElementType -> {
									BufferDeserializable obj = nodeElementType.deserialize(decompressedLSGSegmentBuffer,
											logicalElementHeaderRecord.jtEndIndex());
									elements.add(obj);
									Logger.info("Deserialized object is: {}", obj);
								}, () -> Logger.warn("Unknown objectTypeID: {}",
										logicalElementHeaderRecord.objectTypeID()));
					} else {
						Logger.info("GUID not found: {}", logicalElementHeaderRecord.objectTypeID());
						Logger.info("Skipping element, next GUID: ");
					}
				}
			} catch (Exception e) {
				Logger.error(e, "MetaDataSegment: Exception during parsing: {}", e.getMessage());
			}
		}
	}
}
