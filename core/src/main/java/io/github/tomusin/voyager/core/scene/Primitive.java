package io.github.tomusin.voyager.core.scene;

import io.github.tomusin.voyager.core.geometry.PrimitiveTopology;

/**
 * One drawable of a {@link Mesh}: a topology plus the accessors that supply its vertices.
 *
 * @param mode         what the vertices draw as
 * @param positions    required vertex positions, a VEC3 accessor
 * @param normals      vertex normals when the document has them, otherwise null
 * @param indices      index buffer when the document is indexed, otherwise null for a
 *                     non-indexed draw of {@code positions.count} vertices
 * @param materialIndex index into {@link SceneGraph#materials()}, or -1 when unassigned
 */
public record Primitive(PrimitiveTopology mode, Accessor positions, Accessor normals, Accessor indices,
                        int materialIndex) {

    public Primitive {
        if (mode == null) throw new IllegalArgumentException("Primitive mode is required");
        if (positions == null) throw new IllegalArgumentException("A primitive needs positions");
    }

    /** True when the primitive draws the vertices in {@code positions} directly. */
    public boolean isNonIndexed() {
        return indices == null;
    }

    /** Vertex count the primitive declares, taken from the position accessor. */
    public int vertexCount() {
        return positions.count();
    }
}
