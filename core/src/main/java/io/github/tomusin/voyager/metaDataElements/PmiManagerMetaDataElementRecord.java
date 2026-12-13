package io.github.tomusin.voyager.metaDataElements;

import java.util.Objects;

import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;
import io.github.tomusin.voyager.utils.ReadNodesFromBufferUtils;

/**
 * PMI Manager Meta Data Element.
 *
 * <p>Only the element envelope is modelled here: the declared length, the object type GUID, the base
 * type, the object id and the element version number. The content behind the version byte is decoded
 * by {@link io.github.tomusin.voyager.pmi.PmiManagerContent}, which walks the properties,
 * associations, user attributes, string table, model views, generic entities, CAD tags, polygon data,
 * design groups, sort orders, association properties and the version&nbsp;&ge;&nbsp;2 additions block.
 *
 * <p>Keeping the envelope separate is what makes the segment addressable. {@link #elementLength()}
 * lets the caller walk to the next logical element and {@link #jtEndIndex()} marks the first content
 * byte after the version, which is where that decoder starts.
 */
public record PmiManagerMetaDataElementRecord(int elementLength, String objectTypeID, int objectBaseType,
		int objectID, int version, int jtEndIndex) implements BufferDeserializable {

	/** Bytes from the start of a logical element header to its first content byte. */
	public static final int HEADER_LENGTH = 25;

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
