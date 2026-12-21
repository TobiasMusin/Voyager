package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/**
 * The snapshot composes a whole scene out of {@link #multiply(Matrix4x4f)} and stores every matrix
 * as a flat row, so both the composition order and the storage round-trip are load bearing.
 */
class Matrix4x4fTest {

    /** Translation by (tx, ty, tz) in column-major form: translation lives in the fourth column. */
    private static Matrix4x4f translation(float tx, float ty, float tz) {
        return new Matrix4x4f(1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, tx, ty, tz, 1);
    }

    /** Rotation about Z by 90 degrees: x maps to y and y maps to -x. */
    private static Matrix4x4f rotationZ90() {
        // Column-major: column 0 is (m00, m10, m20, m30), so the -1 sits in column 1 row 0.
        return new Matrix4x4f(0, 1, 0, 0, -1, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1);
    }

    @Test
    void identityIsNeutral() {
        assertEquals(Matrix4x4f.IDENTITY, Matrix4x4f.IDENTITY.multiply(Matrix4x4f.IDENTITY));
        Matrix4x4f move = translation(1, 2, 3);
        assertEquals(move, Matrix4x4f.IDENTITY.multiply(move));
        assertEquals(move, move.multiply(Matrix4x4f.IDENTITY));
        assertEquals(Matrix4x4f.IDENTITY, translation(0, 0, 0));
    }

    /**
     * {@code multiply} is {@code this * other}, so the right-hand matrix acts first. Translating
     * then rotating must rotate the offset; the opposite order must not. This is the exact order
     * {@code SnapshotBuilder.composeWorldTransforms} relies on.
     */
    @Test
    void multiplyAppliesTheRightHandMatrixFirst() {
        Matrix4x4f rotateThenTranslate = translation(10, 0, 0).multiply(rotationZ90());
        // Column 3 (the translation part) of the product is this * other's translation column.
        // other's translation is the origin, so rotating first then translating gives (10, 0, 0).
        assertEquals(10.0f, rotateThenTranslate.m03());
        assertEquals(0.0f, rotateThenTranslate.m13());

        Matrix4x4f translateThenRotate = rotationZ90().multiply(translation(10, 0, 0));
        // The rotation acts on the (10,0,0) offset, moving it onto the y axis.
        assertEquals(0.0f, translateThenRotate.m03());
        assertEquals(10.0f, translateThenRotate.m13());
    }

    @Test
    void compositionMatchesApplyingEachMatrixInTurn() {
        Matrix4x4f parent = translation(1, 2, 3).multiply(rotationZ90());
        Matrix4x4f child = translation(4, 5, 6);
        Matrix4x4f world = parent.multiply(child);

        // Applying world to a point must equal applying child first, then parent.
        float[] p = { 1, 1, 1 };
        assertArrayEquals(apply(parent, apply(child, p)), apply(world, p), 1e-6f);
    }

    /** The factory is the viewer's nudge: it must match the hand-written matrix and shift a point. */
    @Test
    void translationFactoryShiftsAPoint() {
        Matrix4x4f move = Matrix4x4f.translation(2, -3, 4);
        assertEquals(translation(2, -3, 4), move);
        assertFalse(move.isIdentity());
        assertArrayEquals(new float[] { 3, -2, 5 }, apply(move, new float[] { 1, 1, 1 }), 1e-6f);
        assertEquals(Matrix4x4f.IDENTITY, Matrix4x4f.translation(0, 0, 0));
    }

