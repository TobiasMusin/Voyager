package io.github.tomusin.voyager.core;

import io.github.tomusin.voyager.core.geometry.MeshView;

/**
 * The whole-mesh sanity rule behind {@link JtReadOptions#strictGeometry()}.
 *
 * <p>A JT file can name vertices that are not there, or store a coordinate that is NaN. The
 * viewer has always answered such a mesh by drawing nothing rather than something wrong; this is
 * that rule, in one place, so the snapshot, the viewer and any later renderer agree on which
 * meshes are drawable.
 */
public final class GeometryValidator {

    private GeometryValidator() {
    }

    /**
     * Why this mesh cannot be drawn, or {@code null} when it is sound. Only whole-mesh problems
     * are reported: a missing stream, an index count that is not a triangle list, a non-finite
     * coordinate, or an index outside the position stream.
     */
    public static String rejectionReason(MeshView mesh) {
        if (mesh == null) return "no decoded mesh";
        if (!mesh.hasPositions()) return "position stream is missing or shorter than three components";

        int triangles = mesh.triangleCount();
        if (triangles == 0) return "triangle stream is empty";
        if (triangles % 3 != 0) return "triangle stream holds " + triangles + " indices, not a multiple of 3";

        int vertices = mesh.vertexCount();
        for (int i = 0; i < vertices; i++) {
            if (!Float.isFinite(mesh.x(i)) || !Float.isFinite(mesh.y(i)) || !Float.isFinite(mesh.z(i))) {
                return "vertex " + i + " has a non-finite coordinate";
            }
        }
        for (int i = 0; i < triangles; i++) {
            int index = mesh.triangle(i);
            if (index < 0 || index >= vertices) {
                return "triangle index " + index + " is outside the " + vertices + " decoded vertices";
            }
        }
        return null;
    }
}
