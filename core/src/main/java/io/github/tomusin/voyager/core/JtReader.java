package io.github.tomusin.voyager.core;

import java.io.RandomAccessFile;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ForkJoinPool;

import org.tinylog.Logger;

import io.github.tomusin.voyager.core.codec.TriStripSetShapeLODElementRecord;
import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.core.model.TreeNode;
import io.github.tomusin.voyager.fileRecords.FileHeaderRecord;
import io.github.tomusin.voyager.fileRecords.SegmentHeaderRecord;
import io.github.tomusin.voyager.fileRecords.TOCRecord;
import io.github.tomusin.voyager.segments.DataSegmentType;
import io.github.tomusin.voyager.segments.LSGDataSegment;
import io.github.tomusin.voyager.segments.MetaDataSegment;
import io.github.tomusin.voyager.segments.PmiDataSegment;
import io.github.tomusin.voyager.segments.ShapeLOD0DataSegment;
import io.github.tomusin.voyager.utils.Parallel;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;

/**
 * JT parse pipeline: reads segments into mutable records and a {@link TreeNode} graph.
 *
 * <p>{@link JtFile} is the entry point applications should use; it drives this parser and folds the
 * result into an immutable {@link JtSnapshot}. The segment-level accessors stay package-internal so
 * the exported {@code core} API remains the snapshot surface.
 */
class JtReader {
	
	FileHeaderRecord fileHeaderRecord;

	/**
	 * A TOC row is the 16 GUID bytes plus the segment offset, length and
	 * attributes. JT 10.x widened the segment offset from 32 to 64 bits, which is
	 * what makes a row 28 bytes below 10.x and 32 bytes from 10.x on. Reading a
	 * 9.5 file with a 32-byte stride shifts every row and yields garbage GUIDs,
	 * lengths and type IDs.
	 */
	private static final int TOC_ENTRY_SIZE_BEFORE_10 = 16 + 4 + 4 + 4;
	private static final int TOC_ENTRY_SIZE_10_AND_UP = 16 + 8 + 4 + 4;

	private ByteOrder fileByteOrder;

	/** The LSG segment containing the scene graph tree */
	private LSGDataSegment lsgSegment;
	/** All parsed ShapeLOD0 segments */
	private final List<ShapeLOD0DataSegment> shapeLOD0Segments = new ArrayList<>();
	/** Every table-of-contents row, in file order. */
	private final List<TOCRecord> tocRecords = new ArrayList<>();
	/** Segment header of every segment named in the table of contents, keyed by GUID. */
	private final Map<String, SegmentHeaderRecord> segmentHeaders = new ConcurrentHashMap<>();
	/** Every Meta Data segment parsed, so the Core snapshot can expose its elements. */
	private final List<MetaDataSegment> metaDataSegments = new ArrayList<>();
	/** Every PMI Data segment parsed, so the Core snapshot can address its annotations. */
	private final List<PmiDataSegment> pmiDataSegments = new ArrayList<>();
	/** Shape segment GUID to the object ID of the node its geometry was attached to. */
	private final Map<String, Integer> segmentToObjectId = new ConcurrentHashMap<>();
	/** Worker count for segment parsing; 0 means "half the available processors". */
	private int parallelism;
	/** Pool shared by every parse phase of every file, or null to size one per phase. */
	private ForkJoinPool pool;

	/**
	 * Sets how many segments may be parsed at once. 0 (the default) means half the available
	 * processors, 1 keeps the read strictly sequential.
	 */
	public void setParallelism(int workers) {
		this.parallelism = Math.max(0, workers);
	}

	/**
	 * Sets the pool every parse phase runs on. Supplying one is how a caller reading several files
	 * keeps the OS thread count at the pool size instead of multiplying it by the file count.
	 */
	public void setPool(ForkJoinPool sharedPool) {
		this.pool = sharedPool;
	}

	/** Table-of-contents rows in file order, available after {@link #startReading(Path)}. */
	public List<TOCRecord> getTOCRecords() {
		return tocRecords;
	}

