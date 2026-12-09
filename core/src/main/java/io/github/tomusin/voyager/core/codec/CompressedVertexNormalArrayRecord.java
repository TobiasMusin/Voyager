package io.github.tomusin.voyager.core.codec;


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
	
	/** Bit width of the Deering lookup table (FerroJT vertex.rs::TABLE_BITS). */
	private static final int TABLE_BITS = 13;
	private static final int TABLE_SIZE = 1 << TABLE_BITS;
	private static final int TABLE_TAIL = 16;
	/** Largest psi the regular table covers (FerroJT vertex.rs::MAX_PSI). */
	private static final double MAX_PSI = 0.615479709;
	/** Phi values spliced past the end of the regular table (FerroJT vertex.rs::PHI). */
	private static final double[] PHI = {
			0.904837, 0.818731, 0.740818, 0.670320, 0.606531, 0.548812, 0.449329, 0.367879,
			0.22313, 0.135335, 0.090484, 0.163746, 0.222245, 0.268128, 0.303265, 0.329287,
	};
	
	/** The Deering theta/psi lookup table, built on first use. */
	private static final class DeeringTable {
		final double[] thetaSin;
		final double[] thetaCos;
		final double[] psiSin;
		final double[] psiCos;
		
		DeeringTable() {
			int size = TABLE_SIZE + TABLE_TAIL;
			thetaSin = new double[size];
			thetaCos = new double[size];
			psiSin = new double[size];
			psiCos = new double[size];
			for (int index = 0; index <= TABLE_SIZE; index++) {
				double theta = Math.asin(Math.tan(MAX_PSI * (TABLE_SIZE - index) / (double) TABLE_SIZE));
				thetaSin[index] = Math.sin(theta);
				thetaCos[index] = Math.cos(theta);
				double psi = MAX_PSI * index / (double) TABLE_SIZE;
				psiSin[index] = Math.sin(psi);
				psiCos[index] = Math.cos(psi);
			}
			// The reference fills only TABLE_SIZE + 15 regular entries plus the tail,
			// so the last Phi value is never actually stored.
			for (int i = 0; i < TABLE_TAIL - 1; i++) {
				int slot = TABLE_SIZE + 1 + i;
				double theta = Math.asin(Math.tan(PHI[i]));
				thetaSin[slot] = Math.sin(theta);
				thetaCos[slot] = Math.cos(theta);
				psiSin[slot] = Math.sin(PHI[i]);
				psiCos[slot] = Math.cos(PHI[i]);
			}
		}
	}
	
	private static DeeringTable deeringTable;
	
	private static synchronized DeeringTable deeringTable() {
		if (deeringTable == null) {
			deeringTable = new DeeringTable();
		}
		return deeringTable;
	}
	
	/**
	 * Decodes the stored normals into three floats per normal, mirroring
	 * FerroJT's {@code VertexData::decode} for the normal binding.
	 * 
	 * @return {@code float[3][normalCount]} unit-ish normals, or an empty
	 *         {@code float[0][0]} when nothing was stored
	 */
	public float[][] dequantize() {
		if (normalCount <= 0) {
			return new float[0][0];
		}
		int comps = numberComponents > 0 ? numberComponents : 3;
		float[][] data = new float[3][normalCount];
		if (quantizationBits != 0) {
			decodeDeering(data, comps);
		} else if (binaryVertexNormals != null) {
			decodeRawFloat(data, comps);
		} else if (expMantNormals != null) {
			decodeExpMant(data, comps);
		}
		return data;
	}
	
	private void decodeRawFloat(float[][] data, int comps) {
		for (int j = 0; j < comps && j < binaryVertexNormals.length && j < 3; j++) {
			int[] codes = values(binaryVertexNormals[j]);
			for (int i = 0; i < normalCount && i < codes.length; i++) {
				data[j][i] = Float.intBitsToFloat(codes[i]);
			}
		}
	}
	
	private void decodeExpMant(float[][] data, int comps) {
		for (int j = 0; j < comps && j * 2 + 1 < expMantNormals.length && j < 3; j++) {
			int[] exponent = values(expMantNormals[j * 2]);
			int[] mantissa = values(expMantNormals[j * 2 + 1]);
			for (int i = 0; i < normalCount && i < exponent.length && i < mantissa.length; i++) {
				// FerroJT ors the raw mantissa without masking its exponent bits.
				int bits = (exponent[i] << 23) | mantissa[i];
				data[j][i] = Float.intBitsToFloat(bits);
			}
		}
	}
	
	private void decodeDeering(float[][] data, int comps) {
		if (comps != 3 || deeringNormalCodes == null) {
			return;
		}
		if (quantizationBits > TABLE_BITS) {
			Logger.warn("CompressedVertexNormalArray: {} code bits exceed the {} the Deering table provides",
					quantizationBits, TABLE_BITS);
			return;
		}
		int width = quantizationBits;
		int mask = (1 << width) - 1;
		int offset = TABLE_BITS - width;
		DeeringTable table = deeringTable();
		
		boolean packed = deeringNormalCodes.length == 1;
		int[] single = packed ? values(deeringNormalCodes[0]) : null;
		if (packed && single == null) {
			return;
		}
		if (!packed && deeringNormalCodes.length < 4) {
			return;
		}
		int[] sextantPackage = packed ? null : values(deeringNormalCodes[0]);
		int[] octantPackage = packed ? null : values(deeringNormalCodes[1]);
		int[] thetaPackage = packed ? null : values(deeringNormalCodes[2]);
		int[] psiPackage = packed ? null : values(deeringNormalCodes[3]);
		
		for (int i = 0; i < normalCount; i++) {
			long sextant;
			long octant;
			long thetaCode;
			long psiCode;
			if (packed) {
				if (i >= single.length) {
					break;
				}
				long code = single[i] & 0xFFFFFFFFL;
				sextant = (code >> (2L * width + 3)) & 7;
				octant = (code >> (2L * width)) & 7;
				thetaCode = (code >> width) & mask;
				psiCode = code & mask;
			} else {
				if (i >= sextantPackage.length || i >= octantPackage.length
						|| i >= thetaPackage.length || i >= psiPackage.length) {
					break;
				}
				sextant = sextantPackage[i] & 0xFFFFFFFFL;
				octant = octantPackage[i] & 0xFFFFFFFFL;
				thetaCode = thetaPackage[i] & 0xFFFFFFFFL;
				psiCode = psiPackage[i] & 0xFFFFFFFFL;
			}
			
			int thetaIndex = (int) ((thetaCode + (sextant & 1)) << offset);
			int psiIndex = (int) (psiCode << offset);
			double thetaSin = thetaIndex >= 0 && thetaIndex < table.thetaSin.length ? table.thetaSin[thetaIndex] : 0.0;
			double thetaCos = thetaIndex >= 0 && thetaIndex < table.thetaCos.length ? table.thetaCos[thetaIndex] : 0.0;
			double psiSin = psiIndex >= 0 && psiIndex < table.psiSin.length ? table.psiSin[psiIndex] : 0.0;
			double psiCos = psiIndex >= 0 && psiIndex < table.psiCos.length ? table.psiCos[psiIndex] : 0.0;
			
			float x = (float) (psiCos * thetaCos);
			float y = (float) psiSin;
			float z = (float) (psiCos * thetaSin);
			float[] result = switch ((int) sextant) {
			case 1 -> new float[] { z, y, x };
			case 2 -> new float[] { y, z, x };
			case 3 -> new float[] { y, x, z };
			case 4 -> new float[] { z, x, y };
			case 5 -> new float[] { x, z, y };
			default -> new float[] { x, y, z };
			};
			// A clear bit negates the matching axis.
			if ((octant & 4) == 0) {
				result[0] = -result[0];
			}
			if ((octant & 2) == 0) {
				result[1] = -result[1];
			}
			if ((octant & 1) == 0) {
				result[2] = -result[2];
			}
			data[0][i] = result[0];
			data[1][i] = result[1];
			data[2][i] = result[2];
		}
	}
	
	private static int[] values(VecI32 vec) {
		return vec == null || vec.valueArray() == null ? new int[0] : vec.valueArray();
	}
	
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
		// Unlike the coordinate arrays, this payload carries no residual
		// predictor (FerroJT sets Unpack::Null), so the decoded codes are used
		// verbatim.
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
				deeringNormalCodes[i] = TopologicallyCompressedRepDataRecord.readInt32CDP(buffer,
						nextVectorStartIndex, TopologicallyCompressedRepDataRecord.PredictorType.PredNULL);
				nextVectorStartIndex = deeringNormalCodes[i].jtEndIndex();
			}
		}
		case SCHEME_RAW_FLOAT -> {
			binaryVertexNormals = new VecI32[numberComponents];
			for (int i = 0; i < numberComponents; i++) {
				binaryVertexNormals[i] = TopologicallyCompressedRepDataRecord.readInt32CDP(buffer,
						nextVectorStartIndex, TopologicallyCompressedRepDataRecord.PredictorType.PredNULL);
				nextVectorStartIndex = binaryVertexNormals[i].jtEndIndex();
			}
		}
		case SCHEME_EXPMANT -> {
			expMantNormals = new VecI32[numberComponents * 2];
			for (int i = 0; i < numberComponents * 2; i++) {
				expMantNormals[i] = TopologicallyCompressedRepDataRecord.readInt32CDP(buffer,
						nextVectorStartIndex, TopologicallyCompressedRepDataRecord.PredictorType.PredNULL);
				nextVectorStartIndex = expMantNormals[i].jtEndIndex();
			}
		}
		}
		long vertexNormalHash = ReadFromBufferUtils.readUnsignedInt(buffer, nextVectorStartIndex);
		return new CompressedVertexNormalArrayRecord(normalCount, numberComponents, quantizationBits, binaryVertexNormals, deeringNormalCodes, expMantNormals, vertexNormalHash, nextVectorStartIndex + 4);
	}
}
