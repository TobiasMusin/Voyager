package io.github.tomusin.voyager.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.github.tomusin.voyager.core.codec.NodeElementBounds;
import io.github.tomusin.voyager.core.codec.RangeLODNodeElementRecord;
import io.github.tomusin.voyager.core.codec.TriStripSetShapeLODElementRecord;
import io.github.tomusin.voyager.core.geometry.GeometryRef;
import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.core.model.NodeElementType;
import io.github.tomusin.voyager.segments.LsgNode;
import io.github.tomusin.voyager.fileRecords.SegmentHeaderRecord;
import io.github.tomusin.voyager.fileRecords.TOCRecord;
import io.github.tomusin.voyager.metaDataElements.PropertyProxyMetaDataElementRecord;
import io.github.tomusin.voyager.segments.DataSegmentType;
import io.github.tomusin.voyager.segments.MetaDataSegment;
import io.github.tomusin.voyager.segments.PmiDataSegment;
import io.github.tomusin.voyager.utils.Parallel;

/**
 * Entry point of Voyager Core. {@link #open(Path)} reads a JT file once and returns an immutable
 * {@link JtSnapshot}: the scene graph, the decoded geometry, the segment table of contents and the
 * metadata, all addressable by {@link NodeId} and all off-heap.
 *
 * <p>The snapshot owns its memory. It must be closed, so the intended shape is try-with-resources:
 *
 * <pre>{@code
 * try (JtSnapshot snapshot = JtFile.open(Path.of("gear.jt"))) {
 *     for (NodeHandle root : snapshot.roots()) {
 *         System.out.println(root.name() + " -> " + root.children().size() + " children");
 *     }
 * }
 * }</pre>
 *
 * <p>Everything the reader has always done — parsing the table of contents, building the logical
 * scene graph, matching ShapeLOD segments to nodes — still happens in {@link JtReader}. This class
 * is the layer that turns those mutable parse products into the frozen, index-addressed form the
 * rest of the system consumes.
 */
public final class JtFile {

    /** Element type name to its JT GUID, resolved once rather than per node. */
    private static final Map<String, String> TYPE_GUIDS = new HashMap<>();

    /** LSG attribute whose value is the GUID of the Meta Data segment describing a node. */
    private static final String METADATA_ATTRIBUTE = "JT_LLPROP_METADATA";

    /** The late-load attribute naming the PMI Data segment a node owns. */
    private static final String PMI_ATTRIBUTE = "JT_LLPROP_PMI";

    /** Property value type id to its name; index is the type id from the JT record. */
    private static final String[] PROPERTY_TYPES = {"none", "string", "int", "float", "date"};

    static {
        for (NodeElementType type : NodeElementType.values()) {
            TYPE_GUIDS.put(type.name(), type.guid());
        }
    }

    private JtFile() {
    }

    /** Opens a JT file with the default options. */
    public static JtSnapshot open(Path path) throws IOException {
        return open(path, JtReadOptions.defaults());
    }

    /**
     * Opens a JT file.
     *
     * @param path    the {@code .jt} file to read
     * @param options decode policy: LOD tiers, normal handling, whether to decode geometry at all
     * @throws IOException      the file could not be read
     * @throws JtParseException the file is not a JT file Voyager can parse
     */
    public static JtSnapshot open(Path path, JtReadOptions options) throws IOException {
        if (path == null) {
            throw new JtParseException("No JT file given");
        }
        if (!Files.isReadable(path)) {
            throw new JtParseException("Cannot read " + path);
        }
        JtReadOptions effective = options == null ? JtReadOptions.defaults() : options;

        JtReader reader = new JtReader();
        reader.setParallelism(effective.parallelism());
        reader.setPool(effective.pool());
        try {
            reader.startReading(path);
        } catch (RuntimeException e) {
            throw new JtParseException("Failed to read " + path, -1, null, e);
        }
        return toSnapshot(reader, path, effective);
    }