	/** The parsed file header, available after {@link #startReading(Path)}. */
	public FileHeaderRecord getFileHeaderRecord() {
		return fileHeaderRecord;
	}

	/** Segment header per GUID, available after {@link #startReading(Path)}. */
	public Map<String, SegmentHeaderRecord> getSegmentHeaders() {
		return segmentHeaders;
	}

	/** Parsed Meta Data segments, available after {@link #startReading(Path)}. */
	public List<MetaDataSegment> getMetaDataSegments() {
		return metaDataSegments;
	}

	/** Parsed PMI Data segments, available after {@link #startReading(Path)}. */
	public List<PmiDataSegment> getPmiDataSegments() {
		return pmiDataSegments;
	}

	/**
	 * Maps a Shape/ShapeLOD segment GUID to the object ID of the tree node its geometry ended up
	 * on, which is the reverse of the three-way matching in {@link #linkGeometryToTree()}.
	 */
	public Map<String, Integer> getSegmentToObjectId() {
		return segmentToObjectId;
	}

	/**
	 * Returns the root nodes of the scene graph tree with geometry linked.
	 * Call after {@link #startReading(Path)}.
	 */
	public List<TreeNode> getRootNodes() {
		return lsgSegment != null ? lsgSegment.getRootNodes() : List.of();
	}

	/**
	 * Returns all tree nodes indexed by object ID.
	 */
	public Map<Integer, TreeNode> getTreeNodeMap() {
		return lsgSegment != null ? lsgSegment.getTreeNodeMap() : Map.of();
	}

	/**
	 * Reads a JT file: header, table of contents, segment headers and the logical scene graph.
	 *
	 * @throws JtParseException the file could not be read or parsed
	 */
	public void startReading(Path filename) {
		long startTime = System.nanoTime();
	    try (RandomAccessFile file = new RandomAccessFile(filename.toAbsolutePath().toString(), "r");
	         FileChannel fileChannel = file.getChannel()) {

	        // Reset state from previous file reads
	        lsgSegment = null;
	        shapeLOD0Segments.clear();
	        tocRecords.clear();
	        segmentHeaders.clear();
	        metaDataSegments.clear();
	        pmiDataSegments.clear();
	        segmentToObjectId.clear();
	        
	        // Map the file into memory
	        MappedByteBuffer buffer = fileChannel.map(FileChannel.MapMode.READ_ONLY, 0, fileChannel.size());
	        setFileHeaderRecordFromFile(buffer);
	        
	        int[] tocStartIndices = generateTOCOffsets(fileHeaderRecord.tocOffset(), fileHeaderRecord.tocEntryCount(), fileHeaderRecord.version10OrUp());
	        Map<String, TOCRecord> tocMap = new ConcurrentHashMap<>();
	        // Rows are read in parallel but must be reported in file order, so each one lands in its own slot.
	        TOCRecord[] tocRows = new TOCRecord[tocStartIndices.length];
	        Parallel.forEach(pool, parallelism, tocStartIndices.length,
	                row -> readTOCEntry(buffer, tocStartIndices[row], tocMap, tocRows, row, fileHeaderRecord.version10OrUp()));
	        tocRecords.addAll(Arrays.stream(tocRows).filter(Objects::nonNull).toList());

	        int[] segmentOffsets = tocMap.entrySet()
                    .stream()
                    .mapToLong(entry -> entry.getValue().segmentOffset())
                    .mapToInt(value -> {
                        if (value > Integer.MAX_VALUE || value < Integer.MIN_VALUE) {
                            throw new IllegalArgumentException("Value out of range for int: " + value);
                        }
                        return (int) value;
                    })
                    .toArray();
	        
	        Map<String, SegmentHeaderRecord> segmentHeaderMap = new ConcurrentHashMap<>();
	        Logger.info("----------------------------------------------------------");

	        // Segment headers and their payloads are independent per segment, and parsing a payload
	        // is the bulk of the read, so this is the phase worth spreading over threads. Each row
	        // lands in its own slot, so the segments end up in exactly the order the offsets were
	        // walked, whatever that order is, which is what keeps linkGeometryToTree() unchanged.
	        SegmentParse[] parsed = new SegmentParse[segmentOffsets.length];
	        Parallel.forEach(pool, parallelism, segmentOffsets.length,
	                row -> parsed[row] = readSegmentHeaderEntry(buffer, segmentOffsets[row], segmentHeaderMap));
	        segmentHeaders.putAll(segmentHeaderMap);

	        for (SegmentParse segment : parsed) {
	            if (segment == null) {
	                continue;
	            }
	            if (segment.lsg() != null) {
	                lsgSegment = segment.lsg();
	            } else if (segment.meta() != null) {
	                metaDataSegments.add(segment.meta());
	            } else if (segment.pmi() != null) {
	                pmiDataSegments.add(segment.pmi());
	            } else if (segment.shape() != null) {
	                shapeLOD0Segments.add(segment.shape());
	            }
	        }

	        // Link ShapeLOD0 geometry to tree nodes
	        linkGeometryToTree();

	    } catch (Exception e) {
	        throw new JtParseException("Failed to read " + filename, -1, null, e);
	    } finally {
	        long endTime = System.nanoTime();
	        Logger.info("Total time: {} ms", (endTime - startTime) / 1_000_000);
	    }
	}
	
