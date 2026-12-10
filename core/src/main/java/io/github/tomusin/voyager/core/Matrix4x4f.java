package io.github.tomusin.voyager.core;

/**
 * A 4x4 single-precision transform, stored column-major so it can be handed straight to OpenGL.
 *
 * <p>Voyager keeps transforms as plain value types rather than a matrix library: the reader only
 * ever needs identity and composition, and a record of sixteen floats is both cheap to store in a
 * snapshot and cheap to upload to the GPU.
 *
 * <p>The components are declared in storage order, not in reading order: the first four are the
 * first column ({@code m00, m10, m20, m30}), so reading the components in declaration order yields
 * the column-major layout OpenGL expects. The element of row {@code r} and column {@code c} is
 * storage slot {@code 4 * c + r}, which puts the translation in {@code m03, m13, m23}.
 */
public record Matrix4x4f(float m00, float m10, float m20, float m30,
                         float m01, float m11, float m21, float m31,
                         float m02, float m12, float m22, float m32,
                         float m03, float m13, float m23, float m33) {

    /** The neutral transform: a node with this transform neither moves nor scales its subtree. */
    public static final Matrix4x4f IDENTITY =
            new Matrix4x4f(1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1);

    public boolean isIdentity() {
        return this.equals(IDENTITY);
    }

    @Override
    public String toString() {
        return "Matrix4x4f[" + m00 + ", " + m01 + ", " + m02 + ", " + m03 + "; "
                + m10 + ", " + m11 + ", " + m12 + ", " + m13 + "; "
                + m20 + ", " + m21 + ", " + m22 + ", " + m23 + "; "
                + m30 + ", " + m31 + ", " + m32 + ", " + m33 + "]";
    }
}