    /**
     * Freezes the reader's parse products into a snapshot. Package-private so the CLI and tests can
     * reuse it after driving {@link JtReader} directly.
     */
    static JtSnapshot toSnapshot(JtReader reader, Path path, JtReadOptions options) {
        List<Diagnostic> diagnostics = new ArrayList<>();
        Map<Integer, LsgNode> nodeMap = reader.getNodeMap();
        if (nodeMap.isEmpty()) {
            diagnostics.add(Diagnostic.warning("no-scene-graph",
                    "No logical scene graph nodes were parsed"));
        }

        SnapshotBuilder builder = new SnapshotBuilder();
        builder.markJtBacked();

        // Object id -> the GUID of the Shape segment whose geometry landed on it. Built once here so
        // tagging each geometry reference is O(1) instead of a scan of the whole segment table.
        Map<Integer, String> guidByObjectId = new HashMap<>();
        for (Map.Entry<String, Integer> link : reader.getSegmentToObjectId().entrySet()) {
            guidByObjectId.putIfAbsent(link.getValue(), link.getKey());
        }

        // Segment GUID -> the LOD tier the segment's type ID declares. Shape LOD0 is tier 0 up to
        // Shape LOD9 tier 9; a plain Shape segment declares no tier and keeps GeometryRef.TIER_NONE.
        Map<String, Integer> tierBySegmentGuid = new HashMap<>();
        for (Map.Entry<String, SegmentHeaderRecord> header : reader.getSegmentHeaders().entrySet()) {
            int typeId = (int) header.getValue().segmentType();
            if (typeId >= DataSegmentType.SHAPE_LOD0.getTypeId()
                    && typeId <= DataSegmentType.SHAPE_LOD9.getTypeId()) {
                tierBySegmentGuid.put(header.getKey(), typeId - DataSegmentType.SHAPE_LOD0.getTypeId());
            }
        }

        // Pass 1: reserve a dense id for every node. Iterating the map's values in a fixed order
        // keeps ids stable for a given file, which is what makes a recorded golden run comparable.
        List<LsgNode> ordered = new ArrayList<>(nodeMap.size());
        for (LsgNode node : nodeMap.values()) {
            if (node != null) {
                ordered.add(node);
            }
        }
        ordered.sort((a, b) -> Integer.compare(a.objectID, b.objectID));

        // Pass 1a: decode and validate every candidate mesh. Decoding is the expensive part of
        // opening a file, and each mesh belongs to exactly one node, so the work spreads cleanly
        // over the segments. Results land in index-addressed slots, which keeps the dense id
        // assignment below in object-id order no matter what order the decode ran in.
        DecodedGeometry[] decoded = new DecodedGeometry[ordered.size()];
        if (options.decodeGeometry()) {
            Parallel.forEach(options.pool(), options.parallelism(), ordered.size(), row -> {
                LsgNode node = ordered.get(row);
                TriStripSetShapeLODElementRecord lod = node.getLodGeometry();
                if (lod == null) {
                    return;
                }
                // Reuse the node's own handle so the parse pass and the snapshot share one decode
                // and one arena, instead of decoding the same segment twice.
                String segmentGuid = guidByObjectId.get(node.objectID);
                GeometryRef candidate = node.geometry(lod, builder.arena, segmentGuid,
                        segmentGuid == null ? GeometryRef.TIER_NONE
                                : tierBySegmentGuid.getOrDefault(segmentGuid, GeometryRef.TIER_NONE));
                decoded[row] = new DecodedGeometry(candidate, validate(candidate, options));
            });
        }

        // Pass 1b: reserve a dense id for every node. Iterating in a fixed order keeps ids stable
        // for a given file, which is what makes a recorded golden run comparable.
        for (int row = 0; row < ordered.size(); row++) {
            LsgNode node = ordered.get(row);
            DecodedGeometry geometry = decoded[row];
            GeometryRef ref = geometry == null || geometry.rejection() != null ? null : geometry.ref();
            int index = builder.addNode(node.objectID,
                    NodeKind.fromElementTypeName(node.nodeType),
                    node.nodeName,
                    node.nodeType,
                    typeGuid(node.nodeType),
                    Attributes.of(node.attributes),
                    ref);
            builder.setBounds(index, NodeElementBounds.of(node.getElement()));
            builder.setTransform(index, node.getLocalTransform());
            builder.setMaterial(index, node.getMaterial());
            builder.setShading(index, node.getShading());
            builder.setInstanceTarget(index, node.getInstanceTarget());
            builder.setNodeFlags(index, node.getNodeFlags());
            if (node.getElement() instanceof RangeLODNodeElementRecord rangeLod) {
                builder.setLodSpan(index, LodSelector.LodSpan.of(rangeLod.rangeLimits().valueArray()));
            }
            if (geometry != null && geometry.rejection() != null) {
                // The node stays in the graph; only its unusable mesh is dropped, and the reason is
                // reported instead of silently handing the caller garbage (P4).
                diagnostics.add(new Diagnostic(Diagnostic.Severity.ERROR, "geometry.rejected",
                        geometry.rejection(), new NodeId(index), guidByObjectId.get(node.objectID)));
            }
        }

        // Pass 2: declare the hierarchy. Children are the ones the LSG parser attached, in the
        // order it attached them; the builder resolves them to ids and drops repeats.
        for (LsgNode node : ordered) {
            int index = builder.indexOf(node.objectID);
            if (node.children.isEmpty()) {
                continue;
            }
            int[] childIds = new int[node.children.size()];
            int written = 0;
            for (LsgNode child : node.children) {
                if (child != null) {
                    childIds[written++] = child.objectID;
                }
            }
            builder.linkChildren(index, written == childIds.length ? childIds : trimTo(childIds, written));
        }

        int[] rootIds = new int[reader.getRootNodes().size()];
        int rootCount = 0;
        for (LsgNode root : reader.getRootNodes()) {
            if (root != null) {
                rootIds[rootCount++] = root.objectID;
            }
        }
        builder.setRoots(trimTo(rootIds, rootCount));

        for (TOCRecord row : reader.getTOCRecords()) {
            int typeId = (int) row.getSegmentType();
            builder.addSegment(new SegmentInfo(row.guid(), typeId,
                    DataSegmentType.getByTypeId(typeId), row.segmentOffset(), row.segmentLength()));
        }

        for (Map.Entry<String, Integer> link : reader.getSegmentToObjectId().entrySet()) {
            Integer nodeIndex = link.getValue() == null ? null : builder.indexOf(link.getValue());
            if (nodeIndex != null && nodeIndex >= 0) {
                builder.mapSegmentToNode(link.getKey(), nodeIndex);
            }
        }

        builder.setMetadata(metadataStore(reader, builder, diagnostics));
        builder.setPmi(pmiStore(reader, builder, diagnostics));
        for (Diagnostic diagnostic : diagnostics) {
            builder.addDiagnostic(diagnostic);
        }

        return builder.build(path, reader.getFileHeaderRecord(), options);
    }

