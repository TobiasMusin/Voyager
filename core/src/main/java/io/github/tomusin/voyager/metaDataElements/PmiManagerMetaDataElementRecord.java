package io.github.tomusin.voyager.metaDataElements;

import java.util.Objects;

import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;
import io.github.tomusin.voyager.utils.ReadNodesFromBufferUtils;

/**
 * PMI Manager Meta Data Element.
 *
 * <p>Only the element envelope is modelled: the declared length, the object type GUID, the base type,
 * the object id and the element version number. Everything behind the version byte is PMI Manager
 * content (properties, associations, user attributes, string table, model views, generic entities,
 * CAD tags, polygon data, design groups, sort orders, association properties and the
 * version&nbsp;&ge;&nbsp;2 additions block). That content is deliberately not decoded here: it spans
 * a dozen interdependent sub-collections plus a compressed CAD-tag bitstream, and its framing is not
 * established well enough to claim a correct decode.
 *
 * <p>Keeping the envelope is what makes the segment addressable. {@link #elementLength()} lets the
 * caller walk to the next logical element and {@link #jtEndIndex()} marks the first content byte after
 * the version, so a consumer that does want the annotations can slice them out of the segment payload
 * and decode them itself. Recognising the element and versioning it, while leaving the body to
 * the application, is also how the format is treated elsewhere in the ecosystem.
 */
public record PmiManagerMetaDataElementRecord(int elementLength, String objectTypeID, int objectBaseType,
		int objectID, int version, int jtEndIndex) implements BufferDeserializable {

	/** Bytes from the start of a logical element header to its first content byte. */
	private static final int HEADER_LENGTH = 25;

	public PmiManagerMetaDataElementRecord {
		Objects.requireNonNull(objectTypeID, "objectTypeID");
	}

	/**
	 * Reads the PMI Manager element envelope. The segment walk has already consumed the element
	 * header, so {@code startIndex} is the first content byte, i.e. the version number.
	 */
	public static PmiManagerMetaDataElementRecord fromByteBuffer(BitByteBuffer buffer, int startIndex) {
		int header = startIndex - HEADER_LENGTH;
		int version = ReadNodesFromBufferUtils.readElementVersion(buffer, startIndex);
		return new PmiManagerMetaDataElementRecord(
				buffer.getInt(header),
				ReadFromBufferUtils.getGUID(buffer, header + 4),
				ReadFromBufferUtils.readUnsignedByte(buffer, header + 20),
				buffer.getInt(header + 21),
				version,
				startIndex + ReadNodesFromBufferUtils.versionWidth(buffer));
	}
}
