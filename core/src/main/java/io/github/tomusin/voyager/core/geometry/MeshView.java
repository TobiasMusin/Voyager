package io.github.tomusin.voyager.core.geometry;

import java.lang.foreign.MemorySegment;
import java.util.Objects;

/**
 * A decoded mesh, held off-heap.
 *
 * <p>Positions and normals are stored planar ({@code [x..., y..., z...]}), which is how the
 * dequantizers already produce them and how the vertex buffers are uploaded. Index streams are
 * plain int arrays. Every segment is little-endian and may be read directly by LWJGL.
 *
 * <p>A stream that a file does not carry is represented by a count of zero and a
 * {@link MemorySegment#NULL} segment; the counts are authoritative, so never read a segment
 * without checking its count first.
 */
public record MeshView(
        PrimitiveTopology topology,
        int vertexCount,
        int positionComponentCount,
        int normalCount,
        MemorySegment positions,
        MemorySegment normals,
        MemorySegment triangles,
        MemorySegment corners,
        MemorySegment cornerNormals) {

    public MeshView {
        Objects.requireNonNull(topology, "topology");
        Objects.requireNonNull(positions, "positions");
        Objects.requireNonNull(normals, "normals");
        Objects.requireNonNull(triangles, "triangles");
        Objects.requireNonNull(corners, "corners");
        Objects.requireNonNull(cornerNormals, "cornerNormals");
        if (vertexCount < 0 || normalCount < 0 || positionComponentCount < 0) {
            throw new IllegalArgumentException("Negative geometry counts");
        }
    }

    /** A mesh with no streams at all. */
    public static MeshView empty(PrimitiveTopology topology) {
        return new MeshView(topology, 0, 0, 0, GeometryCodec.NULL, GeometryCodec.NULL,
                GeometryCodec.NULL, GeometryCodec.NULL, GeometryCodec.NULL);
    }

    /** True when the mesh carries usable XYZ positions. */
    public boolean hasPositions() {
        return vertexCount > 0 && positionComponentCount >= 3 && positions != GeometryCodec.NULL;
    }

    public boolean hasNormals() {
        return normalCount > 0 && normals != GeometryCodec.NULL;
    }

    public int triangleCount() {
        return triangles == GeometryCodec.NULL ? 0 : (int) (triangles.byteSize() / Integer.BYTES);
    }

    public int cornerCount() {
        return corners == GeometryCodec.NULL ? 0 : (int) (corners.byteSize() / Integer.BYTES);
    }

    /** X of vertex {@code index}. */
    public float x(int index) {
        return GeometryCodec.component(positions, vertexCount, 0, index);
    }

    /** Y of vertex {@code index}. */
    public float y(int index) {
        return GeometryCodec.component(positions, vertexCount, 1, index);
    }

    /** Z of vertex {@code index}. */
    public float z(int index) {
        return GeometryCodec.component(positions, vertexCount, 2, index);
    }

    /** Component {@code component} (0=X, 1=Y, 2=Z) of normal {@code index}. */
    public float normalComponent(int index, int component) {
        return GeometryCodec.component(normals, normalCount, component, index);
    }

    /** Triangle vertex index at {@code index}. */
    public int triangle(int index) {
        return triangles.getAtIndex(GeometryCodec.JAVA_INT, index);
    }

    /** Corner vertex index at {@code index}. */
    public int corner(int index) {
        return corners.getAtIndex(GeometryCodec.JAVA_INT, index);
    }

    /** Corner normal index at {@code index}; negative when the corner carries no normal. */
    public int cornerNormal(int index) {
        return cornerNormals.getAtIndex(GeometryCodec.JAVA_INT, index);
    }
}
