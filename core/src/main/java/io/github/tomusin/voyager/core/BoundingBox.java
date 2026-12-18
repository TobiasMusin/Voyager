package io.github.tomusin.voyager.core;

/**
 * An axis-aligned bounding box in model units.
 *
 * <p>{@link #EMPTY} is a degenerate inverted box: it is a valid value, it contains nothing, and
 * {@link #merge(BoundingBox)} absorbs any real box into it, which is what callers want when they
 * accumulate bounds over a subtree.
 */
public record BoundingBox(float minX, float minY, float minZ,
                          float maxX, float maxY, float maxZ) {

    /** The empty box, used where a file carries no bounds for a node. */
    public static final BoundingBox EMPTY =
            new BoundingBox(Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE,
                    -Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE);

    /** True when the box has real extent, i.e. it was never left empty and is not inverted. */
    public boolean isValid() {
        return minX <= maxX && minY <= maxY && minZ <= maxZ;
    }

    public float centerX() {
        return (minX + maxX) * 0.5f;
    }

    public float centerY() {
        return (minY + maxY) * 0.5f;
    }

    public float centerZ() {
        return (minZ + maxZ) * 0.5f;
    }

    /** Size along x. Zero for an empty box, negative when the box is inverted. */
    public float sizeX() {
        return maxX - minX;
    }

    /** Size along y. Zero for an empty box, negative when the box is inverted. */
    public float sizeY() {
        return maxY - minY;
    }

    /** Size along z. Zero for an empty box, negative when the box is inverted. */
    public float sizeZ() {
        return maxZ - minZ;
    }

    /**
     * The longest side, which is what a camera sizes itself against: the number a scene's extent is
     * measured in. Zero for a box that is a single point, and at or below zero for {@link #EMPTY},
     * which is why callers that need a usable size check {@link #isValid()} first.
     */
    public float extent() {
        return Math.max(sizeX(), Math.max(sizeY(), sizeZ()));
    }

    /** Smallest box containing both boxes. */
    public BoundingBox merge(BoundingBox other) {
        return new BoundingBox(Math.min(minX, other.minX), Math.min(minY, other.minY),
                Math.min(minZ, other.minZ), Math.max(maxX, other.maxX),
                Math.max(maxY, other.maxY), Math.max(maxZ, other.maxZ));
    }

    @Override
    public String toString() {
        return isValid()
                ? "BoundingBox[(" + minX + ", " + minY + ", " + minZ + ") - ("
                        + maxX + ", " + maxY + ", " + maxZ + ")]"
                : "BoundingBox[empty]";
    }
}
