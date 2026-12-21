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

    /**
     * A pure shift by {@code (dx, dy, dz)}. Multiplying a node's transform delta by this nudges the
     * node without touching the matrix the file stores, which is how a viewer drags a node.
     */
    public static Matrix4x4f translation(float dx, float dy, float dz) {
        return new Matrix4x4f(1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, dx, dy, dz, 1);
    }

    /**
     * A turn of {@code degrees} about the x axis, right-handed: looking down the axis towards the
     * origin, a positive angle turns counter-clockwise.
     */
    public static Matrix4x4f rotationX(float degrees) {
        float cosine = cosOf(Math.toRadians(degrees));
        float sine = sinOf(Math.toRadians(degrees));
        return new Matrix4x4f(1, 0, 0, 0, 0, cosine, sine, 0, 0, minus(sine), cosine, 0, 0, 0, 0, 1);
    }

    /** A turn of {@code degrees} about the y axis. See {@link #rotationX(float)}. */
    public static Matrix4x4f rotationY(float degrees) {
        float cosine = cosOf(Math.toRadians(degrees));
        float sine = sinOf(Math.toRadians(degrees));
        return new Matrix4x4f(cosine, 0, minus(sine), 0, 0, 1, 0, 0, sine, 0, cosine, 0, 0, 0, 0, 1);
    }

    /** A turn of {@code degrees} about the z axis. See {@link #rotationX(float)}. */
    public static Matrix4x4f rotationZ(float degrees) {
        float cosine = cosOf(Math.toRadians(degrees));
        float sine = sinOf(Math.toRadians(degrees));
        return new Matrix4x4f(cosine, sine, 0, 0, minus(sine), cosine, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1);
    }

    /**
     * A uniform enlargement by {@code factor}: every coordinate is multiplied by it, so a length of
     * one unit becomes a length of {@code factor} units. Used to interpret a file written in one unit
     * as a scene measured in another; see
     * {@link io.github.tomusin.voyager.core.hub.RenderScene#setModelScale(float)}.
     */
    public static Matrix4x4f scale(float factor) {
        return new Matrix4x4f(factor, 0, 0, 0, 0, factor, 0, 0, 0, 0, factor, 0, 0, 0, 0, 1);
    }

    /**
     * An enlargement by {@code factor} along the line through {@code (px, py, pz)} running in the
     * direction {@code (axisX, axisY, axisZ)}: distances measured perpendicular to that line grow by
     * {@code factor}, distances along it are untouched.
     *
     * <p>A scale gizmo drags one axis of a part at a time, and the part sits wherever its placement
     * put it, so the axis is an arbitrary direction through an arbitrary point rather than a coordinate
     * axis through the origin. Writing it out directly avoids a chain of rotate-scale-rotate matrices:
     * with the direction normalised, the linear part is {@code I + (factor - 1) · (axis ⊗ axis)}, and
     * the translation follows from the pivot.</p>
     *
     * @throws IllegalArgumentException if the direction has no length to normalise
     */
    public static Matrix4x4f scaledAlong(float axisX, float axisY, float axisZ, float factor,
            float px, float py, float pz) {
        double length = Math.sqrt((double) axisX * axisX + (double) axisY * axisY
                + (double) axisZ * axisZ);
        if (length < 1.0e-12) {
            throw new IllegalArgumentException("Eine Achse ohne Laenge kann nicht skaliert werden: "
                    + axisX + ", " + axisY + ", " + axisZ);
        }
        double x = axisX / length;
        double y = axisY / length;
        double z = axisZ / length;
        double k = factor - 1.0;
        // Column-major: the linear part is I + k * outer(axis, axis), the last column moves the pivot.
        float m00 = (float) (1.0 + k * x * x);
        float m10 = (float) (k * y * x);
        float m20 = (float) (k * z * x);
        float m01 = (float) (k * x * y);
        float m11 = (float) (1.0 + k * y * y);
        float m21 = (float) (k * z * y);
        float m02 = (float) (k * x * z);
        float m12 = (float) (k * y * z);
        float m22 = (float) (1.0 + k * z * z);
        float dx = (float) (px - (m00 * px + m01 * py + m02 * pz));
        float dy = (float) (py - (m10 * px + m11 * py + m12 * pz));
        float dz = (float) (pz - (m20 * px + m21 * py + m22 * pz));
        return new Matrix4x4f(m00, m10, m20, 0, m01, m11, m21, 0, m02, m12, m22, 0, dx, dy, dz, 1);
    }

    /**
     * The cosine of a right angle is not zero but a residue of about 1e-16, and the sine of no turn
     * is negative zero. Both would make a quarter turn compare unequal to the same turn written out
     * by hand, so the residue is snapped away: a right angle means an exact 0, 1 or -1.
     */
    private static float cosOf(double radians) {
        return snap((float) Math.cos(radians));
    }

    private static float sinOf(double radians) {
        return snap((float) Math.sin(radians));
    }

    private static float snap(float value) {
        return Math.abs(value) < 1.0e-7f ? 0.0f : value;
    }

    /** Negating zero gives negative zero, which a record of floats compares unequal to zero. */
    private static float minus(float value) {
        return value == 0.0f ? 0.0f : -value;
    }

    /**
     * Returns {@code this * other}: applying the result to a point applies {@code other} first,
     * then this matrix. Composing a node's transform with its parent's is therefore
     * {@code parent.localTransform().multiply(child.localTransform())}.
     */
    public Matrix4x4f multiply(Matrix4x4f other) {
        float[] a = storage();
        float[] b = other.storage();
        float[] r = new float[16];
        for (int col = 0; col < 4; col++) {
            for (int row = 0; row < 4; row++) {
                float sum = 0.0f;
                for (int k = 0; k < 4; k++) {
                    sum += a[4 * k + row] * b[4 * col + k];
                }
                r[4 * col + row] = sum;
            }
        }
        return new Matrix4x4f(r[0], r[1], r[2], r[3], r[4], r[5], r[6], r[7],
                r[8], r[9], r[10], r[11], r[12], r[13], r[14], r[15]);
    }

    /**
     * The transform that undoes this one: {@code multiply(m).multiply(m.inverted())} is identity.
     *
     * <p>Needed to turn a placement given as an absolute pose into the hierarchy-relative form
     * Voyager stores: a node whose global matrix is {@code g} under a parent whose global matrix is
     * {@code p} sits at {@code p.inverted().multiply(g)}.</p>
     *
     * <p>Solved by Gauss-Jordan elimination with partial pivoting, which is accurate enough for a
     * placement matrix and needs no matrix library. A matrix that collapses space onto a plane, a
     * line or a point has no inverse - a scale of zero, or two axes pointing the same way - and that
     * is reported rather than answered with the near-inverse a least-squares solve would hand back,
     * because such a matrix is a mistake in the file and silently placing the part somewhere plausible
     * is worse than saying the placement could not be read.</p>
     *
     * @throws IllegalArgumentException if the matrix is singular
     */
    public Matrix4x4f inverted() {
        // Row r, column c of the matrix lives in storage slot 4*c + r. The working array is the
        // matrix with the identity appended, so it ends up holding the inverse on the right.
        double[][] work = new double[4][8];
        float[] source = storage();
        for (int row = 0; row < 4; row++) {
            for (int col = 0; col < 4; col++) {
                work[row][col] = source[4 * col + row];
            }
            work[row][4 + row] = 1.0;
        }
        for (int col = 0; col < 4; col++) {
            int pivot = col;
            for (int row = col + 1; row < 4; row++) {
                if (Math.abs(work[row][col]) > Math.abs(work[pivot][col])) {
                    pivot = row;
                }
            }
            // A pivot this small relative to the matrix means the rows are dependent. Comparing
            // against the largest value in the whole matrix keeps the test scale-free: a placement
            // written in metres and one written in microns are both judged on their own size.
            double largest = 0.0;
            for (int row = 0; row < 4; row++) {
                for (int c = 0; c < 4; c++) {
                    largest = Math.max(largest, Math.abs(work[row][c]));
                }
            }
            if (Math.abs(work[pivot][col]) <= largest * 1.0e-9) {
                throw new IllegalArgumentException("Diese Transformation hat keine Umkehrung; "
                        + "ihre Achsen sind entartet: " + this);
            }
            double[] swap = work[col];
            work[col] = work[pivot];
            work[pivot] = swap;

            double divisor = work[col][col];
            for (int c = 0; c < 8; c++) {
                work[col][c] /= divisor;
            }
            for (int row = 0; row < 4; row++) {
                if (row == col || work[row][col] == 0.0) {
                    continue;
                }
                double factor = work[row][col];
                for (int c = 0; c < 8; c++) {
                    work[row][c] -= factor * work[col][c];
                }
            }
        }
        float[] out = new float[16];
        for (int row = 0; row < 4; row++) {
            for (int col = 0; col < 4; col++) {
                out[4 * col + row] = (float) work[row][4 + col];
            }
        }
        return Matrix4x4f.fromStorage(out);
    }

    /** The sixteen components in column-major storage order, ready to copy into a table. */
    public float[] storage() {
        return new float[] { m00, m10, m20, m30, m01, m11, m21, m31,
                m02, m12, m22, m32, m03, m13, m23, m33 };
    }

    /** Rebuilds a matrix from sixteen column-major floats, e.g. a row of the snapshot table. */
    public static Matrix4x4f fromStorage(float[] values) {
        if (values == null || values.length != 16) {
            throw new IllegalArgumentException("A 4x4 matrix needs sixteen floats, got "
                    + (values == null ? "null" : values.length));
        }
        return fromStorage(values, 0);
    }

    /** Rebuilds a matrix from a sixteen-float row starting at {@code offset} in a flat table. */
    public static Matrix4x4f fromStorage(float[] values, int offset) {
        if (values == null || offset < 0 || offset + 16 > values.length) {
            throw new IllegalArgumentException("Need sixteen floats at offset " + offset);
        }
        return new Matrix4x4f(values[offset], values[offset + 1], values[offset + 2], values[offset + 3],
                values[offset + 4], values[offset + 5], values[offset + 6], values[offset + 7],
                values[offset + 8], values[offset + 9], values[offset + 10], values[offset + 11],
                values[offset + 12], values[offset + 13], values[offset + 14], values[offset + 15]);
    }

    @Override
    public String toString() {
        return "Matrix4x4f[" + m00 + ", " + m01 + ", " + m02 + ", " + m03 + "; "
                + m10 + ", " + m11 + ", " + m12 + ", " + m13 + "; "
                + m20 + ", " + m21 + ", " + m22 + ", " + m23 + "; "
                + m30 + ", " + m31 + ", " + m32 + ", " + m33 + "]";
    }
}
