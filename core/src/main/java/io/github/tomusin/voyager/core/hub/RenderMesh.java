package io.github.tomusin.voyager.core.hub;

/**
 * Decoded mesh data ready to upload to a graphics driver.
 *
 * <p>The arrays belong to the scene and are handed out as-is: the upload path reads them straight
 * into the driver, and copying a tessellation on every access would re-allocate the largest object
 * in the scene several times per frame.</p>
 */
public record RenderMesh(float[] positions, int[] triangleIndices) {
    public int vertexCount() {
        return positions.length / 3;
    }
}
