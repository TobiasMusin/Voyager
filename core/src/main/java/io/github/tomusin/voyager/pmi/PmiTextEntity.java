package io.github.tomusin.voyager.pmi;

import java.util.List;

/**
 * One 2D text entity of a PMI entity (PSI 14 Part 1 Figures 118-121). The string itself lives in
 * the PMI string table; {@code stringId} is an index into it, {@code -1} when the entity draws
 * only its polyline geometry.
 *
 * @param stringId             index into the PMI string table, {@code -1} for no string
 * @param fontId               built-in font identifier (spec Table 61)
 * @param textBox              origin x/y, lower-right corner x/y, upper-left corner x/y
 * @param polylineIndices      poly-segment indices; the absolute vertex index is twice the value
 * @param polylineVertexCoords polyline vertices as packed x/y pairs
 */
public record PmiTextEntity(int stringId, int fontId, List<Float> textBox,
                            List<Integer> polylineIndices, List<Float> polylineVertexCoords) {

    public String text(PmiManagerContent content) {
        return content.string(stringId);
    }
}
