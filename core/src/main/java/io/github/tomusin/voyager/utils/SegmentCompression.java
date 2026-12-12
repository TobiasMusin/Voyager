package io.github.tomusin.voyager.utils;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import org.tinylog.Logger;
import org.tukaani.xz.XZInputStream;

import io.github.tomusin.voyager.segments.DataSegmentType;

/**
 * Reads the compression envelope of a JT segment and produces the payload the
 * element readers work on.
 *
 * <p>A JT segment is {@code GUID (16) | type (4) | length (4)}. The segment
 * types that can hold bulk data add an envelope of
 * {@code compression flag (4) | compressed data length (4) | algorithm (1)}.
 * The declared length counts the algorithm byte, so the packed payload is
 * {@code compressedDataLength - 1} bytes long.</p>
 *
 * <p>Two codecs are in use in the wild: {@code (2, 2)} is DEFLATE, sometimes
 * with a zlib header and sometimes raw, and {@code (3, 3)} is LZMA2 inside one
 * or more concatenated {@code .xz} streams. Anything else is stored plain and
 * runs to the declared end of the segment.</p>
 */
public final class SegmentCompression {

	/** Magic starting an {@code .xz} stream ({@code FD 37 7A 58 5A 00}). */
	private static final byte[] XZ_SIGNATURE = { (byte) 0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00 };

	/**
	 * Largest payload a single segment may expand to. JT only declares the
	 * compressed length, so a bound keeps a damaged file from exhausting memory.
	 */
	private static final int DECOMPRESSED_LIMIT = 256 * 1024 * 1024;

	/** Offset of the envelope behind the start of a segment. */
	private static final int ENVELOPE_OFFSET = 16 + 4 + 4;
	/** Bytes behind the start of a segment where an enveloped payload begins. */
	private static final int ENVELOPED_PAYLOAD_OFFSET = ENVELOPE_OFFSET + 4 + 4 + 1;

	private SegmentCompression() {
	}

	/**
	 * The decompressed (or plain) payload of the segment starting at
	 * {@code segmentStartIndex}, or {@code null} when the segment cannot be read.
	 *
	 * @param buffer          the mapped file, already in the file's byte order
	 * @param segmentStartIndex absolute offset of the segment header
	 * @param segmentLength   declared segment length, including header and envelope
	 * @param segmentType     segment type ID, which decides whether an envelope exists
	 */
	public static byte[] readSegmentPayload(ByteBuffer buffer, int segmentStartIndex, long segmentLength, int segmentType) {
		int fileLength = buffer.limit();
		if (segmentStartIndex < 0 || segmentStartIndex >= fileLength) {
			Logger.warn("Segment at {} is past the end of the file ({} bytes)", segmentStartIndex, fileLength);
			return null;
		}
		if (!DataSegmentType.hasCompressionEnvelope(segmentType)) {
			return takeToDeclaredEnd(buffer, segmentStartIndex + ENVELOPE_OFFSET, segmentLength, ENVELOPE_OFFSET);
		}

		long compressionFlag = ReadFromBufferUtils.readUnsignedInt(buffer, segmentStartIndex + ENVELOPE_OFFSET);
		int compressedDataLength = buffer.getInt(segmentStartIndex + ENVELOPE_OFFSET + 4);
		int compressionAlgorithm = ReadFromBufferUtils.readUnsignedByte(buffer, segmentStartIndex + ENVELOPE_OFFSET + 8);
		Logger.info("CompressionFlag: {}, compressedDataLength: {}, compressionAlgorithm: {}",
				compressionFlag, compressedDataLength, compressionAlgorithm);

		int payloadStart = segmentStartIndex + ENVELOPED_PAYLOAD_OFFSET;
		if (compressionFlag == 0 || compressedDataLength <= 1) {
			return takeToDeclaredEnd(buffer, payloadStart, segmentLength, ENVELOPED_PAYLOAD_OFFSET);
		}

		int packedLength = Math.min(compressedDataLength - 1, fileLength - payloadStart);
		if (packedLength <= 0) {
			Logger.warn("Segment at {} declares {} compressed bytes but none are available",
					segmentStartIndex, compressedDataLength);
			return null;
		}
		byte[] packed = getBytes(buffer, payloadStart, packedLength);

		try {
			if (compressionFlag == 3 && compressionAlgorithm == 3) {
				return decompressXz(packed);
			}
			if (compressionFlag == 2 && compressionAlgorithm == 2) {
				return inflate(packed);
			}
		} catch (IOException e) {
			Logger.error(e, "Failed to decompress the segment at {} ({} bytes packed, flag={} algorithm={})",
					segmentStartIndex, packedLength, compressionFlag, compressionAlgorithm);
			return null;
		}

		// Unknown codec pair: treat the declared payload as plain data.
		Logger.warn("Segment at {} uses an unsupported compression pair ({}, {}), reading it uncompressed",
				segmentStartIndex, compressionFlag, compressionAlgorithm);
		return packed;
	}

	/**
	 * Bytes from {@code payloadStart} up to the declared end of the segment,
	 * clamped to the file.
	 */
	private static byte[] takeToDeclaredEnd(ByteBuffer buffer, int payloadStart, long segmentLength, int envelopeSize) {
		if (payloadStart >= buffer.limit()) {
			return null;
		}
		long declared = segmentLength - envelopeSize;
		if (declared <= 0) {
			declared = buffer.limit() - payloadStart;
		}
		int length = (int) Math.min(declared, buffer.limit() - payloadStart);
		return length <= 0 ? null : getBytes(buffer, payloadStart, length);
	}

	/** {@code true} when {@code data} starts with a zlib header whose check bits are valid. */
	public static boolean isZlibSignature(byte[] data) {
		if (data.length < 2) {
			return false;
		}
		int cmf = data[0] & 0xFF;
		int flg = data[1] & 0xFF;
		return (cmf & 0x0F) == 8 && ((cmf << 8) | flg) % 31 == 0;
	}