	/**
	 * Links geometry from ShapeLOD0 segments to the corresponding tree nodes.
	 * ShapeLOD0 elements are matched to tree nodes by object ID — if a tree node
	 * has a child reference to an object ID that exists in a ShapeLOD0 segment,
	 * the geometry is attached to that tree node.
	 */
	private void linkGeometryToTree() {
		if (lsgSegment == null || shapeLOD0Segments.isEmpty()) return;

		Map<Integer, TreeNode> treeNodeMap = lsgSegment.getTreeNodeMap();

		for (ShapeLOD0DataSegment shapeSeg : shapeLOD0Segments) {
			String segmentGuid = shapeSeg.getSegmentHeaderRecord().guid();
			for (Map.Entry<Integer, BufferDeserializable> entry : shapeSeg.getElementsByObjectID().entrySet()) {
				int objectID = entry.getKey();
				BufferDeserializable obj = entry.getValue();

				if (obj instanceof TriStripSetShapeLODElementRecord lodElement) {
					TreeNode lateLoadedNode = findLateLoadedShapeNode(treeNodeMap, segmentGuid);
					if (lateLoadedNode != null) {
						lateLoadedNode.setLodGeometry(lodElement);
						segmentToObjectId.put(segmentGuid, lateLoadedNode.objectID);
						Logger.debug("Linked geometry to tree node {} ({}) via ShapeLOD segment {}",
								lateLoadedNode.objectID, lateLoadedNode.nodeType, segmentGuid);
						continue;
					}

					// Check if this object ID is already a tree node (direct match)
					TreeNode node = treeNodeMap.get(objectID);
					if (node != null) {
						node.setLodGeometry(lodElement);
						segmentToObjectId.put(segmentGuid, node.objectID);
						Logger.debug("Linked geometry to tree node {} ({})", objectID, node.nodeType);
						continue;
					}

					// Otherwise, find tree nodes that reference this ID as a child
					for (TreeNode treeNode : treeNodeMap.values()) {
						BufferDeserializable element = treeNode.getElement();
						if (element == null) continue;

						Set<Integer> childIDs = getChildObjectIDs(element);
						if (childIDs.contains(objectID)) {
							treeNode.setLodGeometry(lodElement);
							segmentToObjectId.put(segmentGuid, treeNode.objectID);
							Logger.debug("Linked geometry to parent tree node {} ({}) via child ref {}",
									treeNode.objectID, treeNode.nodeType, objectID);
							break;
						}
					}
				}
			}
		}

		// Log summary
		long geometryCount = treeNodeMap.values().stream().filter(TreeNode::hasGeometry).count();
		Logger.info("Linked {} geometry elements to tree nodes", geometryCount);
	}

