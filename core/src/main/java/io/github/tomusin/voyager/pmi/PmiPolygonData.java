package io.github.tomusin.voyager.pmi;

import java.util.List;

/**
 * The PMI polygon data of a PMI Manager element (PSI 14 Part 1 Figure 125). The format stores the
 * per-element vertex counts densely but the bindings and polygon dimensions only for the elements
 * with a non-zero count; this record keeps that sparseness out of the model and pairs each
 * non-zero count with its {@link Element}.
 *
 * @param version    polygon data version number
 * @param numVerts   vertex count per element, zero for an empty element
 * @param elements   the elements with a non-zero vertex count, in file order
 */
public record PmiPolygonData(int version, List<Integer> numVerts, List<Element> elements) {

    public boolean isEmpty() {
        return elements.isEmpty();
    }

    /**
     * @param numVerts       vertices described by this element
     * @param colorBinding   non-zero when per-vertex colours are stored
     * @param normalBinding  non-zero when per-vertex normals are stored
     * @param textureBinding non-zero when per-vertex texture coordinates are stored
     * @param dimension      components per vertex position (2 or 3)
     * @param primTypes      primitive type per primitive (spec Table 57)
     * @param primIndices    first vertex index of each primitive, plus a trailing end marker
     * @param vertIndices    vertex indices of each primitive
     * @param vertices       {@code numVerts * dimension} packed coordinates
     * @param normals        per-vertex xyz when {@code normalBinding} is set
     * @param colors         per-vertex coordinates when {@code colorBinding} is set
     * @param textureCoords  per-vertex uv pairs when {@code textureBinding} is set
     */
    public record Element(int numVerts, int colorBinding, int normalBinding, int textureBinding,
                          int dimension, List<Integer> primTypes, List<Integer> primIndices,
                          List<Integer> vertIndices, List<Float> vertices, List<Float> normals,
                          List<Float> colors, List<Float> textureCoords) {

        public boolean hasColors() {
            return colorBinding != 0;
        }

        public boolean hasNormals() {
            return normalBinding != 0;
        }

        public boolean hasTextureCoords() {
            return textureBinding != 0;
        }
    }
}