    /**
     * The rotation factories are what a viewer uses to turn a file whose model stands on another
     * axis: turning -90 about x has to bring the file's +Z onto the screen's +Y, and turning 180
     * about x has to hand the model over.
     */
    @Test
    void rotationFactoriesTurnAPointTheRightWayRound() {
        assertArrayEquals(new float[] { 0, 1, 0 }, apply(Matrix4x4f.rotationX(-90.0f), new float[] { 0, 0, 1 }), 1e-6f);
        assertArrayEquals(new float[] { 0, -1, 0 }, apply(Matrix4x4f.rotationX(90.0f), new float[] { 0, 0, 1 }), 1e-6f);
        assertArrayEquals(new float[] { 0, -1, 0 }, apply(Matrix4x4f.rotationX(180.0f), new float[] { 0, 1, 0 }), 1e-6f);
        assertArrayEquals(new float[] { -1, 0, 0 }, apply(Matrix4x4f.rotationY(180.0f), new float[] { 1, 0, 0 }), 1e-6f);
        assertArrayEquals(new float[] { -1, 0, 0 }, apply(Matrix4x4f.rotationZ(90.0f), new float[] { 0, 1, 0 }), 1e-6f);

        // A full turn brings a point back where it started. It is not exactly the identity - the
        // sine of 360 degrees leaves a residue of 1e-16 - which is why the scene holds its own
        // identity constant rather than deriving "no turn" from an angle.
        assertArrayEquals(new float[] { 1, 2, 3 }, apply(Matrix4x4f.rotationX(360.0f), new float[] { 1, 2, 3 }), 1e-6f);
        assertEquals(Matrix4x4f.IDENTITY, Matrix4x4f.rotationX(0.0f));
        assertEquals(Matrix4x4f.IDENTITY, Matrix4x4f.rotationY(0.0f));
        assertEquals(Matrix4x4f.IDENTITY, Matrix4x4f.rotationZ(0.0f));
    }

    @Test
    void storageRoundTrips() {
        Matrix4x4f m = translation(-1.5f, 2.25f, 3.125f).multiply(rotationZ90());
        float[] row = m.storage();
        assertEquals(16, row.length);
        assertEquals(m, Matrix4x4f.fromStorage(row));

        // A row inside a bigger table reads back the same way, which is how the snapshot stores it.
        float[] table = new float[32];
        System.arraycopy(row, 0, table, 16, 16);
        assertEquals(m, Matrix4x4f.fromStorage(table, 16));
    }

    @Test
    void storageIsColumnMajor() {
        Matrix4x4f m = translation(7, 8, 9);
        float[] row = m.storage();
        // Translation is row 0..2 of column 3, i.e. slots 12..14.
        assertEquals(7.0f, row[12]);
        assertEquals(8.0f, row[13]);
        assertEquals(9.0f, row[14]);
        assertEquals(1.0f, row[15]);
        assertEquals(1.0f, row[0]);
        assertEquals(0.0f, row[1]);
    }

    @Test
    void fromStorageRejectsWrongLength() {
        assertThrows(IllegalArgumentException.class, () -> Matrix4x4f.fromStorage(new float[15]));
        assertThrows(IllegalArgumentException.class, () -> Matrix4x4f.fromStorage(null));
        assertThrows(IllegalArgumentException.class,
                () -> Matrix4x4f.fromStorage(new float[16], 1));
    }

    /**
     * The inverse is what turns a file's global placement into the
     * hierarchy-relative placement Voyager stores, so a round trip through it has
     * to land back on the original matrix rather than somewhere near it.
     */
    @Test
    void inverseUndoesTheMatrix() {
        assertEquals(Matrix4x4f.IDENTITY, Matrix4x4f.IDENTITY.inverted());

        Matrix4x4f move = Matrix4x4f.translation(2, -3, 4);
        assertArrayEquals(new float[] { 1, 2, 3 }, apply(move.inverted(), apply(move, new float[] { 1, 2, 3 })),
                1e-6f);

        // A placement built the way a structure file states one: turn, then shift.
        Matrix4x4f placement = Matrix4x4f.translation(10, 20, 30)
                .multiply(Matrix4x4f.rotationX(37.0f))
                .multiply(Matrix4x4f.rotationZ(-64.0f))
                .multiply(Matrix4x4f.scale(2.0f));
        Matrix4x4f back = placement.multiply(placement.inverted());
        float[] identity = Matrix4x4f.IDENTITY.storage();
        for (int i = 0; i < 16; i++) {
            assertEquals(identity[i], back.storage()[i], 1e-5f, "Komponente " + i);
        }
    }

    /**
     * The conversion the PLMXML reader depends on: with a parent at
     * {@code parent} and an instance at {@code instance}, the relative placement
     * has to reproduce the instance's global position when the parent is applied
     * to it.
     */
    @Test
    void relativePlacementComposesBackIntoTheGlobalOne() {
        Matrix4x4f parent = Matrix4x4f.translation(5, 0, 0).multiply(Matrix4x4f.rotationY(90.0f));
        Matrix4x4f instance = Matrix4x4f.translation(8, 4, -2).multiply(Matrix4x4f.rotationZ(15.0f));

        Matrix4x4f local = parent.inverted().multiply(instance);
        Matrix4x4f composed = parent.multiply(local);
        for (int i = 0; i < 16; i++) {
            assertEquals(instance.storage()[i], composed.storage()[i], 1e-5f);
        }
    }

