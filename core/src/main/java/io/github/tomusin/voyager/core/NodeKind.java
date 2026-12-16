package io.github.tomusin.voyager.core;

/**
 * The JT logical scene-graph element type a node represents, reduced to the handful of kinds a
 * consumer actually has to branch on.
 *
 * <p>Every JT element GUID the reader knows maps onto a kind. Anything unrecognised becomes
 * {@link #UNKNOWN}, which is still a real node in the graph: an element Core cannot model yet
 * degrades to a visible node that may simply have no geometry, instead of silently vanishing
 * from the scene.</p>
 */
public enum NodeKind {
    /** Structural group / assembly node. */
    ASSEMBLY,
    /** Partition node, the per-configuration container below an assembly. */
    PARTITION,
    /** Part node. */
    PART,
    /** Node that owns (or proxies) drawable shape geometry. */
    SHAPE,
    /** Range LOD node: a node whose children are level-of-detail alternatives. */
    LOD,
    /** Instance node referencing other nodes. */
    INSTANCE,
    /** Metadata node carrying properties rather than geometry. */
    METADATA,
    /** Attribute node (material, property atom, ...). */
    ATTRIBUTE,
    /** Any other drawable element type. */
    DRAWABLE,
    /** Element type Core does not model. */
    UNKNOWN;

    /**
     * Maps the element type name the LSG parser records (the constant name of the matching
     * {@code NodeElementType}) onto a kind.
     *
     * @param elementTypeName element type name, may be {@code null}
     * @return the kind, {@link #UNKNOWN} when the name is unknown
     */
    public static NodeKind fromElementTypeName(String elementTypeName) {
        if (elementTypeName == null) {
            return UNKNOWN;
        }
        switch (elementTypeName) {
            case "GROUP_NODE_ELEMENT", "ASSEMBLY_NODE_ELEMENT", "BASE_NODE_ELEMENT" -> {
                return ASSEMBLY;
            }
            // The LSG parser records the constant name of the matching NodeElementType, and that
            // constant is PARTITION_NODE with no _ELEMENT suffix.
            case "PARTITION_NODE", "PARTITION_NODE_ELEMENT" -> {
                return PARTITION;
            }
            case "PART_NODE_ELEMENT" -> {
                return PART;
            }
            case "TRI_STRIP_SET_SHAPE_NODE_ELEMENT", "TRI_STRIP_SET_SHAPE_LOD_ELEMENT",
                    "POLYGON_SET_SHAPE_NODE_ELEMENT", "LINE_STRIP_SET_SHAPE_NODE_ELEMENT",
                    "POINT_SET_SHAPE_NODE_ELEMENT", "AEC_SHAPE_NODE_ELEMENT" -> {
                return SHAPE;
            }
            case "RANGE_LOD_NODE_ELEMENT", "LOD_NODE_ELEMENT" -> {
                return LOD;
            }
            case "INSTANCE_NODE_ELEMENT", "STATIC_INSTANCE_NODE_ELEMENT" -> {
                return INSTANCE;
            }
            case "META_DATA_NODE_ELEMENT" -> {
                return METADATA;
            }
            // A transform attribute is an attached value like the rest: the reader copies its matrix
            // onto the node that references it, so the element record itself is never a graph node.
            case "MATERIAL_ATTRIBUTE_ELEMENT", "GEOMETRIC_TRANSFORM_ATTRIBUTE_ELEMENT",
                    "PROPERTY_PROXY_META_DATA_ELEMENT",
                    "STRING_PROPERTY_ATOM_ELEMENT", "STRING_ATOM_PROPERTY_ELEMENT",
                    "INTEGER_PROPERTY_ATOM_ELEMENT", "INTEGER_ATOM_PROPERTY_ELEMENT",
                    "FLOATING_POINT_PROPERTY_ATOM_ELEMENT", "FLOATING_POINT_ATOM_PROPERTY_ELEMENT",
                    "DATE_PROPERTY_ATOM_ELEMENT", "DATE_ATOM_PROPERTY_ELEMENT",
                    "LATE_LOADED_PROPERTY_ATOM_ELEMENT", "LINE_STYLE_ATTRIBUTE_ELEMENT" -> {
                return ATTRIBUTE;
            }
            case "LIGHT_SOURCE_NODE_ELEMENT", "CAMERA_NODE_ELEMENT", "DRAWABLE_NODE_ELEMENT" -> {
                return DRAWABLE;
            }
            default -> {
                return UNKNOWN;
            }
        }
    }
}
