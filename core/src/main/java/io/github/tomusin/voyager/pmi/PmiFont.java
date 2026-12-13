package io.github.tomusin.voyager.pmi;

import java.util.List;

/**
 * A font defined by the PMI Manager element (PSI 14 Part 1 Figure 105): a name, the character set
 * it covers, and the polygon outlines of its glyphs.
 *
 * @param name        font name
 * @param charSet     code points covered by the font
 * @param polygonData glyph outlines, in the same layout as the element's polygon data
 */
public record PmiFont(String name, List<Integer> charSet, PmiPolygonData polygonData) {
}
