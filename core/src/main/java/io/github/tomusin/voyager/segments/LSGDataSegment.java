package io.github.tomusin.voyager.segments;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ForkJoinPool;

import org.tinylog.Logger;

import io.github.tomusin.voyager.core.codec.BaseNodeDataRecord;
import io.github.tomusin.voyager.core.codec.BaseShapeNodeElement;
import io.github.tomusin.voyager.core.codec.GroupNodeElementRecord;
import io.github.tomusin.voyager.core.codec.GeometricTransformAttributeElementRecord;
import io.github.tomusin.voyager.core.codec.InstanceNodeElementRecord;
import io.github.tomusin.voyager.core.codec.MaterialAttributeElementRecord;
import io.github.tomusin.voyager.core.NodeMaterial;
import io.github.tomusin.voyager.core.NodeShading;
import io.github.tomusin.voyager.core.plmxml.MaterialLibrary;
import io.github.tomusin.voyager.core.codec.MetaDataNodeElementRecord;
import io.github.tomusin.voyager.core.codec.PartNodeElementRecord;
import io.github.tomusin.voyager.core.codec.PartitionNodeElementRecord;
import io.github.tomusin.voyager.core.codec.RangeLODNodeElementRecord;
import io.github.tomusin.voyager.core.codec.TriStripSetShapeNodeElementRecord;
import io.github.tomusin.voyager.core.codec.FloatingPointPropertyAtomElementRecord;
import io.github.tomusin.voyager.core.codec.IntegerPropertyAtomElementRecord;
import io.github.tomusin.voyager.core.codec.LateLoadedPropertyAtomElementRecord;
import io.github.tomusin.voyager.core.codec.StringPropertyAtomElementRecord;
import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.datastructures.ElementPropertyTableRecord;
import io.github.tomusin.voyager.datastructures.LogicalElementHeaderRecord;
import io.github.tomusin.voyager.core.model.NodeElementType;
import io.github.tomusin.voyager.datastructures.PropertyTableRecord;
import io.github.tomusin.voyager.datastructures.RGBARecord;
import io.github.tomusin.voyager.fileRecords.SegmentHeaderRecord;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.Parallel;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;
import io.github.tomusin.voyager.utils.ReadNodesFromBufferUtils;
import io.github.tomusin.voyager.utils.SegmentCompression;

public class LSGDataSegment extends DataSegment{
	
	private static final Set<Integer> EMPTY_INT_SET = Set.of();
	private static final String END_OF_ELEMENTS_SIGNIFIER = "{FFFFFFFF-FFFF-FFFF-FF-FF-FF-FF-FF-FF-FF-FF}";
	/** Length field, GUID, base type byte and object ID of a logical element header. */
	private static final int ELEMENT_HEADER_BYTES = 25;
	ByteOrder fileByteOrder;

	/** Root nodes of the scene graph (nodes that are not children of any other node) */
	private final List<LsgNode> rootNodes = new ArrayList<>();
	/** All scene nodes indexed by object ID */
	private final Map<Integer, LsgNode> nodeMap = new ConcurrentHashMap<>();
	/** Shared decode pool for the per-element phases; null means "use the common pool". Never closed here. */
	private final ForkJoinPool pool;

	public List<LsgNode> getRootNodes() { return rootNodes; }
	public Map<Integer, LsgNode> getNodeMap() { return nodeMap; }

	public LSGDataSegment(SegmentHeaderRecord segmentHeaderRecord, MappedByteBuffer buffer, int segmentStartIndex, ByteOrder fileByteOrder, int majorVersion) {
		this(segmentHeaderRecord, buffer, segmentStartIndex, fileByteOrder, majorVersion, null);
	}