	/** Inflate {@code data}, auto detecting a zlib header. */
	public static byte[] inflate(byte[] data) throws IOException {
		Inflater inflater = new Inflater(!isZlibSignature(data));
		try {
			// The whole packed payload is handed over at once: JT declares the exact
			// length, so the stream ends with the data instead of with a buffer refill.
			inflater.setInput(data);
			ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(1024, data.length * 2));
			byte[] block = new byte[8192];
			while (!inflater.finished()) {
				if (inflater.needsInput() || inflater.needsDictionary()) {
					break;
				}
				int written;
				try {
					written = inflater.inflate(block);
				} catch (DataFormatException e) {
					throw new IOException("DEFLATE stream is corrupt", e);
				}
				if (written == 0) {
					break;
				}
				out.write(block, 0, written);
				if (out.size() > DECOMPRESSED_LIMIT) {
					throw new IOException("DEFLATE stream expands past the " + DECOMPRESSED_LIMIT + " byte limit");
				}
			}
			if (out.size() == 0) {
				throw new IOException("inflated segment is empty");
			}
			return out.toByteArray();
		} finally {
			inflater.end();
		}
	}

	/** {@code true} when {@code data} starts with an {@code .xz} stream header. */
	public static boolean isXzSignature(byte[] data) {
		if (data.length < XZ_SIGNATURE.length) {
			return false;
		}
		for (int i = 0; i < XZ_SIGNATURE.length; i++) {
			if (data[i] != XZ_SIGNATURE[i]) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Decompress the {@code .xz} streams stored in {@code data}.
	 *
	 * <p>JT 10.x stores a segment payload as several concatenated {@code .xz}
	 * streams with zero padding between them, so the padding is trimmed and every
	 * stream is appended to the same output.</p>
	 */
	public static byte[] decompressXz(byte[] data) throws IOException {
		int[] streams = findXzStreams(data);
		if (streams.length == 0) {
			throw new IOException("segment has no xz stream header");
		}
		ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(1024, data.length * 4));
		for (int i = 0; i < streams.length; i++) {
			int start = streams[i];
			int end = (i + 1 < streams.length) ? streams[i + 1] : data.length;
			// Padding between a stream footer and the next magic is zero bytes; the
			// footer itself ends with "YZ", so trimming is unambiguous.
			byte[] chunk = trimZeroPadding(Arrays.copyOfRange(data, start, end));
			try (ByteArrayInputStream in = new ByteArrayInputStream(chunk);
			     XZInputStream xz = new XZInputStream(in)) {
				byte[] block = new byte[8192];
				int bytesRead;
				while ((bytesRead = xz.read(block)) != -1) {
					out.write(block, 0, bytesRead);
					if (out.size() > DECOMPRESSED_LIMIT) {
						throw new IOException("xz stream expands past the " + DECOMPRESSED_LIMIT + " byte limit");
					}
				}
			} catch (IOException e) {
				throw new IOException("xz stream at offset " + start + " failed: " + e.getMessage(), e);
			}
		}
		if (out.size() == 0) {
			throw new IOException("decompressed segment is empty");
		}
		return out.toByteArray();
	}

	/** Offsets at which an {@code .xz} stream starts inside {@code data}. */
	private static int[] findXzStreams(byte[] data) {
		int[] found = new int[data.length];
		int count = 0;
		int at = 0;
		while (at + XZ_SIGNATURE.length <= data.length) {
			boolean match = true;
			for (int i = 0; i < XZ_SIGNATURE.length; i++) {
				if (data[at + i] != XZ_SIGNATURE[i]) {
					match = false;
					break;
				}
			}
			if (match) {
				found[count++] = at;
				at += XZ_SIGNATURE.length;
			} else {
				at++;
			}
		}
		return Arrays.copyOf(found, count);
	}

	/**
	 * Drop the zero padding a writer leaves between concatenated streams. The
	 * footer of an {@code .xz} stream does not end in zero, so trimming is
	 * unambiguous.
	 */
	private static byte[] trimZeroPadding(byte[] data) {
		int end = data.length;
		while (end > 0 && data[end - 1] == 0) {
			end--;
		}
		return end == data.length ? data : Arrays.copyOfRange(data, 0, end);
	}

	/**
	 * DEFLATE {@code data} behind a zlib header, the codec pair
	 * {@link #readSegmentPayload} reads as flag 2 / algorithm 2. Producers store the
	 * bulk segments this way, and a payload a writer builds itself has to be
	 * compressed too: an uncompressed logical scene graph runs five to nine times
	 * the stored size of the segment it replaces.
	 *
	 * <p>The zlib wrapper is deliberate. {@link #isZlibSignature} recognises it, so
	 * {@link #inflate} takes the same path it takes for a file read off disk.</p>
	 */
	public static byte[] deflate(byte[] data) {
		Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION);
		try {
			deflater.setInput(data);
			deflater.finish();
			ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(1024, data.length / 2));
			byte[] block = new byte[8192];
			while (!deflater.finished()) {
				int written = deflater.deflate(block);
				if (written == 0) {
					break;
				}
				out.write(block, 0, written);
			}
			return out.toByteArray();
		} finally {
			deflater.end();
		}
	}

	/** Absolute copy of {@code length} bytes at {@code startIndex}, order independent. */
	private static byte[] getBytes(ByteBuffer buffer, int startIndex, int length) {
		ByteBuffer duplicate = buffer.duplicate();
		duplicate.order(buffer.order());
		duplicate.position(startIndex);
		byte[] out = new byte[length];
		duplicate.get(out, 0, length);
		return out;
	}
}
