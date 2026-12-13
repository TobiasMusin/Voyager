package io.github.tomusin.voyager.pmi;

import java.util.List;

/**
 * A generic PMI annotation entity.
 * <p>
 * This is the payload of an annotation: where it sits (the base data frame), what text it shows,
 * what polylines it draws, and the properties that style it. The type fields at the end say which
 * kind of annotation it is, which is how a viewer knows to draw a note as a note.
 *
 * @param baseData      the entity's frame, text height and symbol flag
 * @param textEntities  the text the entity shows
 * @param polylines     the entity's non-text polyline display data
 * @param properties    the entity's PMI properties, e.g. {@code style = ShadedWithEdges}
 * @param entityTypeNameStringId   string table index of the entity type name, e.g. {@code MVStyle}
 * @param parentTypeNameStringId   string table index of the parent type name, e.g. {@code PMI}
 * @param entityType    the entity type code, see {@link PmiEntityType}
 * @param parentType    the parent type code
 * @param userFlags     per-entity display flags, bit 0 shows the entity flat to the screen
 */
public record PmiGenericEntity(PmiBaseData baseData, List<PmiTextEntity> textEntities,
        PmiPolylineData polylines, List<PmiProperty> properties, int entityTypeNameStringId,
        int parentTypeNameStringId, int entityType, int parentType, int userFlags) {

    public PmiGenericEntity {
        textEntities = List.copyOf(textEntities);
        properties = List.copyOf(properties);
    }

    /** True when bit 0 of the user flags asks for the entity to be drawn flat to the screen. */
    public boolean isFlatToScreen() {
        return (userFlags & 0x0001) != 0;
    }

    /** The named property, or null when the entity does not carry it. */
    public PmiProperty property(String key) {
        for (PmiProperty property : properties) {
            if (key.equals(property.key())) {
                return property;
            }
        }
        return null;
    }
}