    /**
     * Collects the Meta Data segments and attaches their key/value records to the nodes that point
     * at them. A node names its metadata segment with the {@code JT_LLPROP_METADATA} late-load
     * attribute, whose value is that segment's GUID, exactly like {@code JT_LLPROP_SHAPEIMPL} names
     * a Shape segment.
     */
    private static MetadataStore metadataStore(JtReader reader, SnapshotBuilder builder,
            List<Diagnostic> diagnostics) {
        List<BufferDeserializable> elements = new ArrayList<>();
        Map<String, List<MetadataStore.Property>> propsBySegment = new HashMap<>();
        for (MetaDataSegment segment : reader.getMetaDataSegments()) {
            elements.addAll(segment.getElements());
            String guid = segment.getSegmentHeaderRecord().guid();
            List<MetadataStore.Property> props =
                    propsBySegment.computeIfAbsent(guid.toLowerCase(), k -> new ArrayList<>());
            for (BufferDeserializable element : segment.getElements()) {
                if (element instanceof PropertyProxyMetaDataElementRecord proxy) {
                    MetadataStore.Property property = toProperty(proxy);
                    if (property != null) {
                        props.add(property);
                    }
                }
            }
            for (String failure : segment.getFailures()) {
                diagnostics.add(new Diagnostic(Diagnostic.Severity.INFO, "metadata.element",
                        failure, null, guid));
            }
        }

        Map<NodeId, List<MetadataStore.Property>> byNode = new HashMap<>();
        for (LsgNode node : reader.getNodeMap().values()) {
            if (node == null) {
                continue;
            }
            String guid = node.attributes.get(METADATA_ATTRIBUTE);
            if (guid == null) {
                continue;
            }
            List<MetadataStore.Property> props = propsBySegment.get(guid.toLowerCase());
            if (props == null || props.isEmpty()) {
                continue;
            }
            int index = builder.indexOf(node.objectID);
            if (index < 0) {
                continue;
            }
            byNode.put(new NodeId(index), List.copyOf(props));
        }
        return new MetadataStore(elements, byNode);
    }

