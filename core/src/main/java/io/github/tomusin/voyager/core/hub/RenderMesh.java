package io.github.tomusin.voyager.core.hub;

/**
 * Decoded mesh data ready to upload to a graphics driver.
 *
 * <p>The arrays belong to the scene and are handed out as-is: the upload path reads them straight
 * into the driver, and copying a tessellation on every access would re-allocate the largest object
 * in the scene several times per frame.</p>
 *
 * <p>{@code normals} holds the normal the file authored for each triangle corner, and so is only
 * populated in the layout where a triangle corner is its own vertex: one position shared by the
 * triangles around a crease cannot carry the two different normals those triangles need. A mesh
 * without them is shaded from the plane of each triangle; see {@link #hasNormals()}.</p>
 */
public record RenderMesh(float[] positions, int[] triangleIndices, float[] normals) {

    public RenderMesh {
        if (normals.length != 0 && normals.length != positions.length) {
            throw new IllegalArgumentException(
                    "Normals and positions have to hold the same number of vertices, got "
                            + normals.length + " and " + positions.length);
        }
    }

    /** A mesh with no authored normals: positions shared between triangles, shaded from their planes. */
    public RenderMesh(float[] positions, int[] triangleIndices) {
        this(positions, triangleIndices, new float[0]);
    }

    public int vertexCount() {
        return positions.length / 3;
    }

    /** True when every triangle corner carries the normal the file authored for it. */
    public boolean hasNormals() {
        return normals.length > 0;
    }
}
