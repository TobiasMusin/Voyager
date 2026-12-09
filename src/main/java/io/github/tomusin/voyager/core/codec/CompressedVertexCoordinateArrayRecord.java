package io.github.tomusin.voyager.core.codec;

import org.tinylog.Logger;

import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.datastructures.VecI32;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;

public record CompressedVertexCoordinateArrayRecord(
		int uniqueVertexCount,
		int numberComponents,
		PointQuantizerDataRecord pointQuantizerData,
		VecI32[] binaryVertexCoords,
		VecI32[] vertexCoordCords,
		VecI32[] expMantCoords,
		int vertexCoordinateHash,
		int jtEndIndex
		) implements BufferDeserializable {
	
	/** Vertex coordinate storage scheme (mirrors FerroJT vertex.rs::Scheme). */
	public static final int SCHEME_QUANTIZED = 0;
	public static final int SCHEME_RAW_FLOAT = 1;
	public static final int SCHEME_EXPMANT = 2;
	
	public static CompressedVertexCoordinateArrayRecord fromByteBuffer(BitByteBuffer buffer, int startIndex) {
		int uniqueVertexCount = buffer.getInt(startIndex);
		int numberComponents = ReadFromBufferUtils.readUnsignedByte(buffer, startIndex + 4);
		PointQuantizerDataRecord pointQuantizerData = PointQuantizerDataRecord.fromByteBuffer(buffer, startIndex + 5);
		
		// FerroJT load_compressed_coords: the scheme is chosen from the X-axis
		// quantizer bit count, then the major version:
		//   x.bits != 0        -> Quantized (one package per component)
		//   x.bits == 0, >=10  -> RawFloat  (one package per component)
		//   x.bits == 0, <10   -> ExpMant   (exponent + mantissa per component)
		int xBits = pointQuantizerData.xUniformQuantizerData().numberOfBits();
		int scheme;
		if (xBits != 0) {
			scheme = SCHEME_QUANTIZED;
		} else if (buffer.getMajorVersion() >= 10) {
			scheme = SCHEME_RAW_FLOAT;
		} else {
			scheme = SCHEME_EXPMANT;
		}
		
		VecI32[] vertexCoordCords = null;
		VecI32[] binaryVertexCoords = null;
		VecI32[] expMantCoords = null;
		
		int nextOffset = pointQuantizerData.zUniformQuantizerData().jtEndIndex();
		switch (scheme) {
		case SCHEME_QUANTIZED -> {
			vertexCoordCords = new VecI32[numberComponents];
			for (int i = 0; i < numberComponents; i++) {
				vertexCoordCords[i] = TopologicallyCompressedRepDataRecord.readInt32CDP(buffer, nextOffset);
				nextOffset = vertexCoordCords[i].jtEndIndex();
			}
		}
		case SCHEME_RAW_FLOAT -> {
			binaryVertexCoords = new VecI32[numberComponents];
			for (int i = 0; i < numberComponents; i++) {
				binaryVertexCoords[i] = TopologicallyCompressedRepDataRecord.readInt32CDP(buffer, nextOffset);
				nextOffset = binaryVertexCoords[i].jtEndIndex();
			}
		}
		case SCHEME_EXPMANT -> {
			// package_count(ExpMant) = components * 2 (exponent then mantissa per axis).
			expMantCoords = new VecI32[numberComponents * 2];
			for (int i = 0; i < numberComponents * 2; i++) {
				expMantCoords[i] = TopologicallyCompressedRepDataRecord.readInt32CDP(buffer, nextOffset);
				nextOffset = expMantCoords[i].jtEndIndex();
			}
		}
		}
		int vertexCoordinateHash = buffer.getInt(nextOffset);
		return new CompressedVertexCoordinateArrayRecord(uniqueVertexCount, numberComponents, pointQuantizerData, binaryVertexCoords, vertexCoordCords, expMantCoords, vertexCoordinateHash, nextOffset + 4);
	}
	
	/**
	 * Dequantizes the vertex coordinate codes back to float coordinates.
	 * Returns a float[numberComponents][uniqueVertexCount] array with the actual coordinate values.
	 * For quantized data: value = min + code * (max - min) / (2^bits - 1)
	 * For binary data: reinterprets the stored I32 values as IEEE 754 floats.
	 */
	public float[][] dequantize() {
		float[][] result = new float[numberComponents][];
		
		UniformQuantizerDataRecord[] quantizers = {
			pointQuantizerData.xUniformQuantizerData(),
			pointQuantizerData.yUniformQuantizerData(),
			pointQuantizerData.zUniformQuantizerData()
		};
		
		for (int c = 0; c < numberComponents; c++) {
			UniformQuantizerDataRecord q = quantizers[c];
			
			if (vertexCoordCords != null) {
				// Quantized path
				int[] codes = vertexCoordCords[c].valueArray();
				result[c] = new float[codes.length];
				// FerroJT vertex.rs (Scheme::Quantized): the divisor is 2^bits (not
				// 2^bits-1), and each code is shifted by half a cell so it lands in the
				// middle of its quantization interval:
				//   value = min + (code - 0.5) * (max - min) / maxCode
				// with maxCode = bits < 32 ? (1 << bits) : 4294967295.0
				double min = q.min();
				double max = q.max();
				int bits = q.numberOfBits();
				double maxCode = bits < 32 ? (double) (1L << bits) : 4294967295.0;
				double multiplier = (max - min) / maxCode;
				for (int i = 0; i < codes.length; i++) {
					result[c][i] = (float) (min + ((codes[i] & 0xFFFFFFFFL) - 0.5) * multiplier);
				}
			} else if (binaryVertexCoords != null) {
				// Binary (unquantized) path - codes are IEEE 754 float bits
				int[] codes = binaryVertexCoords[c].valueArray();
				result[c] = new float[codes.length];
				for (int i = 0; i < codes.length; i++) {
					result[c][i] = Float.intBitsToFloat(codes[i]);
				}
			} else if (expMantCoords != null) {
				// FerroJT Scheme::ExpMant: each axis has an exponent package and a
				// mantissa package; the float bits are (exponent << 23) | mantissa.
				int[] exponent = expMantCoords[c * 2].valueArray();
				int[] mantissa = expMantCoords[c * 2 + 1].valueArray();
				int n = Math.min(exponent.length, mantissa.length);
				result[c] = new float[n];
				for (int i = 0; i < n; i++) {
					int bits = (exponent[i] << 23) | (mantissa[i] & 0x7FFFFF);
					result[c][i] = Float.intBitsToFloat(bits);
				}
			}
		}
		return result;
	}
}