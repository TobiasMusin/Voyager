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

    /**
     * The topology a glTF {@code primitive.mode} denotes, or {@code null} when the mode is not one.
     * Modes 2 ({@code LINE_LOOP}) and 7 ({@code UNSIGNED_INT}) are not valid glTF primitives, so a
     * reader meeting them has nothing sensible to draw.
     */
    public static PrimitiveTopology fromGltfMode(int mode) {
        for (PrimitiveTopology topology : values()) {
            if (topology.gltfMode == mode) {
                return topology;
            }
        }
        return null;
    }
}
