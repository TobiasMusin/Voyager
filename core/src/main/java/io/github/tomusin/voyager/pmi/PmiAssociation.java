package io.github.tomusin.voyager.pmi;

/**
 * A link between an annotation and the geometry it annotates.
 * <p>
 * The source and destination fields are bit-packed: bits 0-23 hold the entity identifier, bits 24-30
 * the entity type, and bit 31 says whether the low bits are a CAD tag index rather than a direct
 * entity reference. {@link #sourceType()} and {@link #destinationType()} unpack them.
 *
 * @param sourceData          packed source entity reference
 * @param sourceOwnerId       string table index of the source's owning entity, or -1
 * @param reasonCode          why the association exists, 0 when unspecified
 * @param destinationData     packed destination entity reference
 * @param destinationOwnerId  string table index of the destination's owning entity, or -1
 */
public record PmiAssociation(long sourceData, int sourceOwnerId, int reasonCode, long destinationData,
        int destinationOwnerId) {

    /** The entity identifier half of a packed reference. */
    public static int entityId(long data) {
        return (int) (data & 0xFFFFFFL);
    }

    /** The entity type half of a packed reference, see {@link PmiEntityType}. */
    public static int entityType(long data) {
        return (int) ((data >>> 24) & 0x7FL);
    }

    /** True when bit 31 marks the reference as a CAD tag index instead of a direct entity id. */
    public static boolean isIndirect(long data) {
        return (data & 0x8000_0000L) != 0;
    }

    public int sourceId() {
        return entityId(sourceData);
    }

    public int sourceType() {
        return entityType(sourceData);
    }

    public int destinationId() {
        return entityId(destinationData);
    }

    public int destinationType() {
        return entityType(destinationData);
    }
}
