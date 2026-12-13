package io.github.tomusin.voyager.pmi;

/**
 * The entity type codes the PMI sections use.
 * <p>
 * Two different code spaces live in PMI: the association type, packed into bits 24-30 of an
 * association reference, and the generic entity type, stored in the two U16 fields at the end of a
 * generic entity. They overlap in meaning but not in numbering, so both sets are listed here.
 */
public final class PmiEntityType {

    // Association types (table 55 / table 63).
    public static final int ASSOCIATION_DIMENSION = 0;
    public static final int ASSOCIATION_NOTE = 1;
    public static final int ASSOCIATION_DFS = 2;
    public static final int ASSOCIATION_DATUM_TARGET = 3;
    public static final int ASSOCIATION_FCF = 4;
    public static final int ASSOCIATION_LINE_WELD = 5;
    public static final int ASSOCIATION_SPOT_WELD = 6;
    public static final int ASSOCIATION_MEASUREMENT_POINT = 7;
    public static final int ASSOCIATION_SURFACE_FINISH = 8;
    public static final int ASSOCIATION_LOCATOR = 9;
    public static final int ASSOCIATION_REFERENCE_GEOMETRY = 10;
    public static final int ASSOCIATION_COORDINATE_SYSTEM = 11;
    public static final int ASSOCIATION_DESIGN_GROUP = 12;
    public static final int ASSOCIATION_USER_ATTRIBUTE = 13;
    public static final int ASSOCIATION_BREP_VERTEX = 14;
    public static final int ASSOCIATION_BREP_EDGE = 15;
    public static final int ASSOCIATION_BREP_FACE = 16;
    public static final int ASSOCIATION_MODEL_VIEW = 17;
    public static final int ASSOCIATION_GENERIC = 18;
    public static final int ASSOCIATION_WIREFRAME_EDGE = 19;
    public static final int ASSOCIATION_UNSPECIFIED = 20;
    public static final int ASSOCIATION_PART_INSTANCE = 21;

    // Generic entity types (table 59). The high byte is the family, the low byte the member.
    public static final int GENERIC_PMI = 0x0001;
    public static final int GENERIC_NOTE = 0x0100;
    public static final int GENERIC_USER_DEFINED = 0x0114;
    public static final int GENERIC_MODEL_VIEW_STYLE = 0x0310;

    private static final String[] ASSOCIATION_NAMES = {
            "Dimension", "Note", "DFS", "DatumTarget", "FCF", "LineWeld", "SpotWeld", "MeasurementPoint",
            "SurfaceFinish", "Locator", "ReferenceGeometry", "CoordinateSystem", "DesignGroup",
            "UserAttribute", "BRepVertex", "BRepEdge", "BRepFace", "ModelView", "Generic",
            "WireframeEdge", "Unspecified", "PartInstance",
    };

    /** A readable name for an association type code. */
    public static String associationName(int type) {
        return type >= 0 && type < ASSOCIATION_NAMES.length ? ASSOCIATION_NAMES[type] : "Type" + type;
    }

    private PmiEntityType() {
    }
}
