package io.github.tomusin.voyager.pmi;

import java.util.List;

/**
 * The non-text polyline data of a PMI entity (PSI 14 Part 1 Figure 123). Generic PMI entities
 * store their vertices in 3D ({@code threeD} is {@code true}); purely 2D entities pack x/y pairs.
 *
 * @param threeD   whether {@code vertices} holds xyz triples rather than xy pairs
 * @param indices  poly-segment indices into {@code vertices}
 * @param types    polyline type per segment (spec Table 62)
 * @param widths   polyline width per segment
 * @param vertices packed vertex coordinates
 */
public record PmiPolylineData(boolean threeD, List<Integer> indices, List<Integer> types,
                              List<Integer> widths, List<Float> vertices) {

    public boolean isEmpty() {
        return indices.isEmpty() && vertices.isEmpty();
    }
}
