package io.github.tomusin.lodDataRecords;


import org.tinylog.Logger;

import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.datastructures.VecI32;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;

/**
 * Compressed vertex normal array.
 * Uses byte-aligned Int32CDP (not VecU32) to maintain consistent byte offsets with the rest of the pipeline.
 */
public record CompressedVertexNormalArrayRecord(
		int normalCount,
		int numberComponents,
		int quantizationBits,
		VecI32[] binaryVertexNormals,
		VecI32[] deeringNormalCodes,
		VecI32[] expMantNormals,
		long vertexNormalHash,
		int jtEndIndex
		) implements BufferDeserializable {
	
	/** Vertex normal storage scheme (mirrors FerroJT vertex.rs::Scheme). */
	public static final int SCHEME_DEERING = 0;
	public static final int SCHEME_RAW_FLOAT = 1;
	public static final int SCHEME_EXPMANT = 2;
	
	public static CompressedVertexNormalArrayRecord fromByteBuffer(BitByteBuffer buffer, int startIndex) {
		int normalCount = buffer.getInt(startIndex);
		int numberComponents = ReadFromBufferUtils.readUnsignedByte(buffer, startIndex + 4);
		int quantizationBits = ReadFromBufferUtils.readUnsignedByte(buffer, startIndex + 5);
		
		Logger.debug("CompressedVertexNormalArray: normalCount={}, numberComponents={}, quantizationBits={}", 
				normalCount, numberComponents, quantizationBits);
		
		// Sanity check to prevent OOM from wrong offsets
		if (normalCount < 0 || normalCount > 1_000_000 || numberComponents < 0 || numberComponents > 4) {
			Logger.error("CompressedVertexNormalArray: invalid normalCount={} or numberComponents={} at offset {}", 
					normalCount, numberComponents, startIndex);
			return new CompressedVertexNormalArrayRecord(0, 0, 0, null, null, null, 0, startIndex + 6);
		}
		VecI32[] binaryVertexNormals = null;
		VecI32[] deeringNormalCodes = null;
		VecI32[] expMantNormals = null;
		int nextVectorStartIndex = startIndex + 6;
		
		// FerroJT load_compressed_normals:
		//   bits != 0        -> Deering (packed when major>=10 -> 1 package, else 4)
		//   bits == 0, >=10  -> RawFloat (one package per component)
		//   bits == 0, <10   -> ExpMant  (exponent + mantissa per component)
		int scheme;
		if (quantizationBits != 0) {
			scheme = SCHEME_DEERING;
		} else if (buffer.getMajorVersion() >= 10) {
			scheme = SCHEME_RAW_FLOAT;
		} else {
			scheme = SCHEME_EXPMANT;
		}
		
		switch (scheme) {
		case SCHEME_DEERING -> {
			int packageCount = buffer.getMajorVersion() >= 10 ? 1 : 4;
			deeringNormalCodes = new VecI32[packageCount];
			for (int i = 0; i < packageCount; i++) {
				deeringNormalCodes[i] = TopologicallyCompressedRepDataRecord.readInt32CDP(buffer, nextVectorStartIndex);
				nextVectorStartIndex = deeringNormalCodes[i].jtEndIndex();
			}
		}
		case SCHEME_RAW_FLOAT -> {
			binaryVertexNormals = new VecI32[numberComponents];
			for (int i = 0; i < numberComponents; i++) {
				binaryVertexNormals[i] = TopologicallyCompressedRepDataRecord.readInt32CDP(buffer, nextVectorStartIndex);
				nextVectorStartIndex = binaryVertexNormals[i].jtEndIndex();
			}
		}
		case SCHEME_EXPMANT -> {
			expMantNormals = new VecI32[numberComponents * 2];
			for (int i = 0; i < numberComponents * 2; i++) {
				expMantNormals[i] = TopologicallyCompressedRepDataRecord.readInt32CDP(buffer, nextVectorStartIndex);
				nextVectorStartIndex = expMantNormals[i].jtEndIndex();
			}
		}
		}
		long vertexNormalHash = ReadFromBufferUtils.readUnsignedInt(buffer, nextVectorStartIndex);
		return new CompressedVertexNormalArrayRecord(normalCount, numberComponents, quantizationBits, binaryVertexNormals, deeringNormalCodes, expMantNormals, vertexNormalHash, nextVectorStartIndex + 4);
	}
}