    /**
     * Collects the PMI Data segments and attaches them to the nodes that point at them, using the
     * {@code JT_LLPROP_PMI} late-load attribute the same way metadata and geometry are attached.
     * Only the segment identity and the element envelopes are kept: the annotation bodies stay in the
     * file until a consumer asks for the bytes, so a PMI-heavy file costs nothing it does not use.
     */
    private static PmiStore pmiStore(JtReader reader, SnapshotBuilder builder,
            List<Diagnostic> diagnostics) {
        Map<String, SegmentInfo> segmentByGuid = new HashMap<>();
        for (SegmentInfo segment : builder.segments()) {
            segmentByGuid.put(segment.guid().toLowerCase(), segment);
        }

        List<BufferDeserializable> elements = new ArrayList<>();
        List<SegmentInfo> pmiSegments = new ArrayList<>();
        for (PmiDataSegment segment : reader.getPmiDataSegments()) {
            elements.addAll(segment.getElements());
            String guid = segment.getSegmentHeaderRecord().guid();
            SegmentInfo info = segmentByGuid.get(guid.toLowerCase());
            if (info != null) {
                pmiSegments.add(info);
            }
            for (String failure : segment.getFailures()) {
                diagnostics.add(new Diagnostic(Diagnostic.Severity.INFO, "pmi.element",
                        failure, null, guid));
            }
        }

        Map<NodeId, List<SegmentInfo>> byNode = new HashMap<>();
        for (LsgNode node : reader.getNodeMap().values()) {
            if (node == null) {
                continue;
            }
            String guid = node.attributes.get(PMI_ATTRIBUTE);
            if (guid == null) {
                continue;
            }
            SegmentInfo info = segmentByGuid.get(guid.toLowerCase());
            if (info == null) {
                continue;
            }
            int index = builder.indexOf(node.objectID);
            if (index < 0) {
                continue;
            }
            byNode.computeIfAbsent(new NodeId(index), k -> new ArrayList<>()).add(info);
        }
        byNode.replaceAll((nodeId, infos) -> List.copyOf(infos));
        return new PmiStore(elements, byNode, pmiSegments);
    }

    /** The modelled property of a proxy meta data element, {@code null} when it carries no value. */
    private static MetadataStore.Property toProperty(PropertyProxyMetaDataElementRecord proxy) {
        String key = proxy.mbString();
        if (key == null || key.isBlank()) {
            return null;
        }
        String value = switch (proxy.propertyValueType()) {
            case 1 -> proxy.stringPropertyValue();
            case 2 -> Integer.toString(proxy.intPropertyValue());
            case 3 -> Float.toString(proxy.floatPropertyValue());
            case 4 -> proxy.date() == null ? null : proxy.date().toString();
            default -> null;
        };
        if (value == null) {
            return null;
        }
        return new MetadataStore.Property(key, value, PROPERTY_TYPES[proxy.propertyValueType()]);
    }

    private static String typeGuid(String nodeType) {
        if (nodeType == null) {
            return null;
        }
        return TYPE_GUIDS.get(nodeType);
    }

    /** A decoded mesh and the reason it was rejected, {@code null} rejection meaning it is usable. */
    private record DecodedGeometry(GeometryRef ref, String rejection) {
    }

    /**
     * Decodes a mesh far enough to judge it, and says why it must not be handed to a caller. A
     * stream that fails to decode at all counts as a rejection for the same reason: keeping the
     * reference would only move the failure to whoever reads it.
     */
    private static String validate(GeometryRef ref, JtReadOptions options) {
        if (!options.strictGeometry()) {
            return null;
        }
        try {
            return GeometryValidator.rejectionReason(ref.mesh());
        } catch (RuntimeException e) {
            String message = e.getMessage();
            return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
        }
    }

    private static int[] trimTo(int[] values, int length) {
        if (length == values.length) {
            return values;
        }
        int[] out = new int[length];
        System.arraycopy(values, 0, out, 0, length);
        return out;
    }
}
