package io.github.tomusin.voyager.core.scene;

/**
 * The shape of one element of an {@link Accessor}: how many components it has and how they are
 * laid out, named by the glTF {@code type} string.
 *
 * <p>Matrices are column-major, so a MAT4's components run {@code c0r0, c0r1, c0r2, c0r3, c1r0,
 * ...} in the buffer. That is the order OpenGL and {@code Matrix4x4f} both store, so a matrix
 * accessor can be uploaded without reordering.
 */
public enum ElementType {
    SCALAR(1),
    VEC2(2),
    VEC3(3),
    VEC4(4),
    MAT2(4),
    MAT3(9),
    MAT4(16);

    private final int componentCount;

    ElementType(int componentCount) {
        this.componentCount = componentCount;
    }

    /** Components per element. */
    public int componentCount() {
        return componentCount;
    }

    public boolean isMatrix() {
        return this == MAT2 || this == MAT3 || this == MAT4;
    }

    /** The type a glTF {@code type} string names, or null when it is not one of the seven. */
    public static ElementType fromName(String name) {
        if (name == null) return null;
        for (ElementType type : values()) {
            if (type.name().equals(name)) return type;
        }
        return null;
    }
}