	/**
	 * @param pool shared decode pool for the per-element phases, or null to use the common pool.
	 *             Never closed here.
	 */
	public LSGDataSegment(SegmentHeaderRecord segmentHeaderRecord, MappedByteBuffer buffer, int segmentStartIndex, ByteOrder fileByteOrder, int majorVersion, ForkJoinPool pool) {
		super(segmentHeaderRecord);
		this.pool = pool;
		long startTime = System.nanoTime();
		this.fileByteOrder = fileByteOrder;
		buffer.order(fileByteOrder);
		// The compression envelope of a LSG segment tells us how the logical elements are stored.
		Logger.trace("Length in segment header: {}", segmentHeaderRecord.segmentLength());

		byte[] decompressedLSGSegment = SegmentCompression.readSegmentPayload(
				buffer, segmentStartIndex, segmentHeaderRecord.segmentLength(),
				DataSegmentType.LOGICAL_SCENE_GRAPH.getTypeId());

		if (decompressedLSGSegment != null) {
			try {
				Set<String> validGUIDS = ReadFromBufferUtils.formatGUIDs();

				long endTimeUntilDecompressed = System.nanoTime();
				Logger.trace("Time until decompressed: {}", (endTimeUntilDecompressed - startTime)/ 1_000_000);
				BitByteBuffer decompressedLSGSegmentBuffer = new BitByteBuffer(ByteBuffer.wrap(decompressedLSGSegment).order(fileByteOrder));
				decompressedLSGSegmentBuffer.setMajorVersion(majorVersion);
				Map<Integer ,LogicalElementHeaderRecord> logicalElementHeaderRecordMap = new HashMap<>();
				
				int startIndex = 0;
				Set<String> guidsUsed = new HashSet<>();
				String lastGUID = "";
				// The property table follows the last element, so a payload may end with fewer bytes
				// than an element header needs. Peeking one then would run past the end.
				while (startIndex + ELEMENT_HEADER_BYTES <= decompressedLSGSegmentBuffer.capacity()) {
					LogicalElementHeaderRecord logicalElementHeaderRecord = ReadNodesFromBufferUtils.readLogicalElementHeader(decompressedLSGSegmentBuffer, startIndex);
					if (!END_OF_ELEMENTS_SIGNIFIER.equals(logicalElementHeaderRecord.objectTypeID())){
						String objectTypeID = logicalElementHeaderRecord.objectTypeID();
						if (validGUIDS.stream().anyMatch(id -> id.equalsIgnoreCase(objectTypeID))) {
							lastGUID = logicalElementHeaderRecord.objectTypeID();
							logicalElementHeaderRecordMap.put(logicalElementHeaderRecord.objectID(), logicalElementHeaderRecord);
							startIndex += logicalElementHeaderRecord.elementLength() + 4;
							guidsUsed.add(logicalElementHeaderRecord.objectTypeID().toLowerCase());
						} else if (END_OF_ELEMENTS_SIGNIFIER.equals(lastGUID)) { // Unfortunately, there can be several End-Of-Elements signifier. Thats's why I need this workaround
							lastGUID = "";
							if (Logger.isTraceEnabled()) {
								Logger.trace("Unknown GUID: {}", logicalElementHeaderRecord.objectTypeID());								
							}
							break;
						} else {
							// Just skip the unknown element
							startIndex += logicalElementHeaderRecord.elementLength() + 4;
						}
					} else if (END_OF_ELEMENTS_SIGNIFIER.equals(logicalElementHeaderRecord.objectTypeID())) { // Do not break here, there can be several End-Of-Elements signifier
						Logger.trace("Found identifier to signal End-Of-Elements");
						lastGUID = logicalElementHeaderRecord.objectTypeID();
						startIndex += logicalElementHeaderRecord.elementLength() + 4;
					}
				}
				long timeUntillogicalElementHeaderRecordMapIsBuilt = System.nanoTime();
				Logger.trace("Time until timeUntillogicalElementHeaderRecordMapIsBuilt: {}", (timeUntillogicalElementHeaderRecordMapIsBuilt - startTime)/ 1_000_000);
				Logger.trace("Time for timeUntillogicalElementHeaderRecordMapIsBuilt: {}", (timeUntillogicalElementHeaderRecordMapIsBuilt - endTimeUntilDecompressed)/ 1_000_000);
				Logger.trace("StartIndex is now: {}, capacity is: {}", startIndex, decompressedLSGSegmentBuffer.capacity());

				PropertyTableRecord propertyTableRecord = PropertyTableRecord.fromByteBuffer(decompressedLSGSegmentBuffer, startIndex);
				Logger.trace("PropertyTableRecord is: {}", propertyTableRecord);
				
				Set<Integer> childObjectIDs = new HashSet<>();
				Map<LogicalElementHeaderRecord, BufferDeserializable> elementMap = new ConcurrentHashMap<>();
				
				logicalElementHeaderRecordMap.values().stream() // seems to be faster than parallelStream in this case, at least for small files
			    .map(header -> Map.entry(header, NodeElementType.fromGuid(header.objectTypeID())))
			    .forEach(entry -> {
			        LogicalElementHeaderRecord header = entry.getKey();
			        Optional<NodeElementType> optType = entry.getValue();
			        if (optType.isPresent()) {
			            try {
			                elementMap.put(header, optType.get().deserialize(decompressedLSGSegmentBuffer, header.jtEndIndex()));
			            } catch (Exception e) {
			                Logger.error(e, "Failed to deserialize element objectTypeID={} objectID={} at offset {}",
			                        header.objectTypeID(), header.objectID(), header.jtEndIndex());
			            }
			        } else {
			            // Optional logging
			            Logger.warn("Unknown NodeElementType for objectTypeID: {}", header.objectTypeID());
			        }
			    });
				
				long timeUntilElementMapIsBuilt = System.nanoTime();
				Logger.trace("Time until timeUntilElementMapIsBuilt: {}", (timeUntilElementMapIsBuilt - startTime)/ 1_000_000);
				Logger.trace("Time for timeUntilElementMapIsBuilt: {}", (timeUntilElementMapIsBuilt -timeUntillogicalElementHeaderRecordMapIsBuilt)/ 1_000_000);

				// First, create a scene node for each logical element

				createNodeForEachLogicalElementParallel(logicalElementHeaderRecordMap, propertyTableRecord, nodeMap, elementMap, elementMap.size());
				long nodesCreated = System.nanoTime();
				Logger.trace("Time until createNodeForEachLogicalElementParallel: {}", (nodesCreated - startTime)/ 1_000_000);
				Logger.trace("Time for createNodeForEachLogicalElementParallel: {}", (nodesCreated -timeUntilElementMapIsBuilt)/ 1_000_000);
				attachAttributesToNodes(decompressedLSGSegmentBuffer, logicalElementHeaderRecordMap, nodeMap, elementMap);
				long attributesAttached = System.nanoTime();
				Logger.trace("Time until attachAttributesToNodes: {}", (attributesAttached - startTime)/ 1_000_000);
				Logger.trace("Time for attachAttributesToNodes: {}", (attributesAttached -timeUntilElementMapIsBuilt)/ 1_000_000);
				connectNodeHierarchy(logicalElementHeaderRecordMap, nodeMap, childObjectIDs, elementMap);
				long hierarchyConnected = System.nanoTime();
				Logger.trace("Time until connectNodeHierarchy: {}", (hierarchyConnected - startTime)/ 1_000_000);
				Logger.trace("Time for connectNodeHierarchy: {}", (hierarchyConnected -attributesAttached)/ 1_000_000);
				
				// Collect root nodes (nodes that have no parent). The dump is a debugging aid, so it
				// only runs when someone asked for trace output; a real scene is thousands of lines.
				boolean dumpTree = Logger.isTraceEnabled();
				for (LsgNode node : nodeMap.values()) {
				    if (!childObjectIDs.contains(node.objectID)) {
				        rootNodes.add(node);
				        if (dumpTree) {
				            printTree(node, "");
				        }
				    }
				}
				
			} catch (Exception e) {
				Logger.error(e, "Could not parse the logical scene graph segment: {}", e.getMessage());
			}
		}
	}
	
