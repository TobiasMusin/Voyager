package io.github.tomusin.voyager;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.codec.PointQuantizerDataRecord;
import io.github.tomusin.voyager.core.codec.UniformQuantizerDataRecord;
import io.github.tomusin.voyager.core.codec.CompressedVertexCoordinateArrayRecord;
import io.github.tomusin.voyager.Main;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;

class TopologicallyCompressedVertexRecordsTest {

    private static final Path EXAMPLE_FILE = workspacePath("src", "main", "resources", "example_block_jt10.3.jt");

    @Test
    void pointQuantizerDataOffsetsAreChained() {
        // 3 UniformQuantizerData = 3 x 9 bytes = 27 bytes
        ByteBuffer bb = ByteBuffer.allocate(27).order(ByteOrder.LITTLE_ENDIAN);
        // X: min=0.0, max=10.0, bits=8
        bb.putFloat(0, 0.0f);
        bb.putFloat(4, 10.0f);
        bb.put(8, (byte) 8);
        // Y: min=-5.0, max=5.0, bits=16
        bb.putFloat(9, -5.0f);
        bb.putFloat(13, 5.0f);
        bb.put(17, (byte) 16);
        // Z: min=1.0, max=100.0, bits=12
        bb.putFloat(18, 1.0f);
        bb.putFloat(22, 100.0f);
        bb.put(26, (byte) 12);
        
        var buffer = new io.github.tomusin.voyager.utils.BitByteBuffer(bb);
        PointQuantizerDataRecord pqd = PointQuantizerDataRecord.fromByteBuffer(buffer, 0);
        
        assertEquals(0.0f, pqd.xUniformQuantizerData().min());
        assertEquals(10.0f, pqd.xUniformQuantizerData().max());
        assertEquals(8, pqd.xUniformQuantizerData().numberOfBits());
        assertEquals(9, pqd.xUniformQuantizerData().jtEndIndex());
        
        assertEquals(-5.0f, pqd.yUniformQuantizerData().min());
        assertEquals(5.0f, pqd.yUniformQuantizerData().max());
        assertEquals(16, pqd.yUniformQuantizerData().numberOfBits());
        assertEquals(18, pqd.yUniformQuantizerData().jtEndIndex());
        
        assertEquals(1.0f, pqd.zUniformQuantizerData().min());
        assertEquals(100.0f, pqd.zUniformQuantizerData().max());
        assertEquals(12, pqd.zUniformQuantizerData().numberOfBits());
        assertEquals(27, pqd.zUniformQuantizerData().jtEndIndex());
        
        assertEquals(27, pqd.jtEndIndex());
    }
    
    @Test
    void dequantizationProducesCorrectValues() {
        // FerroJT vertex.rs (Scheme::Quantized): divisor is 2^bits (not 2^bits-1) and
        // each code is shifted by half a cell to land in the middle of its interval:
        //   value = min + (code - 0.5) * (max - min) / 2^bits
        UniformQuantizerDataRecord xq = new UniformQuantizerDataRecord(0.0f, 255.0f, 8, 'x', 9);
        UniformQuantizerDataRecord yq = new UniformQuantizerDataRecord(-10.0f, 10.0f, 8, 'y', 18);
        UniformQuantizerDataRecord zq = new UniformQuantizerDataRecord(0.0f, 1.0f, 8, 'z', 27);
        PointQuantizerDataRecord pqd = new PointQuantizerDataRecord(xq, yq, zq);
        
        // Create a CompressedVertexCoordinateArrayRecord with known quantized codes
        var xCodes = new io.github.tomusin.voyager.datastructures.VecI32(3, new int[]{0, 127, 255}, 0);
        var yCodes = new io.github.tomusin.voyager.datastructures.VecI32(3, new int[]{0, 127, 255}, 0);
        var zCodes = new io.github.tomusin.voyager.datastructures.VecI32(3, new int[]{0, 127, 255}, 0);
        
        CompressedVertexCoordinateArrayRecord rec = new CompressedVertexCoordinateArrayRecord(
            3, 3, pqd, null, new io.github.tomusin.voyager.datastructures.VecI32[]{xCodes, yCodes, zCodes}, null, 0, 100
        );
        
        float[][] coords = rec.dequantize();
        
        // X: min=0, max=255, bits=8 -> mult = 255/256 = 0.99609375
        //   code 0   -> (0-0.5)*mult   = -0.498046875
        //   code 127 -> (127-0.5)*mult = 126.005859375
        //   code 255 -> (255-0.5)*mult = 253.505859375
        assertEquals(-0.498046875f, coords[0][0], 0.01f);
        assertEquals(126.005859375f, coords[0][1], 0.01f);
        assertEquals(253.505859375f, coords[0][2], 0.01f);
        
        // Y: min=-10, max=10, bits=8 -> mult = 20/256 = 0.078125
        //   code 0   -> -10 + (0-0.5)*mult   = -10.0390625
        //   code 255 -> -10 + (255-0.5)*mult = 9.8828125
        assertEquals(-10.0390625f, coords[1][0], 0.01f);
        assertEquals(9.8828125f, coords[1][2], 0.01f);
        
        // Z: min=0, max=1, bits=8 -> mult = 1/256 = 0.00390625
        //   code 0   -> (0-0.5)*mult   = -0.001953125
        //   code 255 -> (255-0.5)*mult = 0.994140625
        assertEquals(-0.001953125f, coords[2][0], 0.01f);
        assertEquals(0.994140625f, coords[2][2], 0.01f);
    }

    @Test
    void fullPipelineRunsWithoutException() {
        java.util.Set<String> filePaths = new java.util.LinkedHashSet<>();
        filePaths.add(EXAMPLE_FILE.toAbsolutePath().toString());
        assertDoesNotThrow(() -> Main.run(
                new io.github.tomusin.voyager.CliArgs(io.github.tomusin.voyager.CliArgs.Mode.PARSE, "INFO", false, true, null, filePaths, "finest")
        ));
    }

    private static Path workspacePath(String first, String... more) {
        return Path.of(first, more).toAbsolutePath().normalize();
    }
}
