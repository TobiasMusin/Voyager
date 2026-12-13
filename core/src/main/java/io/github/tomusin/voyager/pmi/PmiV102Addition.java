package io.github.tomusin.voyager.pmi;

import java.util.List;

/**
 * The JT 10.2 additions for a generic PMI entity (PSI 14 Part 1 Figure 128): per-text display
 * data plus the polyline display data, both selected by the bits of {@code polylineBindings}
 * (spec Table 64).
 *
 * @param entityId        generic entity index this addition belongs to
 * @param texts           display data for the entity's text entities
 * @param polylineBindings bit field saying which polyline attribute vectors are stored
 * @param startAttributes index of the first polyline of each attribute group
 * @param widths          polyline widths, when bit 1 of {@code polylineBindings} is set
 * @param styles          polyline styles, when bit 2 is set (spec Table 65)
 * @param colors          polyline colours as packed components in [0,1], when bits 3 or 4 are set
 */
public record PmiV102Addition(int entityId, List<Text> texts, long polylineBindings,
                              List<Integer> startAttributes, List<Integer> widths,
                              List<Integer> styles, List<Float> colors) {

    /**
     * @param textIndex   index of the 2D text entity this display data overrides
     * @param textBinding bit field saying which of the following fields are stored
     * @param color       text colour as packed components in [0,1]
     * @param spacing     extra inter-character spacing
     */
    public record Text(int textIndex, long textBinding, List<Float> color, float spacing) {
    }
}