	private void attachAttributesToNodes(BitByteBuffer decompressedLSGSegmentBuffer,
			Map<Integer, LogicalElementHeaderRecord> logicalElementHeaderRecordMap,
			Map<Integer, LsgNode> nodeMap, Map<LogicalElementHeaderRecord, BufferDeserializable> elementMap) {
		for (LogicalElementHeaderRecord header : logicalElementHeaderRecordMap.values()) {

		    BufferDeserializable obj = elementMap.get(header);
		    if (obj == null) continue;

		        Set<Integer> attributeObjectIDs = switch (obj) {
		            case GroupNodeElementRecord g -> g.grouNodeDataRecord().baseNodeDataRecord().attributeObjectIds();
		            case BaseShapeNodeElement b -> b.baseShapeDataRecord().baseNodeDataRecord().attributeObjectIds();
		            case MetaDataNodeElementRecord m -> m.metaDataNodeDataRecord().groupNodeDataRecord().baseNodeDataRecord().attributeObjectIds();
		            case PartitionNodeElementRecord p -> p.groupNodeDataRecord().baseNodeDataRecord().attributeObjectIds();
		            case PartNodeElementRecord p -> p.metaDataNodeDataRecord().groupNodeDataRecord().baseNodeDataRecord().attributeObjectIds();
		            case RangeLODNodeElementRecord r -> r.lodNodeDataRecord().groupNodeDataRecord().baseNodeDataRecord().attributeObjectIds();
		            case TriStripSetShapeNodeElementRecord t -> t.vertexShapeDataRecord().baseShapeDataRecord().baseNodeDataRecord().attributeObjectIds();
		            // An instance node is where a JT file usually stores its transform, so leaving it
		            // out of this switch silently drops most of the assembly's placement.
		            case InstanceNodeElementRecord i -> i.baseNodeDataRecord().attributeObjectIds();
		            default -> EMPTY_INT_SET;
		        };

		        LsgNode parent = nodeMap.get(header.objectID());
		        if (parent == null) continue;

		        for (Integer attrID : attributeObjectIDs) {
		            LogicalElementHeaderRecord attrHeader = logicalElementHeaderRecordMap.get(attrID);
		            if (attrHeader == null) continue;

		            NodeElementType.fromGuid(attrHeader.objectTypeID()).ifPresent(attrType -> {
		                try {
		                BufferDeserializable attrObj = attrType.deserialize(decompressedLSGSegmentBuffer, attrHeader.jtEndIndex());

		                String attrKey = attrType.name() + "_" + attrID;
		                String attrValue = switch (attrObj) {
		                    case StringPropertyAtomElementRecord s -> s.mbString();
		                    case IntegerPropertyAtomElementRecord i -> String.valueOf(i.value());
		                    case FloatingPointPropertyAtomElementRecord f -> String.valueOf(f.value());
		                    case MaterialAttributeElementRecord m -> String.valueOf(m.diffuseColorAndAlpha());
		                    case GeometricTransformAttributeElementRecord t -> String.valueOf(t.transform());
		                    default -> "Unsupported attribute type";
		                };

		                parent.addAttribute(attrKey, attrValue);
		                if (attrObj instanceof GeometricTransformAttributeElementRecord transform) {
		                    // Keep the typed matrix too: the string form is only there for the
		                    // metadata panel, and the snapshot needs the numbers.
		                    parent.setLocalTransform(transform.transform());
		                } else if (attrObj instanceof MaterialAttributeElementRecord material) {
		                    // Same reason for the colour: a viewer draws from the snapshot's table,
		                    // not from a string in the metadata map. The reflection factors come from
		                    // the same element and are kept in their own holder, because repainting a
		                    // node must not throw away how its surface reflects light.
		                    RGBARecord diffuse = material.diffuseColorAndAlpha();
		                    parent.setMaterial(new NodeMaterial(diffuse.r(), diffuse.g(), diffuse.b(),
		                            diffuse.a()));
		                    RGBARecord ambient = material.ambientColor();
		                    RGBARecord specular = material.specularColor();
		                    RGBARecord emission = material.emissionColor();
		                    // The shininess is stored as the 0..1 fraction the fixed-function pipeline
		                    // took, not the exponent a shader wants, so it goes through the same
		                    // conversion a PLMXML library entry gets. Read raw, an authored 0.09 would be
		                    // clamped up to an exponent of 1 and paint the whole face with the specular
		                    // colour instead of the narrow highlight its author set.
		                    parent.setShading(new NodeShading(ambient.r(), ambient.g(), ambient.b(),
		                            specular.r(), specular.g(), specular.b(),
		                            emission.r(), emission.g(), emission.b(),
		                            MaterialLibrary.toExponent(material.shininess())));
		                }
		                } catch (Exception e) {
		                    Logger.error(e, "Failed to attach attribute objectTypeID={} objectID={} at offset {}",
		                            attrHeader.objectTypeID(), attrHeader.objectID(), attrHeader.jtEndIndex());
		                }
		            });
		        }
		}
	}
	