	private TreeNode findLateLoadedShapeNode(Map<Integer, TreeNode> treeNodeMap, String segmentGuid) {
		return treeNodeMap.values().stream()
				.filter(node -> "TRI_STRIP_SET_SHAPE_NODE_ELEMENT".equals(node.nodeType))
				.filter(node -> node.lateLoadGuids.stream().anyMatch(segmentGuid::equalsIgnoreCase))
				.findFirst()
				.orElse(null);
	}

	/**
	 * Extract child object IDs from an element, matching the logic in LSGDataSegment.connectTreeHierarchy.
	 */
	private Set<Integer> getChildObjectIDs(BufferDeserializable obj) {
		return switch (obj) {
			case io.github.tomusin.voyager.core.codec.GroupNodeElementRecord g -> g.grouNodeDataRecord().childNodeObjectIDSet();
			case io.github.tomusin.voyager.core.codec.MetaDataNodeElementRecord m -> m.metaDataNodeDataRecord().groupNodeDataRecord().childNodeObjectIDSet();
			case io.github.tomusin.voyager.core.codec.PartitionNodeElementRecord p -> p.groupNodeDataRecord().childNodeObjectIDSet();
			case io.github.tomusin.voyager.core.codec.PartNodeElementRecord p -> p.metaDataNodeDataRecord().groupNodeDataRecord().childNodeObjectIDSet();
			case io.github.tomusin.voyager.core.codec.RangeLODNodeElementRecord r -> r.lodNodeDataRecord().groupNodeDataRecord().childNodeObjectIDSet();
			default -> Set.of();
		};
	}
	
	private void readTOCEntry(MappedByteBuffer buffer, int startIndex, Map<String, TOCRecord> tocMap,
			TOCRecord[] rows, int row, boolean version10OrUp) {
		String segmentGUID = getGUID(buffer, startIndex);
		long segmentOffset;
		long segmentLength;
		int attributesOffset;

		if (version10OrUp) {
			segmentOffset = ReadFromBufferUtils.readUnsignedLong(buffer, startIndex + 16);
			segmentLength = ReadFromBufferUtils.readUnsignedInt(buffer, startIndex + 16 + 8);
			attributesOffset = startIndex + 16 + 8 + 4;
		} else {
			// Below JT 10.x the segment offset is a signed 32 bit value.
			segmentOffset = Integer.toUnsignedLong(buffer.getInt(startIndex + 16));
			segmentLength = ReadFromBufferUtils.readUnsignedInt(buffer, startIndex + 16 + 4);
			attributesOffset = startIndex + 16 + 4 + 4;
		}
		long segmentAttributes = ReadFromBufferUtils.readUnsignedInt(buffer, attributesOffset);
		TOCRecord tocRecord = new TOCRecord(segmentGUID, segmentOffset, segmentLength, segmentAttributes);
		tocMap.put(segmentGUID, tocRecord);
		rows[row] = tocRecord;
		DataSegmentType segmentType = DataSegmentType.getByTypeId((int) tocRecord.getSegmentType());
		if (segmentType == DataSegmentType.UNKNOWN) {
			Logger.warn("TOC entry {} declares the unknown segment type {} at offset {}", segmentGUID,
					tocRecord.getSegmentType(), segmentOffset);
		}
		Logger.info("Created TOCRecord: {} -> {}", tocRecord, segmentType.getContents());
	}
	
	/** The kinds of segment the reader parses, filled in by {@link #readSegmentHeaderEntry}. */
	private record SegmentParse(LSGDataSegment lsg, MetaDataSegment meta, ShapeLOD0DataSegment shape, PmiDataSegment pmi) {
	}

