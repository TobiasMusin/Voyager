package io.github.tomusin.voyager.pmi;

import java.util.List;

/**
 * A design group: a named collection of typed attributes.
 * <p>
 * Present only when the PMI Manager element declares version 1 or later. Attribute values are one
 * of three types, so the record keeps all three slots and fills the one its type names.
 *
 * @param nameStringId the group name's index into the PMI string table, or -1
 * @param attributes   the group's attributes, in file order
 */
public record PmiDesignGroup(int nameStringId, List<Attribute> attributes) {

    public PmiDesignGroup {
        attributes = List.copyOf(attributes);
    }

    /**
     * One design group attribute.
     *
     * @param type           1 = integer, 2 = double, 3 = string; anything else carries no value
     * @param integerValue   the value when {@code type} is 1, otherwise null
     * @param doubleValue    the value when {@code type} is 2, otherwise null
     * @param valueStringId  the value's string table index when {@code type} is 3, otherwise null
     * @param labelStringId  the attribute label's string table index, or -1
     * @param descriptionId  the attribute description's string table index, or -1
     */
    public record Attribute(int type, Integer integerValue, Double doubleValue, Integer valueStringId,
            int labelStringId, int descriptionId) {
    }
}