	private void connectNodeHierarchy(
			Map<Integer, LogicalElementHeaderRecord> logicalElementHeaderRecordMap, Map<Integer, LsgNode> nodeMap,
			Set<Integer> childObjectIDs, Map<LogicalElementHeaderRecord, BufferDeserializable> elementMap) {
		for (LogicalElementHeaderRecord header : logicalElementHeaderRecordMap.values()) {
		    BufferDeserializable obj = elementMap.get(header);
		    if (obj == null) continue;

		    Set<Integer> children = switch (obj) {
		        case GroupNodeElementRecord g -> g.grouNodeDataRecord().childNodeObjectIDSet();
		        case MetaDataNodeElementRecord m -> m.metaDataNodeDataRecord().groupNodeDataRecord().childNodeObjectIDSet();
		        case PartitionNodeElementRecord p -> p.groupNodeDataRecord().childNodeObjectIDSet();
		        case PartNodeElementRecord p -> p.metaDataNodeDataRecord().groupNodeDataRecord().childNodeObjectIDSet();
		        case RangeLODNodeElementRecord r -> r.lodNodeDataRecord().groupNodeDataRecord().childNodeObjectIDSet();
		        // An INSTANCE_NODE_ELEMENT references its target rather than containing it: the same
		        // shape may be instanced N times, and the graph tables allow a node only one parent.
		        // The reference is recorded in its own table and exposed as NodeHandle.instanceTarget().
		        default -> Set.of();
		    };

		    LsgNode parent = nodeMap.get(header.objectID());
		    if (parent == null) continue;

		    for (Integer childID : children) {
		        LsgNode child = nodeMap.get(childID);
		        if (child != null) {
		            parent.addChild(child);
		            childObjectIDs.add(childID);
		        }
		    }
		}
	}
	