	/**
	 * Reads one segment header and parses its payload. Thread-safe: the buffer is duplicated for
	 * this segment alone, so nothing but {@code segmentHeaderMap} is shared, and the caller keeps
	 * the results in offset order.
	 */
	private SegmentParse readSegmentHeaderEntry(MappedByteBuffer buffer, int startIndex, Map<String, SegmentHeaderRecord> segmentHeaderMap) {
		String segmentGUID = ReadFromBufferUtils.getGUID(buffer, startIndex);
		int segmentType = buffer.getInt(startIndex + 16);
		int segmentLength = buffer.getInt(startIndex + 16 + 4);
		SegmentHeaderRecord header = new SegmentHeaderRecord(segmentGUID, segmentType, segmentLength);
		segmentHeaderMap.put(segmentGUID, header);

		DataSegmentType type = DataSegmentType.getByTypeId(segmentType);
		int majorVersion = fileHeaderRecord.majorVersion();
		if (type == DataSegmentType.LOGICAL_SCENE_GRAPH) {
			return new SegmentParse(new LSGDataSegment(header, buffer.duplicate(), startIndex, fileByteOrder, majorVersion, pool), null, null, null);
		} else if (type == DataSegmentType.META_DATA) {
			return new SegmentParse(null, new MetaDataSegment(header, buffer.duplicate(), startIndex, fileByteOrder, majorVersion), null, null);
		} else if (type == DataSegmentType.PMI_DATA) {
			return new SegmentParse(null, null, null, new PmiDataSegment(header, buffer.duplicate(), startIndex, fileByteOrder, majorVersion));
		} else if (isShapeSegment(type)) {
			// Every shape segment (Shape, Shape LOD0..LOD9) holds one tessellation element.
			return new SegmentParse(null, null, new ShapeLOD0DataSegment(header, buffer.duplicate(), startIndex, fileByteOrder, majorVersion), null);
		}
		return null;
	}

	/**
	 * True for the segment types whose payload is a shape element: Shape and Shape LOD0..LOD9.
	 */
	private static boolean isShapeSegment(DataSegmentType type) {
		return switch (type) {
			case SHAPE, SHAPE_LOD0, SHAPE_LOD1, SHAPE_LOD2, SHAPE_LOD3, SHAPE_LOD4,
					SHAPE_LOD5, SHAPE_LOD6, SHAPE_LOD7, SHAPE_LOD8, SHAPE_LOD9 -> true;
			default -> false;
		};
	}
	
	private void setFileHeaderRecordFromFile(MappedByteBuffer buffer) {
		String version = getVersionAndCheckForCorruption(buffer);
		fileByteOrder = buffer.get(80) == 0 ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN;
		boolean fileByteOrderIsSystemByteOrder = fileByteOrder.equals(ByteOrder.nativeOrder());
		Logger.info(version);
		Logger.info("File Byte order is {}. Byte order matches Systems ByteOrder: {}", fileByteOrder, fileByteOrderIsSystemByteOrder);
		buffer.order(fileByteOrder);

		int reservedField = buffer.getInt(81);

		boolean version10OrUp = isVersion10OrUp(version);

		int tocOffset = getTOCOffset(buffer, version10OrUp);

		// The LSG segment GUID directly follows the TOC offset, so it moves by four
		// bytes once the offset is widened to 64 bits in JT 10.x.
		int guidOffset = version10OrUp ? 93 : 89;
		String guid = getGUID(buffer, guidOffset);

		if (tocOffset < 0 || tocOffset > buffer.capacity() - Integer.BYTES) {
		    throw new IllegalArgumentException("TOC offset is out of range of the file: " + tocOffset
					+ " fileLength: " + buffer.capacity());
		}

		int tocEntryCount = buffer.getInt(tocOffset);
		int tocEntrySize = version10OrUp ? TOC_ENTRY_SIZE_10_AND_UP : TOC_ENTRY_SIZE_BEFORE_10;
		long tocEndOffset = (long) tocOffset + Integer.BYTES + (long) Math.max(tocEntryCount, 0) * tocEntrySize;
		if (tocEntryCount < 0 || tocEndOffset > buffer.capacity()) {
			throw new IllegalArgumentException("TOC table is out of range: offset=" + tocOffset
					+ " entries=" + tocEntryCount + " fileLength=" + buffer.capacity());
		}

		// Create the FileHeader record
		fileHeaderRecord = new FileHeaderRecord(
		    version,
		    fileByteOrder,
		    fileByteOrderIsSystemByteOrder,
		    reservedField,
		    version10OrUp,
		    tocOffset,
		    guid,
		    tocEntryCount
		);

		// Print the file header data
		Logger.info("FileHeaderRecord is: {}", fileHeaderRecord);
	}