    /**
     * A flattened matrix has no inverse. Returning a near-inverse would put the
     * part somewhere plausible and quietly wrong, so the caller is told instead.
     */
    @Test
    void singularMatricesAreReported() {
        Matrix4x4f flattened = new Matrix4x4f(1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1);
        IllegalArgumentException flat = assertThrows(IllegalArgumentException.class, flattened::inverted);
        org.junit.jupiter.api.Assertions.assertTrue(flat.getMessage().contains("entartet"));

        assertThrows(IllegalArgumentException.class, () -> new Matrix4x4f(
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0).inverted());

        // Two identical axes are degenerate even though no entry is zero.
        assertThrows(IllegalArgumentException.class, () -> new Matrix4x4f(
                1, 1, 0, 0, 2, 2, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1).inverted());
    }

    /**
     * The stretch a scale gizmo handle asks for: grow along one direction, stay the same size across
     * it, and keep the pivot where it was so the part grows outwards instead of sliding away.
     */
    @Test
    void scalingAlongAnAxisStretchesAboutAPivot() {
        Matrix4x4f stretch = Matrix4x4f.scaledAlong(1, 0, 0, 2.0f, 0, 0, 0);
        assertArrayEquals(new float[] { 4, 2, 3 }, apply(stretch, new float[] { 2, 2, 3 }), 1e-6f);
        assertArrayEquals(new float[] { 1, 5, -3 }, apply(stretch, new float[] { 0.5f, 5, -3 }), 1e-6f);

        // A pivot that is not the origin: the pivot itself does not move, and the growth is measured
        // from it in both directions.
        Matrix4x4f about = Matrix4x4f.scaledAlong(0, 1, 0, 3.0f, 0, 10, 0);
        assertArrayEquals(new float[] { 7, 10, -1 }, apply(about, new float[] { 7, 10, -1 }), 1e-6f);
        assertArrayEquals(new float[] { 7, 40, -1 }, apply(about, new float[] { 7, 20, -1 }), 1e-6f);
        assertArrayEquals(new float[] { 7, -20, -1 }, apply(about, new float[] { 7, 0, -1 }), 1e-6f);

        // A direction that is not a coordinate axis, and not normalised: the factory normalises it, so
        // the same line gives the same answer however long the vector handed in happens to be.
        Matrix4x4f diagonal = Matrix4x4f.scaledAlong(1, 1, 0, 3.0f, 0, 0, 0);
        assertArrayEquals(apply(diagonal, new float[] { 1, 1, 0 }),
                apply(Matrix4x4f.scaledAlong(5, 5, 0, 3.0f, 0, 0, 0), new float[] { 1, 1, 0 }), 1e-6f);
        // Along the line it grows, across it it does not: (1,-1,0) is across and stays put.
        assertArrayEquals(new float[] { 1, -1, 0 }, apply(diagonal, new float[] { 1, -1, 0 }), 1e-6f);

        assertEquals(Matrix4x4f.IDENTITY, Matrix4x4f.scaledAlong(0, 0, 1, 1.0f, 4, 5, 6),
                "a factor of one is no stretch at all, and must not leave a near-identity behind");

        IllegalArgumentException degenerate = assertThrows(IllegalArgumentException.class,
                () -> Matrix4x4f.scaledAlong(0, 0, 0, 2.0f, 0, 0, 0));
        org.junit.jupiter.api.Assertions.assertTrue(degenerate.getMessage().contains("Achse"));
    }

    /** Multiplies the matrix by a point, returning the transformed x, y, z. */
    private static float[] apply(Matrix4x4f m, float[] p) {
        float[] s = m.storage();
        return new float[] {
                s[0] * p[0] + s[4] * p[1] + s[8] * p[2] + s[12],
                s[1] * p[0] + s[5] * p[1] + s[9] * p[2] + s[13],
                s[2] * p[0] + s[6] * p[1] + s[10] * p[2] + s[14],
        };
    }
}