	private void createNodeForEachLogicalElementParallel(Map<Integer, LogicalElementHeaderRecord> logicalElementHeaderRecordMap, PropertyTableRecord propertyTableRecord, Map<Integer, LsgNode> nodeMap, Map<LogicalElementHeaderRecord, BufferDeserializable> elementMap, int logicalElementCount) {
		List<Map.Entry<LogicalElementHeaderRecord, BufferDeserializable>> elements = new ArrayList<>(elementMap.entrySet());
		Parallel.forEach(pool, logicalElementCount, i -> {
		    Map.Entry<LogicalElementHeaderRecord, BufferDeserializable> entry = elements.get(i);
		    LogicalElementHeaderRecord header = entry.getKey();
		    BufferDeserializable obj = entry.getValue();
		    LsgNode node;

		    String nodeType = NodeElementType.fromGuid(header.objectTypeID())
		            .map(NodeElementType::toString)
		            .orElse("Unknown");

		    switch (obj) {
		        case StringPropertyAtomElementRecord stringPropertyRecord -> node = new LsgNode(header.objectID(), nodeType, stringPropertyRecord.mbString());
		        case LateLoadedPropertyAtomElementRecord lateLoadedPropertyRecord -> node = new LsgNode(header.objectID(), nodeType, String.valueOf(lateLoadedPropertyRecord.GUID()));
		        default -> {
		            ElementPropertyTableRecord propertyRecord =
		                propertyTableRecord.elementPropertyTableRecordMap().get(header.objectID());
		            node = new LsgNode(header.objectID(), nodeType);
		            if (propertyRecord != null) {
		                for (Map.Entry<Integer, Integer> attributeEntry : propertyRecord.elementPropertiesMap().entrySet()) {
		                    int keyID = attributeEntry.getKey();
		                    int valueID = attributeEntry.getValue();
		                    LogicalElementHeaderRecord keyHeader = logicalElementHeaderRecordMap.get(keyID);
		                    LogicalElementHeaderRecord valueHeader = logicalElementHeaderRecordMap.get(valueID);
		                    BufferDeserializable keyObj = elementMap.get(keyHeader);
		                    BufferDeserializable valueObj = elementMap.get(valueHeader);
		                    // A late-loaded property atom value is a reference to another segment
		                    // (e.g. JT_LLPROP_SHAPEIMPL -> a ShapeLOD segment). Record its GUID so
		                    // geometry can be linked without depending on the (often mojibake) key
		                    // string.
		                    if (valueObj instanceof LateLoadedPropertyAtomElementRecord lateLoad) {
		                        node.lateLoadGuids.add(lateLoad.GUID());
		                    }
		                    String key = extractValue(keyObj);
		                    String value = extractValue(valueObj);
		                    node.addAttribute(key, value);
		                }
		            }
		        }
		    }

		    node.setElement(obj);
		    if (obj instanceof InstanceNodeElementRecord instance) {
		        node.setInstanceTarget(instance.childNodeObjectID());
		    }
		    node.setNodeFlags(nodeFlagsOf(obj));
		    nodeMap.put(header.objectID(), node);
		});
	}

