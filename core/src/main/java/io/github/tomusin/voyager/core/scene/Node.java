package io.github.tomusin.voyager.core.scene;

import io.github.tomusin.voyager.core.Matrix4x4f;
import java.util.Arrays;

/**
 * A node of the scene hierarchy, with its transform kept exactly as the document stated it.
 *
 * <p>glTF allows either a {@code matrix} or a {@code translation}/{@code rotation}/{@code scale}
 * triple, and the two are not interchangeable in a file: a viewer that decomposes one into the other
 * cannot reproduce the original document. Voyager therefore stores whichever the document used and
 * only resolves it to a matrix on demand.
 *
 * @param index     position in the document's {@code nodes} array
 * @param name      optional document name, may be null
 * @param meshIndex index into {@link SceneGraph#meshes()}, or -1 when the node carries no geometry
 * @param translation three-component offset, may be null
 * @param rotation    quaternion as {@code x, y, z, w}, may be null
 * @param scale       three-component scale, may be null
 * @param matrix    column-major transform, may be null
 * @param children  indices of child nodes, in document order
 */
public record Node(int index, String name, int meshIndex, float[] translation, float[] rotation,
                   float[] scale, Matrix4x4f matrix, int[] children) {

    public Node {
        if (index < 0) throw new IllegalArgumentException("Node index must not be negative");
        if (translation != null && translation.length != 3) {
            throw new IllegalArgumentException("Node translation needs three components");
        }
        if (rotation != null && rotation.length != 4) {
            throw new IllegalArgumentException("Node rotation needs four components");
        }
        if (scale != null && scale.length != 3) {
            throw new IllegalArgumentException("Node scale needs three components");
        }
        children = children == null ? new int[0] : children.clone();
    }

    /** True when the node draws a mesh. */
    public boolean hasMesh() {
        return meshIndex >= 0;
    }

    /** True when the document stated no transform, so the node is at the identity. */
    public boolean isUntransformed() {
        return matrix == null && translation == null && rotation == null && scale == null;
    }

    /**
     * The node's transform as a matrix, expanding the TRS triple when that is what the document
     * used. Column-major, matching {@link Matrix4x4f} and glTF's own storage order.
     */
    public Matrix4x4f transform() {
        if (matrix != null) {
            return matrix;
        }
        if (isUntransformed()) {
            return Matrix4x4f.IDENTITY;
        }
        float[] t = translation == null ? new float[] {0, 0, 0} : translation;
        float[] s = scale == null ? new float[] {1, 1, 1} : scale;
        float[] r = rotation == null ? new float[] {0, 0, 0, 1} : rotation;
        return compose(t, r, s);
    }

    /**
     * Builds {@code T * R * S} from an offset, a unit quaternion and a scale, the same order glTF
     * specifies. The quaternion is used as given; a non-unit quaternion scales the result, which is
     * what a document that stores one asks for.
     */
    private static Matrix4x4f compose(float[] t, float[] r, float[] s) {
        float x = r[0], y = r[1], z = r[2], w = r[3];
        float xx = x * x, yy = y * y, zz = z * z;
        float xy = x * y, xz = x * z, yz = y * z;
        float wx = w * x, wy = w * y, wz = w * z;
        // Row-major rotation terms, then multiplied into the columns and scaled.
        float r00 = 1 - 2 * (yy + zz), r01 = 2 * (xy - wz), r02 = 2 * (xz + wy);
        float r10 = 2 * (xy + wz), r11 = 1 - 2 * (xx + zz), r12 = 2 * (yz - wx);
        float r20 = 2 * (xz - wy), r21 = 2 * (yz + wx), r22 = 1 - 2 * (xx + yy);
        return new Matrix4x4f(
                r00 * s[0], r10 * s[0], r20 * s[0], 0,
                r01 * s[1], r11 * s[1], r21 * s[1], 0,
                r02 * s[2], r12 * s[2], r22 * s[2], 0,
                t[0], t[1], t[2], 1);
    }

    @Override
    public float[] translation() {
        return translation == null ? null : translation.clone();
    }

    @Override
    public float[] rotation() {
        return rotation == null ? null : rotation.clone();
    }

    @Override
    public float[] scale() {
        return scale == null ? null : scale.clone();
    }

    @Override
    public int[] children() {
        return children.clone();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Node that
                && index == that.index
                && meshIndex == that.meshIndex
                && Arrays.equals(translation, that.translation)
                && Arrays.equals(rotation, that.rotation)
                && Arrays.equals(scale, that.scale)
                && java.util.Objects.equals(matrix, that.matrix)
                && Arrays.equals(children, that.children)
                && java.util.Objects.equals(name, that.name);
    }

    @Override
    public int hashCode() {
        int result = java.util.Objects.hash(index, name, meshIndex, matrix);
        result = 31 * result + Arrays.hashCode(translation);
        result = 31 * result + Arrays.hashCode(rotation);
        result = 31 * result + Arrays.hashCode(scale);
        return 31 * result + Arrays.hashCode(children);
    }
}
