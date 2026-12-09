package io.github.tomusin.voyager.core.geometry;

/**
 * How a decoded index stream should be interpreted.
 *
 * <p>The values match the glTF primitive modes, so a renderer can map them straight onto
 * a draw call without a translation table.
 */
public enum PrimitiveTopology {
    POINTS(0),
    LINES(1),
    LINE_STRIP(3),
    TRIANGLES(4),
    TRI_STRIP(5),
    TRI_FAN(6);

    private final int gltfMode;

    PrimitiveTopology(int gltfMode) {
        this.gltfMode = gltfMode;
    }

    /** The glTF {@code primitive.mode} for this topology. */
    public int gltfMode() {
        return gltfMode;
    }
}