	/**
	 * The node flags stored in this element's base node data. Bit 0 is the ignore flag: when it is
	 * set the file says the node and everything below it should be skipped. Elements without base
	 * node data (property atoms, attributes) have no flags, and 0 means "nothing is ignored".
	 */
	static long nodeFlagsOf(BufferDeserializable obj) {
		BaseNodeDataRecord base = switch (obj) {
			case GroupNodeElementRecord g -> g.grouNodeDataRecord().baseNodeDataRecord();
			case BaseShapeNodeElement b -> b.baseShapeDataRecord().baseNodeDataRecord();
			case MetaDataNodeElementRecord m -> m.metaDataNodeDataRecord().groupNodeDataRecord().baseNodeDataRecord();
			case PartitionNodeElementRecord p -> p.baseNodeDataRecord();
			case PartNodeElementRecord p -> p.metaDataNodeDataRecord().groupNodeDataRecord().baseNodeDataRecord();
			case RangeLODNodeElementRecord r -> r.lodNodeDataRecord().groupNodeDataRecord().baseNodeDataRecord();
			case TriStripSetShapeNodeElementRecord t -> t.vertexShapeDataRecord().baseShapeDataRecord().baseNodeDataRecord();
			case InstanceNodeElementRecord i -> i.baseNodeDataRecord();
			default -> null;
		};
		return base == null ? 0L : base.nodeFlags();
	}
	
	private void printTree(LsgNode node, String indent) {
		if (node.nodeType.endsWith("ATOM_ELEMENT") || node.nodeType.equals("MATERIAL_ATTRIBUTE_ELEMENT")) {
			return;
		}
	    Logger.trace(indent + node.objectID + ":" + node.nodeType + 
	        (node.nodeName != null ? " (" + node.nodeName + ")" : ""));

	    if (!node.attributes.isEmpty()) {
	        for (Map.Entry<String, String> entry : node.attributes.entrySet()) {
	            Logger.trace(indent + "  [Attr] " + entry.getKey() + " = " + entry.getValue());
	        }
	    }

	    for (LsgNode child : node.children) {
	        printTree(child, indent + "  ");
	    }
	}
	
	String extractValue(BufferDeserializable elem) {
	    if (elem instanceof StringPropertyAtomElementRecord sp) return sp.mbString();
	    if (elem instanceof IntegerPropertyAtomElementRecord ip) return String.valueOf(ip.value());
	    if (elem instanceof FloatingPointPropertyAtomElementRecord fp) return String.valueOf(fp.value());
	    if (elem instanceof LateLoadedPropertyAtomElementRecord lp) return lp.GUID();
	    return "<unknown>";
	}



}