	private int getTOCOffset(MappedByteBuffer buffer, boolean version10OrUp) {
		int tocOffset;
		if (!version10OrUp) {
			// I32 is used in versions before 10
			tocOffset = buffer.getInt(85);
		} else {
			long tocOffsetLong = ReadFromBufferUtils.readUnsignedLong(buffer, 85);
			if (tocOffsetLong > Integer.MAX_VALUE) {
				throw new IllegalArgumentException(String.format("\"TOC Offset is out of range of of an int: %s/%s", tocOffsetLong, Integer.MAX_VALUE));
			}
			tocOffset = (int) tocOffsetLong;
		}
		return tocOffset;
	}
	
	public static int[] generateTOCOffsets(int tocOffset, int numEntries, boolean version10OrUp) {
        // Starting point
        int startPoint = tocOffset + 4;

        // Size of each TOC entry: JT 10.x stores a 64 bit segment offset, older versions 32 bits
        int tocEntrySize = version10OrUp ? TOC_ENTRY_SIZE_10_AND_UP : TOC_ENTRY_SIZE_BEFORE_10;

        // Create the array
        int[] tocOffsets = new int[numEntries];
        for (int i = 0; i < numEntries; i++) {
            tocOffsets[i] = startPoint + i * tocEntrySize;
        }

        return tocOffsets;
    }

	public static int[] generateTOCOffsets(int tocOffset, int numEntries) {
		return generateTOCOffsets(tocOffset, numEntries, true);
	}

	private boolean isVersion10OrUp(String version) {
		try {
		    String[] versionParts = version.split(" ");
		    if (versionParts.length > 1) {
		        float versionNumber = Float.parseFloat(versionParts[1]);
		        if (versionNumber >= 10) {
		            Logger.info("Version greater than or equal to 10. Using U64 for TOC Offset");
		            Logger.info("Please keep in mind that we currently only support files up to {} MiBytes ({} Megabytes)", Integer.MAX_VALUE / (1024 * 1024), Integer.MAX_VALUE / 1_000_000);
		            return true;
		        } else {
		            Logger.info("Version smaller than 10. Using I32 for TOC Offset");
		            return false;
		        }
		    } else {
		        Logger.warn("Version string does not contain a valid version number.");
		    }
		} catch (NumberFormatException e) {
		    Logger.error("Failed to parse version number from string: {}", version, e);
		}
		return false;
	}

	private String getGUID(MappedByteBuffer buffer, int guidStartIndex) {
		// Extract the GUID components
		int part1 = buffer.getInt(guidStartIndex);
		short part2 = buffer.getShort(guidStartIndex + 4);
		short part3 = buffer.getShort(guidStartIndex + 6);
		byte[] part4 = new byte[8];
		for (int index = 0; index < part4.length; index++) {
			part4[index] = buffer.get(guidStartIndex + 8 + index);
		}

		// Format the GUID as a string
		return String.format("{%08X-%04X-%04X-%02X-%02X-%02X-%02X-%02X-%02X-%02X-%02X}", part1, part2, part3,
				part4[0], part4[1], part4[2], part4[3], part4[4], part4[5], part4[6], part4[7]);
	}

	private static String getVersionAndCheckForCorruption(MappedByteBuffer buffer) {
		StringBuilder stringBuilder = new StringBuilder();
		boolean corrupted = false;

		// Expected characters for the last 5 positions
		char[] expectedChars = { ' ', '\n', '\r', '\n', ' ' };

		for (int i = 0; i < Math.min(buffer.limit(), 80); i++) {
			char currentChar = (char) buffer.get(i);
			stringBuilder.append(currentChar);

			// Check the expected characters at specific indices
			if (i >= 75 && i <= 79) {
				corrupted = corrupted || currentChar != expectedChars[i - 75];
			}
		}
		if (corrupted) {
			Logger.warn("Final version characters deviate from definition. JTFile might be corrupted.");
		} else {
			Logger.info("Final version characters check out. JTFile is probably not corrupted");
		}
		return stringBuilder.toString();
	}
}