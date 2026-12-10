package io.github.tomusin.voyager.core.scene;

import java.util.List;

/**
 * A named drawable: one or more {@link Primitive}s that share a place in the hierarchy.
 *
 * @param index      position in the document's {@code meshes} array
 * @param name       optional document name, may be null
 * @param primitives the drawables, in document order; a mesh with none is legal and empty
 */
public record Mesh(int index, String name, List<Primitive> primitives) {

    public Mesh {
        if (index < 0) throw new IllegalArgumentException("Mesh index must not be negative");
        primitives = primitives == null ? List.of() : List.copyOf(primitives);
    }

    /** Total vertices across all primitives, counting each primitive's position accessor. */
    public int vertexCount() {
        int total = 0;
        for (Primitive primitive : primitives) {
            total += primitive.vertexCount();
        }
        return total;
    }
}
