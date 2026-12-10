package io.github.tomusin.voyager.core.scene;

/**
 * The element type of an {@link Accessor}'s values, named by its glTF {@code componentType} code.
 *
 * <p>The codes are the GL enum constants and are kept verbatim so a document round-trips without a
 * translation table. glTF permits only these six, and only the last four for the vertex attributes
 * a mesh can carry.
 */
public enum ComponentType {
    BYTE(5120, 1, false),
    UNSIGNED_BYTE(5121, 1, true),
    SHORT(5122, 2, false),
    UNSIGNED_SHORT(5123, 2, true),
    UNSIGNED_INT(5125, 4, false),
    FLOAT(5126, 4, false);

    private final int gltfCode;
    private final int byteSize;
    private final boolean unsigned;

    ComponentType(int gltfCode, int byteSize, boolean unsigned) {
        this.gltfCode = gltfCode;
        this.byteSize = byteSize;
        this.unsigned = unsigned;
    }

    /** The numeric code the document uses for this type. */
    public int gltfCode() {
        return gltfCode;
    }

    /** Bytes one element occupies in the buffer. */
    public int byteSize() {
        return byteSize;
    }

    /** Whether the element is an unsigned integer type, i.e. whether reading it as {@code int} needs masking. */
    public boolean isUnsigned() {
        return unsigned;
    }

    public boolean isFloat() {
        return this == FLOAT;
    }

    /** The type a glTF code names, or null when the code is not one of the six. */
    public static ComponentType fromCode(int code) {
        for (ComponentType type : values()) {
            if (type.gltfCode == code) return type;
        }
        return null;
    }
}
