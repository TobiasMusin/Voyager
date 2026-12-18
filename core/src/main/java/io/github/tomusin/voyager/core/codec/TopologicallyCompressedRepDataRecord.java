package io.github.tomusin.voyager.core.codec;

import java.util.Arrays;

import org.tinylog.Logger;

import io.github.tomusin.voyager.datastructures.BufferDeserializable;
import io.github.tomusin.voyager.datastructures.VecI32;
import io.github.tomusin.voyager.datastructures.VecU32;
import io.github.tomusin.voyager.utils.BitByteBuffer;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;

// Page 97, Figure 92
public record TopologicallyCompressedRepDataRecord(VecI32[] faceDegrees, VecI32 vertexValences, VecI32 vertexGroups,
		VecI32 vertexFlags, VecI32[] faceAttributeMasks, VecI32 faceAttributeMask8, VecI32 masksExtra,
		VecU32 highDegreeFaceAttributeMasks,
		VecI32 splitFaceSyms, VecI32 splitFacePositions, long compositeHash,
		TopologicallyCompressedVertexRecordsRecord topologicallyCompressedVertexRecords)
		implements BufferDeserializable {

	static int bitsizeSigned(int x) {
		x ^= (x >> 31); // make positive
		return 33 - Integer.numberOfLeadingZeros(x);
	}
	
	static int bitsize(int value) {
	    if (value == 0) return 0;
	    return 32 - Integer.numberOfLeadingZeros(value);
	}

	/**
	 * Size of the move-to-front window. Mirrors FerroJT's {@code MTF_WINDOW}.
	 * The window holds the {@code MTF_WINDOW} most recent values; a slot outside
	 * the current window is an escape that pulls the next stored value.
	 */
	static final int MTF_WINDOW = 16;

	/**
	 * Decodes a move-to-front stream. Mirrors FerroJT's
	 * {@code decode_move_to_front(slots, escapes)}: each {@code slot} indexes the
	 * current window (a negative or out-of-range slot is an escape that consumes
	 * the next value from {@code escapes}); the chosen value is moved to the front
	 * and the window is truncated to {@link #MTF_WINDOW}.
	 */
	private static int[] decodeMoveToFront(int[] slots, int[] escapes) {
		java.util.ArrayList<Integer> window = new java.util.ArrayList<>(MTF_WINDOW);
		int[] out = new int[slots.length];
		int escapeIndex = 0;
		for (int i = 0; i < slots.length; i++) {
			int slot = slots[i];
			int value;
			if (slot >= 0 && slot < window.size()) {
				value = window.remove(slot);
			} else {
				value = escapeIndex < escapes.length ? escapes[escapeIndex++] : 0;
			}
			window.add(0, value);
			if (window.size() > MTF_WINDOW) {
				window.remove(window.size() - 1);
			}
			out[i] = value;
		}
		return out;
	}
	
	/**
	 * Predictor types used for residual unpacking.
	 * Reference: codecDriverClass.cpp lines 17-22
	 */
	enum PredictorType {
		PredLag1,   // (0) Predicts as last value, uses subtraction/addition
		PredXor1,   // (1) Predicts as last value, uses XOR
		PredNULL    // (2) No prediction
	}
	
	/**
	 * Unpacks residuals into actual values using lag-1 prediction.
	 * 
	 * Reference: codecDriverClass.cpp - unpackResiduals() method (lines 37-64)
	 * 
	 * The codec decoding produces residuals (differences from predicted values).
	 * This method reconstructs the actual values by:
	 * 1. Using first 4 values as primers (raw values, no prediction)
	 * 2. For values 5+: reconstructing as (residual + predicted_value)
	 * 3. Predicted value = previous value (lag-1 prediction)
	 * 
	 * @param residuals Array of residual values from codec
	 * @param predictorType Type of prediction to apply
	 */
	private static void unpackResiduals(int[] residuals, PredictorType predictorType) {
		if (predictorType == PredictorType.PredNULL) {
			return;
		}
		final int len = residuals.length;
		for (int i = 4; i < len; i++) {
			int predicted = residuals[i - 1];
			if (predictorType == PredictorType.PredXor1) {
				residuals[i] = residuals[i] ^ predicted;
			} else {
				residuals[i] = residuals[i] + predicted;
			}
		}
	}

	/**
	 * Reads a CDP (Compressed Data Package) encoded Int32 vector from the buffer.
	 * 
	 * CDP Format (validated against C++ reference implementation):
	 * - Bits 0-31: Value count (I32) - number of int32 values encoded
	 * - Bits 32-39: CODEC type (U8) - which codec was used
	 * - Bits 40-71: Code text length (I32) - number of bits in encoded data
	 * - Bits 72+: Encoded data (codec-specific)
	 * 
	 * @param buffer The bit-level buffer to read from
	 * @param startIndex Bit offset to start reading (must be exact bit position)
	 * @return VecI32 with decoded values and jtEndIndex as exact bit position (not aligned)
	 */
	static VecI32 readInt32CDP(BitByteBuffer buffer, int startIndex) {
		return readInt32CDP(buffer, startIndex, 0, false, PredictorType.PredLag1);
	}
	
	static VecI32 readInt32CDP(BitByteBuffer buffer, int startIndex, PredictorType predictorType) {
		return readInt32CDP(buffer, startIndex, 0, false, predictorType);
	}
	
	private static VecI32 readInt32CDP(BitByteBuffer buffer, int startIndex, int recursionDepth, boolean isOobCall) {
		return readInt32CDP(buffer, startIndex, recursionDepth, isOobCall, PredictorType.PredLag1);
	}
	
	private static VecI32 readInt32CDP(BitByteBuffer buffer, int startIndex, int recursionDepth, boolean isOobCall, PredictorType predictorType) {
		if (recursionDepth > 8) {
			Logger.error("readInt32CDP: Max recursion depth (8) exceeded at offset {}", startIndex);
			return new VecI32(0, new int[0], startIndex);
		}
		// ========== CDP FORMAT (Byte-aligned) ==========
		// Different codecs have DIFFERENT header structures!
		// 
		// Standard Format (Types 0, 1, 3):
		//   Bytes 0-3:   valueCount (I32)
		//   Byte 4:      codecType (U8)
		//   Bytes 5-8:   codeTextLength (I32)
		//   Bytes 9+:    Encoded data
		//
		// Chopper Format (Type 4):
		//   Bytes 0-3:   valueCount (I32)
		//   Byte 4:      codecType (U8) = 4
		//   Byte 5:      chopBits (U8)
		//   Bytes 6-9:   valueBias (I32)
		//   Byte 10:     valueSpanBits (U8)
		//   Bytes 11+:   Int32CDP (Chopped MSB Data)
		//   Then:        Int32CDP (Chopped LSB Data)
		
		// An empty CDP contains only its four-byte value count.
		if (startIndex < 0 || startIndex + Integer.BYTES > buffer.capacity()) {
			Logger.error("readInt32CDP: startIndex {} is out of bounds (buffer capacity {})", 
			            startIndex, buffer.capacity());
			return new VecI32(0, new int[0], startIndex);
		}
		
		int valueCount = buffer.getInt(startIndex);
		if (valueCount == 0) {
			return new VecI32(0, new int[0], startIndex + Integer.BYTES);
		}
		if (startIndex + 5 > buffer.capacity()) {
			Logger.error("readInt32CDP: startIndex {} has no codec byte (buffer capacity {})",
					startIndex, buffer.capacity());
			return new VecI32(0, new int[0], startIndex + Integer.BYTES);
		}
		int codecType = buffer.get(startIndex + 4) & 0xFF;

		if (codecType != 4 && codecType != 5 && startIndex + 9 > buffer.capacity()) {
			Logger.error("readInt32CDP: startIndex {} needs 9 bytes but only {} available", 
			            startIndex, buffer.capacity() - startIndex);
			return new VecI32(0, new int[0], startIndex);
		}
		
		if (codecType == 4 && startIndex + 11 > buffer.capacity()) {
			Logger.error("readInt32CDP: Chopper codec at {} needs 11 bytes but only {} available", 
			            startIndex, buffer.capacity() - startIndex);
			return new VecI32(0, new int[0], startIndex);
		}
		
		int codeTextLengthBits = 0;
		int endByte = startIndex + 9;
		
		if (codecType == 5) {
			// ========== MOVE-TO-FRONT CODEC ==========
			// FerroJT load2: values = load2 (the escaped values), offsets = load2
			// (one window slot per output value). Both sub-packages are decoded with
			// Unpack::Null (no lag-1 residual accumulation), so they are read as OOB
			// calls here. The output count is the offsets package's count.
			VecI32 escapedValues = readInt32CDP(buffer, startIndex + 5, recursionDepth + 1, true);
			VecI32 windowOffsets = readInt32CDP(buffer, escapedValues.jtEndIndex(), recursionDepth + 1, true);

			int outCount = windowOffsets.count();
			if (outCount != valueCount) {
				Logger.error("MtF codec at byte {} expected {} values but offsets package has {}",
						startIndex, valueCount, outCount);
			}
			int[] decodedData = decodeMoveToFront(windowOffsets.valueArray(), escapedValues.valueArray());
			// FerroJT: after decode_move_to_front the OUTER package's unpack is still
			// applied (coords use Unpack::Lag1). Sub-packages are Null, but the result
			// of this package is a residual stream relative to the caller's predictor.
			if (!isOobCall) {
				unpackResiduals(decodedData, predictorType);
			}
			return new VecI32(outCount, decodedData, windowOffsets.jtEndIndex());
		} else if (codecType == 4) {
			// ========== CHOPPER CODEC HEADER ==========
			int chopBits = buffer.get(startIndex + 5) & 0xFF;
			if (chopBits == 0) {
				// FerroJT load2: a chop of 0 means this is NOT a chopper at all but a
				// nested package starting right after the chop byte. Recurse into it.
				return readInt32CDP(buffer, startIndex + 6, recursionDepth + 1, isOobCall, predictorType);
			}
			int valueBias = buffer.getInt(startIndex + 6);
			int valueSpanBits = buffer.get(startIndex + 10) & 0xFF;
			int shift = valueSpanBits - chopBits;
			if (chopBits > 31 || shift < 0 || shift > 31) {
				Logger.error("Chopper codec at {} has invalid chopBits={} or valueSpanBits={}",
						startIndex, chopBits, valueSpanBits);
				return new VecI32(0, new int[0], startIndex + 11);
			}
			// FerroJT: the chopped MSB and LSB sub-packages are decoded with
			// Unpack::Null (no residual accumulation of their own); the caller's
			// predictor (Lag1 for coordinate arrays) is applied to the MERGED
			// result afterwards. So both sub-packages are read as OOB calls.
			VecI32 msbData = readInt32CDP(buffer, startIndex + 11, recursionDepth + 1, true);
			int lsbStartByte = msbData.jtEndIndex();
			VecI32 lsbData = readInt32CDP(buffer, lsbStartByte, recursionDepth + 1, true);
			int chopperEndByte = lsbData.jtEndIndex();
			
			if (msbData.count() != valueCount || lsbData.count() != valueCount) {
				Logger.error("Chopper codec at {} expected {} values but decoded MSB={} and LSB={}",
						startIndex, valueCount, msbData.count(), lsbData.count());
				return new VecI32(0, new int[0], chopperEndByte);
			}

			int[] mergedData = new int[valueCount];
			for (int index = 0; index < valueCount; index++) {
				mergedData[index] = valueBias + (msbData.valueArray()[index] << shift)
						+ lsbData.valueArray()[index];
			}
			// Apply the caller's predictor to the merged stream (FerroJT:
			// unpack.apply on the chopper result, not on the sub-packages).
			if (!isOobCall) {
				unpackResiduals(mergedData, predictorType);
			}
			
			return new VecI32(valueCount, mergedData, chopperEndByte);
		} else {
			// ========== STANDARD HEADER (Types 0, 1, 3) ==========
			codeTextLengthBits = buffer.getInt(startIndex + 5);
			
			Logger.trace("CDP HDR at byte {}: valueCount={}, codecType={}, codeTextLengthBits={}", 
			           startIndex, valueCount, codecType, codeTextLengthBits);
			
			int codeTextWordBytes = ((codeTextLengthBits + 31) / 32) * 4;
			endByte = startIndex + 9 + codeTextWordBytes;
		}
		
		// Validate valueCount and codecType first â€” these are read before codeTextLengthBits,
		// so returning startIndex+5 (count+type) is the tightest safe recovery offset.
		if (valueCount < 0 || valueCount > 1000000) {
			Logger.error("CDP VALIDATION ERROR at byte {}: invalid valueCount={}", startIndex, valueCount);
			return new VecI32(0, new int[0], startIndex + 5);
		}
			
		if (codecType < 0 || codecType > 5) {
			Logger.error("CDP VALIDATION ERROR at byte {}: invalid codecType={}", startIndex, codecType);
			return new VecI32(0, new int[0], startIndex + 5);
		}

		if (codeTextLengthBits > buffer.capacity() * 8) {
			Logger.error("CDP VALIDATION ERROR at byte {}: codeTextLengthBits {} exceeds buffer capacity", 
			            startIndex, codeTextLengthBits);
			return new VecI32(0, new int[0], startIndex + 9);
		}
			
		if (codecType == 0 && codeTextLengthBits != valueCount * 32) {
			Logger.error("CDP VALIDATION ERROR at byte {}: NULL codec requires codeTextLengthBits={} but got {}", 
			            startIndex, valueCount * 32, codeTextLengthBits);
			return new VecI32(0, new int[0], startIndex + 9);
		}
			
		if (codeTextLengthBits < 0) {
			Logger.warn("CDP at byte {}: negative codeTextLengthBits={}, treating as 0", startIndex, codeTextLengthBits);
			codeTextLengthBits = 0;
		}
			
		// ========== CODEC DISPATCH ==========
		int cdpHeaderBytes = 9;
		int encodedDataStartByte = startIndex + cdpHeaderBytes;
		int encodedDataStartBit = encodedDataStartByte * 8;
		int codeTextWordBytes = ((codeTextLengthBits + 31) / 32) * 4;
		endByte = encodedDataStartByte + codeTextWordBytes;
			
		int[] decodedValues = new int[(int) valueCount];
		boolean codecImplemented = true;
		
		// ========== CODEC DISPATCH (SWITCH) ==========
		switch (codecType) {
		case 0 -> decodeNullCodec(buffer, encodedDataStartBit, codeTextLengthBits, 
		                            decodedValues, (int) valueCount);
		case 1 -> decodeBitlengthCodec(buffer, encodedDataStartBit, codeTextLengthBits,
		                                decodedValues, (int) valueCount,
		                                buffer.getMajorVersion() >= 10);
		case 3 -> {
			int probCtxStartBit = endByte * 8;
			Int32ProbabilityContextRecord ctx = Int32ProbabilityContextRecord.fromBitBuffer(buffer, probCtxStartBit);
			int probCtxEndByte = (ctx.jtEndBitIndex() + 7) / 8;
			// FerroJT cdp.rs: has_escape = !is_v10 || contexts[0].has_escape().
			// For JT < 10 (mark 2 tables) an out-of-band package is ALWAYS present.
			boolean tableHasEscape = ctx.entries() != null
					&& ctx.entries().stream().anyMatch(Int32ProbabilityContextTableEntryRecord::isEscapeSymbol);
			boolean hasEscape = buffer.getMajorVersion() < 10 || tableHasEscape;
			int[] oobValues = null;
			if (hasEscape) {
				VecI32 oobCdp = readInt32CDP(buffer, probCtxEndByte, recursionDepth + 1, true);
				oobValues = oobCdp.valueArray();
				endByte = oobCdp.jtEndIndex();
			} else {
				endByte = probCtxEndByte;
			}

			decodeArithmeticCodecWithContext(buffer, encodedDataStartBit, codeTextLengthBits,
					decodedValues, (int) valueCount, ctx, oobValues);
		}
		case 2 -> {
			Logger.warn("CODEC 2 (Illegal) not implemented");
			codecImplemented = false;
		}
		case 4 -> {
			Logger.warn("CODEC 4 (Chopper) should have been handled in header parsing!");
			codecImplemented = false;
		}
		case 5 -> {
			Logger.error("CODEC 5 (MtF) should have been handled in header parsing!");
			codecImplemented = false;
		}
		default -> {
			Logger.error("Unknown CODEC type: {}", codecType);
			codecImplemented = false;
		}
		}
			
		// ========== RESIDUAL UNPACKING ==========
		// OOB CDPs carry raw residuals that will be accumulated by the parent
		// sequence's unpackResiduals â€” do NOT accumulate them independently.
		if (codecImplemented && valueCount > 0 && !isOobCall) {
			unpackResiduals(decodedValues, predictorType);
		}

		if (!isOobCall && codecType == 3) {
			// Already handled above - skip
		}
			
		return new VecI32((int) valueCount, decodedValues, endByte);
	}

	/**
	 * Decodes Null CODEC (codec type 0) - Reference: Arithmetic.cpp, nullCodec pattern
	 * In Null CODEC, values are stored completely unencoded as raw 32-bit signed integers.
	 * This is used when compression would be ineffective.
	 */
	private static void decodeNullCodec(BitByteBuffer buffer, int startBit, int lengthBits,
	                                     int[] outValues, int valueCount) {
		Logger.trace("Decoding Null CODEC: {} values, {} bits encoded data", valueCount, lengthBits);
		
		// Null codec stores raw 32-bit signed integers as LE words in code text.
		// Use buffer.getInt() which reads LE (matching the ByteBuffer's byte order).
		int startByte = startBit / 8;
		for (int i = 0; i < valueCount; i++) {
			outValues[i] = buffer.getInt(startByte + i * 4);
		}
	}
	
	/**
	 * Decodes Bitlength CODEC (codec type 1) - Reference: Bitlength.cpp (lines 13-200+)
	 * 
	 * Bitlength codec uses variable-width integer encoding based on the value range.
	 * Algorithm:
	 * 1. If range is small: use fixed-width encoding for all values
	 * 2. If range is large: use variable-width fields with adaptive field width
	 * 
	 * Values are encoded relative to a mean value to reduce bit requirements.
	 */
	/**
	 * Decodes Bitlength CODEC (codec type 1) for a MARK 2 package.
	 *
	 * Mirrors FerroJT's {@code codecs::bitlength2}. The topologically-compressed
	 * shape LOD reads every integer package with {@code load2}, so codec type 1
	 * here is always the mark 2 bitlength codec (never the mark 1 variant). The
	 * JT 10.x nibbler framing is selected by {@code isV10}.
	 */
	private static void decodeBitlengthCodec(BitByteBuffer buffer, int startBit, int lengthBits,
	                                          int[] outValues, int valueCount, boolean isV10) {
		if (valueCount <= 0 || valueCount > 1000000) {
			Logger.error("Bitlength CODEC: Invalid valueCount {}", valueCount);
			return;
		}

		try {
			int startByte = startBit / 8;
			CodeTextBitReader reader = new CodeTextBitReader(buffer, startByte, lengthBits);

			if (isV10) {
				decodeBitlength2V10(reader, outValues, valueCount);
			} else if (reader.readBit() != 0) {
				decodeBitlength2Variable(reader, outValues, valueCount);
			} else {
				decodeBitlength2Fixed(reader, outValues, valueCount);
			}
		} catch (Exception e) {
			Logger.error("Bitlength CODEC decoding failed: {}", e.getMessage());
		}
	}

	/** JT 10.x mark 2 bitlength (FerroJT bitlength2_v10). */
	private static void decodeBitlength2V10(CodeTextBitReader reader, int[] out, int count) {
		if (reader.readBit() == 0) {
			int min = reader.nibblerGetSigned();
			int max = reader.nibblerGetSigned();
			int span = max - min;
			int width = 0;
			while (span != 0) {
				width++;
				span >>>= 1;
			}
			for (int i = 0; i < count; i++) {
				int residual = width == 0 ? 0 : reader.readBits(width);
				out[i] = residual + min;
			}
			return;
		}

		int mean = reader.nibblerGetSigned();
		int fieldWidth = 0;
		int produced = 0;
		while (produced < count) {
			int change;
			do {
				change = reader.readSignedBits(4);
				fieldWidth += change;
			} while (change == -8 || change == 7);
			int runLen = reader.readBits(4);
			int runEnd = Math.min(produced + runLen, count);
			if (fieldWidth < 0) {
				throw new IllegalArgumentException("bitlength2 (v10): field width went negative (" + fieldWidth + ")");
			}
			while (produced < runEnd) {
				int residual = fieldWidth == 0 ? 0 : reader.readSignedBits(fieldWidth);
				out[produced++] = residual + mean;
			}
		}
	}

	/** Pre-JT 10.x mark 2 bitlength, fixed-width format (FerroJT bitlength2_fixed). */
	private static void decodeBitlength2Fixed(CodeTextBitReader reader, int[] out, int count) {
		int minBits = reader.readBits(6);
		int maxBits = reader.readBits(6);
		if (minBits > 32 || maxBits > 32) {
			throw new IllegalArgumentException("bitlength2: symbol widths " + minBits + "/" + maxBits + " exceed 32 bits");
		}
		int min = reader.readSignedBits(minBits);
		int max = reader.readSignedBits(maxBits);
		int range = max - min;
		if (range <= 0) {
			Arrays.fill(out, 0, count, min);
			return;
		}
		int fieldWidth = 1;
		int rest = range >> 1;
		while (rest != 0) {
			fieldWidth++;
			rest >>= 1;
		}
		for (int i = 0; i < count; i++) {
			int residual = reader.readBits(fieldWidth);
			out[i] = residual + min;
		}
	}

	/** Pre-JT 10.x mark 2 bitlength, variable-width format (FerroJT bitlength2_variable). */
	private static void decodeBitlength2Variable(CodeTextBitReader reader, int[] out, int count) {
		int mean = reader.readSignedBits(32);
		int changeBits = reader.readBits(3);
		int runBits = reader.readBits(3);
		if (changeBits == 0 || runBits == 0) {
			throw new IllegalArgumentException("bitlength2: control widths " + changeBits + "/" + runBits + " must not be zero");
		}
		int half = 1 << (changeBits - 1);
		int maxDecrease = -half;
		int maxIncrease = half - 1;

		int fieldWidth = 0;
		int produced = 0;
		while (produced < count) {
			int change;
			do {
				change = reader.readSignedBits(changeBits);
				fieldWidth += change;
			} while (change == maxDecrease || change == maxIncrease);
			int runLen = reader.readBits(runBits);
			int runEnd = produced + runLen;
			if (fieldWidth < 0) {
				throw new IllegalArgumentException("bitlength2: field width went negative (" + fieldWidth + ")");
			}
			while (produced < runEnd && produced < count) {
				out[produced++] = fieldWidth == 0 ? mean : reader.readSignedBits(fieldWidth) + mean;
			}
		}
	}
	
	/**
	 * Decodes Arithmetic CODEC (codec type 3) - Reference: Arithmetic.cpp (lines 155-230)
	 * 
	 * Arithmetic coding encodes a stream of values as a single fractional number.
	 * Decoding is the inverse process: extract values sequentially from the bit stream.
	 * 
	 * NOTE: Full arithmetic decoding requires a probability context that defines
	 * symbol probabilities. This simplified version uses uniform probabilities.
	 * For production use, implement proper probability context from C++ reference.
	 */
	private static void decodeArithmeticCodec(BitByteBuffer buffer, int startBit, int lengthBits,
	                                           int[] outValues, int valueCount) {
		if (valueCount == 0) return;

		ArithmeticBitReader reader = new ArithmeticBitReader(buffer, startBit, lengthBits);
		
		for (int i = 0; i < valueCount; i++) {
			outValues[i] = reader.decodeSymbol();
		}
	}
	
	private static void decodeArithmeticCodecWithContext(BitByteBuffer buffer, int startBit, int lengthBits,
	                                                      int[] outValues, int valueCount,
	                                                      Int32ProbabilityContextRecord ctx,
	                                                      int[] oobValues) {
		if (valueCount == 0 || ctx.entries() == null || ctx.entries().isEmpty()) return;
		
		var entries = ctx.entries();
		int numSymbols = entries.size();
		int[] cumFreq = new int[numSymbols + 1];
		int[] symbolValues = new int[numSymbols];
		boolean[] isEscape = new boolean[numSymbols];
		
		cumFreq[0] = 0;
		for (int i = 0; i < numSymbols; i++) {
			var entry = entries.get(i);
			symbolValues[i] = entry.associatedValue() + ctx.minValue();
			isEscape[i] = entry.isEscapeSymbol();
			cumFreq[i + 1] = cumFreq[i] + entry.occurrenceCount();
		}
		int totalFreq = cumFreq[numSymbols];
		
		if (totalFreq == 0) {
			Logger.error("Arithmetic codec: totalFreq is 0, cannot decode");
			return;
		}
		
		// Ported from the I3S reference arithmetic decoder (as implemented by
		// FerroJT codecs.rs::arithmetic). This is a *carryless* coder with
		// variable multi-bit renormalisation shifts â€” NOT the textbook
		// one-bit E1/E2/E3 loop. All range/target arithmetic is done on
		// 32-bit unsigned (wrapping) values, matching the reference's
		// u32 promotions; low/high/code are kept as 16-bit values.
		final int MASK = 0xFFFF;

		int startByte = startBit / 8;
		CodeTextBitReader ctReader = lengthBits > 0
				? new CodeTextBitReader(buffer, startByte, lengthBits)
				: null;

		int code = (ctReader != null ? ctReader.readBits(16) : 0) & MASK;
		int low = 0;
		int high = MASK;

		int oobIndex = 0;

		for (int v = 0; v < valueCount; v++) {
			// range = (high - low + 1) as u32 (positive here since high>=low).
			int range = (high - low + 1) & 0xFFFFFFFF;

			// target = ((code - low + 1) as u32).wrapping_mul(total).wrapping_sub(1) / range
			int targetNumerator = ((code - low + 1) * totalFreq - 1);
			int target = Integer.divideUnsigned(targetNumerator, range);

			// Symbol lookup: cumulative occurrences, unsigned comparison.
			int position = 0;
			int symbolHigh = cumFreq[1];
			while (Integer.compareUnsigned(symbolHigh, target) <= 0) {
				position++;
				if (position >= numSymbols) {
					position = numSymbols - 1;
					break;
				}
				symbolHigh = (symbolHigh + cumFreq[position + 1] - cumFreq[position]);
			}
			int symbolLow = symbolHigh - (cumFreq[position + 1] - cumFreq[position]);

			if (isEscape[position]) {
				if (oobValues != null && oobIndex < oobValues.length) {
					outValues[v] = oobValues[oobIndex++];
				} else {
					outValues[v] = 0;
				}
			} else {
				outValues[v] = symbolValues[position];
			}

			// high = (low + (range*symbolHigh)/total - 1) as u16
			// low  = (low + (range*symbolLow)/total) as u16
			int highAdd = Integer.divideUnsigned(range * symbolHigh, totalFreq);
			int lowAdd = Integer.divideUnsigned(range * symbolLow, totalFreq);
			high = (low + highAdd - 1) & MASK;
			low = (low + lowAdd) & MASK;

			// Renormalise: shift out the leading bits the bounds agree on.
			int mask = high ^ low;
			if ((mask & 0x8000) == 0) {
				int shift = 1;
				int probe = ~mask;
				while ((probe & 0x4000) != 0) {
					probe <<= 1;
					shift++;
				}
				low = (low << shift) & MASK;
				high = (((high ^ MASK) << shift) & MASK) ^ MASK;
				code = ((code << shift) | (ctReader != null ? ctReader.readBits(shift) : 0)) & MASK;
			}

			// Shift out the second leading bit when the bounds straddle it.
			if ((high & 0x4000) == 0 && (low & 0x4000) != 0) {
				int shift = 1;
				int probe = 0x2000;
				while ((high & probe) == 0 && (low & probe) != 0) {
					probe >>= 1;
					shift++;
				}
				low = (low << shift) & MASK;
				high = (((high ^ MASK) << shift) & MASK) ^ MASK;
				code = ((code << shift) | (ctReader != null ? ctReader.readBits(shift) : 0)) & MASK;
				low &= 0x7FFF;
				high |= 0x8000;
				code ^= 0x8000;
			}
		}
	}

	/**
	 * Bit reader that mirrors the C++ Bitlength codec bit reading:
	 * reads from LE 32-bit code text words, MSB-first within each word.
	 * 
	 * C++ reference: Bitlength.cpp lines 36-57 (GetUnsignedBits),
	 * lines 29-34 (GetSignedBits), lines 576-582 (getNextCodeText).
	 * 
	 * The code text is stored as VecU32 (LE 32-bit words). Bits are read
	 * from bit 31 (MSB) to bit 0 (LSB) within each word, then advancing
	 * to the next word. This differs from raw byte-stream MSB-first reading.
	 */
	private static class CodeTextBitReader {
		private final BitByteBuffer buffer;
		private final int codeTextStartByte; // byte offset where code text words begin
		private final int totalBits;         // total bits in code text
		private int wordIndex;               // current word index (0-based)
		private int uVal;                    // current 32-bit word value (bits shift left as consumed)
		private int nValBits;                // bits remaining in the current word
		
		CodeTextBitReader(BitByteBuffer buffer, int codeTextStartByte, int totalBits) {
			this.buffer = buffer;
			this.codeTextStartByte = codeTextStartByte;
			this.totalBits = totalBits;
			this.wordIndex = 0;
			// Load first word
			loadNextWord();
		}
		
		private void loadNextWord() {
			int byteOffset = codeTextStartByte + wordIndex * 4;
			// Read LE 32-bit word (buffer.getInt uses LE byte order)
			uVal = buffer.getInt(byteOffset);
			// How many valid bits in this word?
			nValBits = Math.min(32, totalBits - wordIndex * 32);
			if (nValBits < 32) {
				// Shift valid bits to MSB position (C++ stores them MSB-aligned)
				// Actually in C++, getNextCodeText just returns the raw word and nBits.
				// GetUnsignedBits reads from MSB (bit 31) downward.
				// If the last word has fewer than 32 valid bits, the valid bits
				// are still in the MSB positions after being written by addCodeText.
				// No shift needed - they're already MSB-aligned in the word.
			}
			wordIndex++;
		}
		
		/**
		 * Read n unsigned bits. Mirrors C++ GetUnsignedBits (lines 36-57).
		 */
		int readBits(int n) {
			if (n == 0) return 0;
			
			int uOut;
			if (nValBits >= n) {
				// Enough bits in current word
				uOut = uVal >>> (32 - n);
				if (n == 32) {
					uVal = 0; // C++: _uVal &= (n==32)-1 â†’ _uVal = 0
				} else {
					uVal <<= n;
				}
				nValBits -= n;
			} else {
				// Need bits from current word + next word
				int nLBits = nValBits;
				uOut = uVal >>> (32 - n);
				loadNextWord();
				int nRBits = n - nLBits;
				uOut |= uVal >>> (32 - nRBits);
				if (nRBits == 32) {
					uVal = 0;
				} else {
					uVal <<= nRBits;
				}
				nValBits -= nRBits;
			}
			return uOut;
		}
		
		/**
		 * Read n signed bits with sign extension. Mirrors C++ GetSignedBits (lines 29-34).
		 */
		int readSignedBits(int n) {
			if (n == 0) return 0;
			int uOut = readBits(n);
			// Sign extend: shift left then arithmetic shift right
			uOut <<= (32 - n);
			uOut >>= (32 - n); // arithmetic right shift in Java
			return uOut;
		}
		
		/**
		 * Read a single bit (0 or 1).
		 */
		int readBit() {
			return readBits(1);
		}
		
		/**
		 * Nibbler decode for signed Int32. Mirrors C++ nibblerGet(Int32&) lines 114-133.
		 */
		int nibblerGetSigned() {
			int result = 0;
			int cNibbles = 0;
			int bMoreBits;
			do {
				int uTmp = readBits(4); // cNibbleWidth = 4
				uTmp <<= cNibbles * 4;
				result |= uTmp;
				bMoreBits = readBits(1);
				cNibbles++;
			} while (bMoreBits != 0);
			// Sign-extend
			int sw = cNibbles * 4;
			if (sw < 32) {
				result <<= (32 - sw);
				result >>= (32 - sw);
			}
			return result;
		}
		
	}
	
	/**
	 * Helper class for bit-level reading with proper bit offset tracking.
	 * Used by Bitlength decoder to read individual bits and multi-bit values.
	 */
	private static class BitReader {
		private BitByteBuffer buffer;
		int bitPosition;  // Package-private for access by ArithmeticBitReader
		
		BitReader(BitByteBuffer buffer, int startBit) {
			this.buffer = buffer;
			this.bitPosition = startBit;
		}
		
		/**
		 * Reads up to 32 unsigned bits
		 */
		int readBits(int count) {
			if (count == 0) return 0;
			if (count > 32) throw new IllegalArgumentException("Cannot read more than 32 bits");
			
			// Read from buffer and mask off the required bits
			int value = buffer.getIntAtBitPosition(bitPosition);
			// Shift right to get the high bits and mask off excess
			value = (value >>> (32 - count)) & ((1 << count) - 1);
			bitPosition += count;
			return value;
		}
		
	}
	
	/**
	 * Helper class for Arithmetic codec decoding.
	 * Reference: Arithmetic.cpp ArithmeticCodec class
	 * 
	 * CRITICAL FIX: Now properly limits bit reading to the encoded data length
	 * to prevent reading past the end of the codec data.
	 */
	private static class ArithmeticBitReader {
		private BitReader bitReader;
		private int endBit;  // Absolute bit position where encoded data ends
		private int code;
		private int low;
		private int high;
		private int scale;  // For probability scaling
		
		ArithmeticBitReader(BitByteBuffer buffer, int startBit, int lengthBits) {
			this.bitReader = new BitReader(buffer, startBit);
			this.endBit = startBit + lengthBits;  // Store the boundary
			
			// Initialize decoder state (from C++ reference line ~200)
			this.low = 0x0000;
			this.high = 0xffff;
			this.scale = this.high - this.low + 1;
			
			// Prime code register with first 16 bits
			this.code = bitReader.readBits(16);
		}
		
		/**
		 * Decode a single symbol using simplified uniform probability
		 * Full implementation would require probability context
		 * 
		 * CRITICAL FIX: Now checks bounds to prevent reading past the encoded data
		 */
		int decodeSymbol() {
			// Check if we've reached the end of encoded data
			if (bitReader.bitPosition >= endBit) {
				Logger.trace("  Arithmetic codec reached end of encoded data at bit {}/{}", 
				             bitReader.bitPosition, endBit);
				return 0;  // Return 0 to signal end of data
			}
			
			// Calculate remaining bits we can read
			int bitsRemaining = endBit - bitReader.bitPosition;
			if (bitsRemaining < 8) {
				Logger.trace("  Only {} bits remaining (need 8), truncating symbol read", bitsRemaining);
			}
			
			// Placeholder: return a reasonable default
			// In full implementation, this would use probability context
			// to scale the code and find the symbol range
			int symbolRange = 256;  // Assume small symbol range
			int value = ((code - low) * symbolRange) / scale;
			if (value >= symbolRange) value = symbolRange - 1;
			

			// Update decoder state (simplified)
			// Only read if we have enough bits remaining
			if (bitsRemaining >= 8) {
				code = bitReader.readBits(8);  // Read next symbol bits
			} else if (bitsRemaining > 0) {
				code = bitReader.readBits(bitsRemaining);  // Read remaining bits
			}
			
			return value & 0xFF;
		}
		
	}

	public static TopologicallyCompressedRepDataRecord fromByteBuffer(BitByteBuffer buffer, int startIndex) {

		// According to documentation figure, there are 8 Face Degrees arrays
		// (one for each context group/face group)
		// Structure per documentation Figure 92:
		// 1. VecI32 Face Degrees[8] (8 arrays - one per context group)
		// 2. VecI32 Vertex Valences
		// 3. VecI32 Vertex Groups
		// 4. VecI32 Vertex Flags
		// 5. VecI32 Face Attribute Masks[8] (8 arrays - one per context group)
		// ...
		
		// startIndex is in BYTES (consistent with rest of codebase)
		// readInt32CDP expects BYTES and handles bit conversion internally
		VecI32[] faceDegrees = new VecI32[8];
		int byteOffset = startIndex;
		
		// Read 8 Face Degrees arrays (readInt32CDP: byte offset in â†’ byte offset out)
		try {
			faceDegrees[0] = readInt32CDP(buffer, byteOffset, PredictorType.PredNULL);
			for (int i = 1; i < 8; i++) {
				// Get next byte offset from previous CDP end
				byteOffset = faceDegrees[i - 1].jtEndIndex();
				faceDegrees[i] = readInt32CDP(buffer, byteOffset, PredictorType.PredNULL);
			}		
			Logger.trace("Read 8 face-degree streams at byte {}; stream sizes={}", byteOffset,
					Arrays.stream(faceDegrees).map(VecI32::count).toList());
		} catch (Exception e) {
			Logger.error("Failed to read Face Degrees arrays with byte offset: {}", byteOffset);
			Logger.error("Exception: {}", e.getMessage());
		}
		
		// Continue with CDP-encoded arrays (all byte offsets)
		VecI32 vertexValences = readInt32CDP(buffer, faceDegrees[7].jtEndIndex(), PredictorType.PredNULL);
		VecI32 vertexGroups = readInt32CDP(buffer, vertexValences.jtEndIndex(), PredictorType.PredNULL);
		
		VecI32 vertexFlags = readInt32CDP(buffer, vertexGroups.jtEndIndex());
		
		// Read 8 Face Attribute Masks arrays (byte offsets)
		VecI32[] faceAttributeMasks = new VecI32[8];
		byteOffset = vertexFlags.jtEndIndex();
		for (int i = 0; i < 8; i++) {
			faceAttributeMasks[i] = readInt32CDP(buffer, byteOffset, PredictorType.PredNULL);
			int nextOffset = faceAttributeMasks[i].jtEndIndex();
			byteOffset = nextOffset;
		}
		
		VecI32 faceAttributeMask8 = readInt32CDP(buffer, byteOffset, PredictorType.PredNULL);

		// JT 9.x and below store the wide attribute mask as a PAIR of packages: the
		// high mask (faceAttributeMask8) plus an auxiliary "masks_extra" package. JT
		// 10.x stores only the single high mask. Mirrors FerroJT's MeshInput::load
		// (auxiliary_pair = major < 10; masks_extra = load2 when auxiliary_pair).
		VecI32 masksExtra = null;
		int attrMasksLargeOffset = faceAttributeMask8.jtEndIndex();
		if (buffer.getMajorVersion() < 10) {
			masksExtra = readInt32CDP(buffer, faceAttributeMask8.jtEndIndex(), PredictorType.PredNULL);
			Logger.trace("masks_extra (JT 9.x) count={}, endOffset={}", masksExtra.count(), masksExtra.jtEndIndex());
			attrMasksLargeOffset = masksExtra.jtEndIndex();
		}

		VecU32 highDegreeFaceAttributeMasks = null;
		VecI32 splitFaceSyms = null;
		VecI32 splitFacePositions = null;
		long compositeHash = 0;
		TopologicallyCompressedVertexRecordsRecord topologicallyCompressedVertexRecords = null;
		
		try {
			// Use byte-aligned read since data is LE byte-aligned
			highDegreeFaceAttributeMasks = VecU32.fromByteBufferAligned(buffer, attrMasksLargeOffset);
			Logger.trace("highDegreeFaceAttributeMasks count={}, endOffset={}", highDegreeFaceAttributeMasks.count(), highDegreeFaceAttributeMasks.jtEndIndex());
			splitFaceSyms = readInt32CDP(buffer, highDegreeFaceAttributeMasks.jtEndIndex());
			Logger.trace("splitFaceSyms count={}, endOffset={}", splitFaceSyms.count(), splitFaceSyms.jtEndIndex());
			splitFacePositions = readInt32CDP(buffer, splitFaceSyms.jtEndIndex(), PredictorType.PredNULL);
			Logger.trace("splitFacePositions count={}, endOffset={}", splitFacePositions.count(), splitFacePositions.jtEndIndex());
			
			// U32: CompositeHash
			int compositeHashOffset = splitFacePositions.jtEndIndex();
			
			compositeHash = ReadFromBufferUtils.readUnsignedInt(buffer, compositeHashOffset);
			Logger.trace("CompositeHash = 0x{}", Long.toHexString(compositeHash));
			
			// TopologicallyCompressedVertexRecords
			topologicallyCompressedVertexRecords = 
					TopologicallyCompressedVertexRecordsRecord.fromByteBuffer(buffer, compositeHashOffset + 4);
		} catch (Exception e) {
			Logger.error(e, "Failed to parse highDegreeFaceAttributeMasks/splitFace/vertexRecords");
			Logger.error("This is likely due to incorrect offset calculation for highDegreeFaceAttributeMasks at offset {}", faceAttributeMask8.jtEndIndex());
		}
		
		return new TopologicallyCompressedRepDataRecord(faceDegrees, vertexValences, vertexGroups, vertexFlags, faceAttributeMasks, faceAttributeMask8, masksExtra, highDegreeFaceAttributeMasks, splitFaceSyms, splitFacePositions, compositeHash, topologicallyCompressedVertexRecords);
	}

	@Override
	public int jtEndIndex() {
		if (topologicallyCompressedVertexRecords != null) {
			return topologicallyCompressedVertexRecords.jtEndIndex();
		}
		// Fallback when vertex records couldn't be parsed
		return splitFacePositions != null ? splitFacePositions.jtEndIndex() : 0;
	}

}
